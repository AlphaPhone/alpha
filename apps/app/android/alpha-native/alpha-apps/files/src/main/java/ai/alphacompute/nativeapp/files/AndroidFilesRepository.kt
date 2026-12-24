package ai.alphacompute.nativeapp.files

import ai.alphacompute.notifications.NotificationPrivacyFilter
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Size
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class PdfRenderedPage(
    val bitmap: Bitmap,
    val pageIndex: Int,
    val pageCount: Int,
)

data class ImagePreviewLoaded(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
)

data class TextPreviewLoaded(
    val text: String,
    val truncated: Boolean,
)

internal class FilesPreviewChanged : IllegalStateException("File changed. Reopen it before renaming.")

object AndroidFilesRepository {
    internal const val MAX_TEXT_PREVIEW_BYTES = 256 * 1024
    private const val SEARCH_READ_LIMIT = 50_000
    private val credentialAssignment = Regex("""(?i)(?:\b|_)(?:password|passcode|pin|token|secret|(?:api|secret|private)[_-]?key)["']?\s*[:=]|\bbearer\s+\S+""")

    fun externalRootPath(): String =
        runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault("/storage/emulated/0")

    fun loadStorageSummary(): StorageSummary? = runCatching {
        val root = Environment.getExternalStorageDirectory()
        val stat = StatFs(root.path)
        StorageSummary(
            totalBytes = stat.totalBytes,
            availableBytes = stat.availableBytes,
        )
    }.getOrNull()

    suspend fun loadHomeOverview(context: Context, current: () -> Boolean): FilesHomeOverview = withContext(Dispatchers.IO) {
        fun count(read: () -> List<FileEntry>) = runCatching { read().size }.getOrDefault(0)
        FilesHomeOverview(
            categoryCounts = mapOf(
                FilesSection.DOWNLOADS to count { loadDownloads(context) },
                FilesSection.IMAGES to count { queryMediaCollection(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI) },
                FilesSection.VIDEOS to count { queryMediaCollection(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI) },
                FilesSection.AUDIO to count { queryMediaCollection(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) },
                FilesSection.DOCUMENTS to count { loadDocuments(context) },
            ),
            recentFiles = runCatching { loadRecents(context).take(8) }.getOrDefault(emptyList()),
            trashCount = runCatching { loadTrash(context, current).size }.getOrDefault(0),
        )
    }

    private suspend fun loadTrash(context: Context, current: () -> Boolean) = FilesTrash.access(context, current) {
        list(System.currentTimeMillis()) + queryTrashedFiles(context).filter(FilesTrashActions::canManage)
    }

    suspend fun loadSection(
        context: Context,
        section: FilesSection,
        directoryPath: String,
        current: () -> Boolean = { false },
    ): List<FileEntry> = withContext(Dispatchers.IO) {
        val rows = when (section) {
            FilesSection.RECENTS -> loadRecents(context)
            FilesSection.DOWNLOADS -> loadDownloads(context)
            FilesSection.IMAGES -> queryMediaCollection(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            FilesSection.VIDEOS -> queryMediaCollection(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            FilesSection.AUDIO -> queryMediaCollection(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            FilesSection.DOCUMENTS -> loadDocuments(context)
            FilesSection.BROWSE -> listDirectory(File(directoryPath))
            FilesSection.TRASH -> loadTrash(context, current)
        }
        if (section == FilesSection.BROWSE || section == FilesSection.TRASH ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !runCatching { Environment.isExternalStorageManager() }.getOrDefault(false))
        ) return@withContext rows
        val root = externalRootPath()
        rows.map { bindMediaPreview(it, root, ::previewIdentity) }
    }

    internal fun bindMediaPreview(row: FileEntry, root: String, read: (String) -> FilesEntryIdentity?): FileEntry {
        val path = row.path
        if (!row.isMediaStore || path == null || !path.startsWith("$root/") ||
            (row.kind != FileKind.PDF && row.kind != FileKind.IMAGE)
        ) return row
        return row.copy(previewIdentity = read(path))
    }

    private fun StructStat.identity() = FilesEntryIdentity(
        st_dev, st_ino, st_size, st_mtim.tv_sec, st_mtim.tv_nsec, st_ctim.tv_sec, st_ctim.tv_nsec,
    )

    private fun previewIdentity(path: String) = runCatching {
        Os.lstat(path).takeIf { OsConstants.S_ISREG(it.st_mode) }?.identity()
    }.getOrNull()

    private fun Bitmap.matchesPreview(entry: FileEntry): Boolean {
        val listed = entry.previewIdentity ?: return true
        if (entry.path != null && previewIdentity(entry.path) == listed) return true
        recycle()
        return false
    }

    internal suspend fun reviewEntry(path: String): FilesReviewedEntry? = withContext(Dispatchers.IO) {
        val entry = requestedEntry(path) ?: return@withContext null
        val stat = Os.lstat(path)
        if (!OsConstants.S_ISREG(stat.st_mode) && !OsConstants.S_ISDIR(stat.st_mode)) return@withContext null
        FilesReviewedEntry(path, entry, stat.identity())
    }

    internal suspend fun reviewForOpen(context: Context, path: String, listed: FileEntry?): FilesReviewedEntry? =
        withContext(Dispatchers.IO) {
            val file = reviewEntry(path) ?: return@withContext null
            if (listed?.isMediaStore != true) file
            else file.forMediaRow(listed) { matchesTransferMedia(context, it) }
        }

    internal suspend fun requestedEntry(path: String): FileEntry? = withContext(Dispatchers.IO) {
        val file = File(path)
        val root = externalRootPath()
        if ((path != root && !path.startsWith("$root/")) || file.canonicalPath != file.absolutePath ||
            !file.exists() || !file.canRead()
        ) null else fileToEntry(file)
    }

    suspend fun resolveUriToEntry(
        context: Context,
        uri: Uri,
        fallbackMimeType: String?,
    ): FileEntry = withContext(Dispatchers.IO) {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "Document"
        var size = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val mime = FilesOrganizer.inferMimeType(
            name = name,
            fallback = fallbackMimeType ?: runCatching { context.contentResolver.getType(uri) }.getOrNull(),
        )
        FileEntry(
            id = "uri:$uri",
            name = name,
            path = if ("file".equals(uri.scheme, ignoreCase = true)) uri.path else null,
            uriString = uri.toString(),
            isDirectory = false,
            sizeBytes = size,
            lastModifiedMs = System.currentTimeMillis(),
            mimeType = mime,
            canWrite = false,
            isMediaStore = false,
        )
    }

    fun shareableUri(context: Context, entry: FileEntry): Uri? {
        val rawUri = entry.uriString?.takeIf { it.isNotBlank() }
        if (rawUri != null && rawUri.startsWith("content://", ignoreCase = true)) {
            return runCatching { rawUri.toUri() }.getOrNull()
        }
        val filePath = entry.path?.takeIf { it.isNotBlank() } ?: return null
        val file = File(filePath)
        if (!file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }

    internal fun matchesTransferMedia(context: Context, entry: FileEntry): Boolean {
        val uri = entry.uriString?.let(Uri::parse) ?: return false
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != MediaStore.AUTHORITY ||
            entry.id != "ms:$uri" || entry.path == null
        ) return false
        val columns = arrayOf(
            MediaStore.MediaColumns.DATA, OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
        )
        return context.contentResolver.query(uri, columns, null, null, null)?.use { row ->
            row.moveToFirst() && row.count == 1 && row.getString(0) == entry.path && row.getString(1) == entry.name &&
                row.getLong(2) == entry.sizeBytes && row.getLong(3) * 1000L == entry.lastModifiedMs
        } == true
    }

    internal suspend fun checkedShareUri(context: Context, entry: FileEntry): Uri? = withContext(Dispatchers.IO) {
        if (entry.isDirectory) return@withContext null
        val uri = shareableUri(context, entry) ?: return@withContext null
        if (entry.uriString == null) {
            val path = entry.path ?: return@withContext null
            if (requestedEntry(path) != entry) return@withContext null
        } else if (entry.isMediaStore) {
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
            val matches = context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == entry.name && cursor.getLong(1) == entry.sizeBytes &&
                    cursor.getLong(2) * 1000L == entry.lastModifiedMs
            }
            if (matches != true) return@withContext null
        }
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            uri.takeIf { descriptor.statSize < 0L || entry.sizeBytes == 0L || descriptor.statSize == entry.sizeBytes }
        }
    }

    // spec/app/files/preview.md, "Story: Look at a file"
    internal suspend fun readListedText(entry: FileEntry): TextPreviewLoaded? = withContext(Dispatchers.IO) {
        val path = entry.path ?: return@withContext null
        if (!entry.isListedText || entry.previewIdentity == null) return@withContext null
        runCatching {
            if (requestedEntry(path) != entry) return@runCatching null
            val bytes = openLocalFile(entry)?.use { input ->
                val data = ByteArray(entry.sizeBytes.toInt())
                DataInputStream(input).readFully(data)
                if (input.read() != -1 || Os.fstat(input.fd).identity() != entry.previewIdentity) return@runCatching null
                data
            } ?: return@runCatching null
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            if (text.any { it.isISOControl() && it !in "\n\t\r" } || NotificationPrivacyFilter.isSensitiveText(text) ||
                credentialAssignment.containsMatchIn(text) || requestedEntry(path) != entry
            ) return@runCatching null
            TextPreviewLoaded(text, truncated = false)
        }.getOrNull()
    }

    suspend fun readTextPreview(context: Context, entry: FileEntry): TextPreviewLoaded? =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = openInputStream(context, entry) ?: return@runCatching null
                stream.use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    var truncated = false
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        val allowed = (MAX_TEXT_PREVIEW_BYTES - total).coerceAtLeast(0)
                        if (read > allowed) {
                            if (allowed > 0) buffer.write(chunk, 0, allowed)
                            truncated = true
                            break
                        }
                        buffer.write(chunk, 0, read)
                        total += read
                    }
                    TextPreviewLoaded(
                        text = buffer.toString(StandardCharsets.UTF_8.name()),
                        truncated = truncated,
                    )
                }
            }.getOrNull()
        }

    suspend fun loadImagePreview(
        context: Context,
        entry: FileEntry,
        maxEdgePx: Int = 1600,
    ): ImagePreviewLoaded? = withContext(Dispatchers.IO) {
        runCatching {
            require(maxEdgePx > 0)
            val indexed = entry.uriString?.takeIf { it.startsWith("content://", ignoreCase = true) }
                ?.let { ImageDecoder.createSource(context.contentResolver, it.toUri()) }
            val local = entry.path?.let(::File)?.takeIf { it.isFile && it.canRead() }?.let(ImageDecoder::createSource)
            listOfNotNull(indexed, local).firstNotNullOfOrNull { source ->
                runCatching {
                    var shown = Size(0, 0)
                    val bitmap = decodeUpright(source, maxEdgePx) { shown = it }
                    ImagePreviewLoaded(bitmap, shown.width, shown.height)
                }.getOrNull()
            }?.takeIf { it.bitmap.matchesPreview(entry) }
        }.getOrNull()
    }

    internal fun decodeUpright(source: ImageDecoder.Source, maxEdgePx: Int, inspect: (Size) -> Unit): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            inspect(info.size)
            var sample = 1
            while (maxOf(info.size.width, info.size.height) / sample > maxEdgePx && sample <= Int.MAX_VALUE / 2) {
                sample *= 2
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { true }
            decoder.setTargetSampleSize(sample)
        }

    suspend fun renderPdfPage(
        context: Context,
        entry: FileEntry,
        requestedPage: Int,
        maxWidthPx: Int = 1440,
    ): PdfRenderedPage? = withContext(Dispatchers.IO) {
        runCatching {
            val pfd = openReadOnlyPfd(context, entry) ?: return@runCatching null
            pfd.use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val count = renderer.pageCount
                    if (count <= 0) return@runCatching null
                    val safeIndex = requestedPage.coerceIn(0, count - 1)
                    renderer.openPage(safeIndex).use { page ->
                        val (renderW, renderH) = pdfPreviewSize(page.width, page.height, maxWidthPx)
                        val bitmap = createBitmap(renderW, renderH)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        PdfRenderedPage(bitmap = bitmap, pageIndex = safeIndex, pageCount = count).takeIf { bitmap.matchesPreview(entry) }
                    }
                }
            }
        }.getOrNull()
    }

    suspend fun renameEntry(
        context: Context,
        entry: FileEntry,
        newName: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        val cleanName = newName.trim()
        val validationError = FilesOrganizer.validateFileName(cleanName)
        if (validationError != null) {
            return@withContext Result.failure(IllegalArgumentException(validationError))
        }
        val filePath = entry.path?.takeIf { it.isNotBlank() }
        if (filePath != null) {
            val source = File(filePath)
            val parent = source.parentFile
            if (source.exists() && parent != null) {
                val target = File(parent, cleanName)
                if (target.exists() && !Files.isSameFile(source.toPath(), target.toPath())) {
                    return@withContext Result.failure(IllegalStateException("A file with that name already exists"))
                }
                // spec/app/files/preview.md, "Rename, Move to and Move to Trash act on the storage-backed preview still showing"
                // A reviewed draft can stay open after the last screen-control check.
                if (entry.previewIdentity != null && previewIdentity(filePath) != entry.previewIdentity) {
                    return@withContext Result.failure(FilesPreviewChanged())
                }
                if (source.renameTo(target)) {
                    if (entry.previewIdentity != null) return@withContext Result.success(fileToEntry(target))
                    val mime = FilesOrganizer.inferMimeType(cleanName, if (target.isDirectory) "inode/directory" else null)
                    return@withContext Result.success(
                        entry.copy(
                            id = "file:${target.absolutePath}",
                            name = target.name,
                            path = target.absolutePath,
                            lastModifiedMs = target.lastModified(),
                            mimeType = mime,
                            kind = FilesOrganizer.classifyKind(target.name, mime, target.isDirectory),
                        ),
                    )
                }
            }
        }
        val uriStr = entry.uriString
        if (!uriStr.isNullOrBlank() && uriStr.startsWith("content://", ignoreCase = true)) {
            val ok = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                }
                context.contentResolver.update(uriStr.toUri(), values, null, null) > 0
            }.getOrDefault(false)
            if (ok) {
                val mime = FilesOrganizer.inferMimeType(cleanName, entry.mimeType)
                return@withContext Result.success(
                    entry.copy(
                        name = cleanName,
                        mimeType = mime,
                        kind = FilesOrganizer.classifyKind(cleanName, mime, entry.isDirectory),
                    ),
                )
            }
        }
        Result.failure(IllegalStateException("Unable to rename ${entry.name}"))
    }

    suspend fun createFolder(parentPath: String, folderName: String, authorized: (() -> Boolean)? = null): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            val clean = folderName.trim()
            val error = FilesOrganizer.validateFileName(clean)
            if (error != null) return@withContext Result.failure(IllegalArgumentException(error))
            val parent = File(parentPath)
            if (!parent.exists() || !parent.isDirectory) {
                return@withContext Result.failure(IllegalStateException("Parent directory is not accessible"))
            }
            val created = File(parent, clean)
            if (created.exists()) {
                return@withContext Result.failure(IllegalStateException("Folder already exists"))
            }
            if (authorized != null && (parent.canonicalPath != parent.absolutePath || !authorized())) {
                return@withContext Result.failure(IllegalStateException("The folder changed"))
            }
            if (!created.mkdir()) {
                return@withContext Result.failure(IllegalStateException("Unable to create folder"))
            }
            Result.success(fileToEntry(created))
        }

    private fun loadRecents(context: Context): List<FileEntry> {
        val merged = LinkedHashMap<String, FileEntry>()
        val candidates = buildList {
            addAll(queryMediaCollection(context, MediaStore.Downloads.EXTERNAL_CONTENT_URI, limit = 60))
            addAll(queryMediaCollection(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, limit = 60))
            addAll(queryMediaCollection(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, limit = 40))
            addAll(queryMediaCollection(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, limit = 40))
            addAll(queryDocumentFiles(context, limit = 60))
            addAll(listDirectFiles(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)))
            addAll(listDirectFiles(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)))
        }
        for (entry in candidates) {
            val dedupeKey = entry.path?.takeIf { it.isNotBlank() } ?: entry.uriString ?: entry.id
            if (!merged.containsKey(dedupeKey)) {
                merged[dedupeKey] = entry
            }
        }
        return merged.values.sortedByDescending { it.lastModifiedMs }.take(150)
    }

    private fun loadDownloads(context: Context): List<FileEntry> {
        val merged = LinkedHashMap<String, FileEntry>()
        for (entry in queryMediaCollection(context, MediaStore.Downloads.EXTERNAL_CONTENT_URI)) {
            merged[entry.path ?: entry.id] = entry
        }
        for (entry in listDirectFiles(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))) {
            merged.putIfAbsent(entry.path ?: entry.id, entry)
        }
        return merged.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun loadDocuments(context: Context): List<FileEntry> {
        val merged = LinkedHashMap<String, FileEntry>()
        for (entry in queryDocumentFiles(context)) {
            merged[entry.path ?: entry.id] = entry
        }
        for (entry in listDirectFiles(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS))) {
            if (!entry.isDirectory && FilesOrganizer.isDocumentCandidate(entry.name, entry.mimeType)) {
                merged.putIfAbsent(entry.path ?: entry.id, entry)
            }
        }
        return merged.values.sortedByDescending { it.lastModifiedMs }
    }

    @Suppress("DEPRECATION")
    private fun queryTrashedFiles(context: Context): List<FileEntry> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.GENERATION_ADDED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
        )
        val queryArgs = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        }
        val results = mutableListOf<FileEntry>()
        runCatching {
            context.contentResolver.query(collection, projection, queryArgs, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)

                val volumeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
                val addedIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_ADDED)
                val generationIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_MODIFIED)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val rawName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val cleanName = stripTrashedPrefix(rawName)
                    if (cleanName.isBlank()) continue
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val rawPath = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    val relPath = if (relIdx >= 0) cursor.getString(relIdx) else null
                    val rawMime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    val mime = FilesOrganizer.inferMimeType(cleanName, rawMime)
                    val volume = cursor.getString(volumeIdx)?.takeIf { it.isNotBlank() } ?: continue
                    val contentUri = ContentUris.withAppendedId(MediaStore.Files.getContentUri(volume), id)
                    val added = cursor.getLong(addedIdx)
                    val generation = cursor.getLong(generationIdx)

                    results += FileEntry(
                        id = "ms-trash:$contentUri@$added:$generation",
                        name = cleanName,
                        path = rawPath?.takeIf { it.isNotBlank() } ?: relPath?.let { "$it$cleanName" },
                        uriString = contentUri.toString(),
                        isDirectory = false,
                        sizeBytes = size,
                        lastModifiedMs = modSec * 1_000L,
                        mimeType = mime,
                        canWrite = true,
                        isMediaStore = true,
                    )
                }
            }
        }
        return results
    }

    private fun stripTrashedPrefix(rawName: String): String {
        val trimmed = rawName.trim()
        if (!trimmed.startsWith(".trashed-")) return trimmed
        val rest = trimmed.removePrefix(".trashed-")
        val dash = rest.indexOf('-')
        if (dash <= 0 || dash + 1 >= rest.length) return trimmed
        val candidate = rest.substring(dash + 1).trim()
        return candidate.ifEmpty { trimmed }
    }

    // spec/app/files/index.md, "A place is called empty only after the phone read all of it; a reading cut short keeps what it read"
    internal fun listDirectory(dir: File): List<FileEntry> = visibleChildren(dir).map(::fileToEntry)

    private fun visibleChildren(dir: File): List<File> {
        val children = dir.listFiles() ?: run {
            if (Files.notExists(dir.toPath()) || (dir.exists() && !dir.isDirectory)) throw NoSuchFileException(dir)
            throw IOException("Unable to read folder")
        }
        return children.filterNot { it.name.startsWith(".") }
    }

    // spec/app/files/search.md, "A filter is looking, found nothing, found files, found nothing in what the phone could search, or could not finish"
    internal suspend fun search(folder: File, text: String, kind: FileKind?): FilesFound = withContext(Dispatchers.IO) {
        val appPrivate = setOf("Android/data", "Android/obb").map { File(externalRootPath(), it) }
        val found = mutableListOf<FileEntry>()
        val folders = ArrayDeque(listOf(folder))
        var remaining = SEARCH_READ_LIMIT
        var complete = true
        while (folders.isNotEmpty()) {
            ensureActive()
            val next = folders.removeFirst()
            val children = try {
                visibleChildren(next)
            } catch (unreadable: IOException) {
                if (next === folder) throw unreadable
                complete = false
                continue
            }
            for (child in children) {
                ensureActive()
                if (remaining-- == 0) return@withContext FilesFound(found, complete = false)
                val isFolder = Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)
                if (isFolder && child !in appPrivate) folders += child
                if (!child.name.contains(text, ignoreCase = true) || (kind != null &&
                        kind != FilesOrganizer.classifyKind(child.name, FilesOrganizer.inferMimeType(child.name), isFolder))
                ) continue
                found += fileToEntry(child)
            }
        }
        FilesFound(found, complete)
    }

    private fun listDirectFiles(directory: File?): List<FileEntry> {
        if (directory == null || !directory.exists() || !directory.isDirectory) return emptyList()
        val children = runCatching { directory.listFiles()?.toList().orEmpty() }.getOrDefault(emptyList())
        return children
            .filter { it.isFile && !it.name.startsWith(".") }
            .map(::fileToEntry)
    }

    internal fun fileToEntry(file: File): FileEntry {
        val isDir = file.isDirectory
        val mime = if (isDir) "inode/directory" else FilesOrganizer.inferMimeType(file.name)
        val kind = FilesOrganizer.classifyKind(file.name, mime, isDir)
        val identity = if (kind == FileKind.IMAGE || kind == FileKind.PDF) previewIdentity(file.absolutePath) else null
        val count = if (isDir) runCatching { file.list()?.count { !it.startsWith(".") } }.getOrNull() else null
        val entry = FileEntry(
            id = "file:${file.absolutePath}",
            name = file.name,
            path = file.absolutePath,
            uriString = null,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else identity?.size ?: file.length().coerceAtLeast(0L),
            lastModifiedMs = file.lastModified(),
            mimeType = mime,
            kind = kind,
            childCount = count,
            canWrite = file.canWrite(),
            isMediaStore = false,
            previewIdentity = identity,
        )
        if (!entry.isListedText) return entry
        val listed = previewIdentity(file.absolutePath)?.takeIf { it.size == entry.sizeBytes } ?: return entry
        return entry.copy(previewIdentity = listed)
    }

    private fun queryDocumentFiles(context: Context, limit: Int = Int.MAX_VALUE): List<FileEntry> =
        queryMediaCollection(context, MediaStore.Files.getContentUri("external"), limit, FilesOrganizer::isDocumentCandidate)

    @Suppress("DEPRECATION")
    private fun queryMediaCollection(
        context: Context,
        collection: Uri,
        limit: Int = Int.MAX_VALUE,
        accepts: (name: String, mimeType: String) -> Boolean = { _, _ -> true },
    ): List<FileEntry> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        val results = mutableListOf<FileEntry>()
        runCatching {
            context.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)

                while (cursor.moveToNext() && results.size < limit) {
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    if (name.isBlank() || name.startsWith(".")) continue
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val rawPath = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    val relPath = if (relIdx >= 0) cursor.getString(relIdx) else null
                    if (rawPath?.contains("/.Trash-alpha/", ignoreCase = true) == true ||
                        relPath?.startsWith(".Trash-alpha/", ignoreCase = true) == true
                    ) continue
                    val rawMime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    val mime = FilesOrganizer.inferMimeType(name, rawMime)
                    if (!accepts(name, mime)) continue
                    val contentUri = ContentUris.withAppendedId(collection, id)

                    results += FileEntry(
                        id = "ms:$contentUri",
                        name = name,
                        path = rawPath?.takeIf { it.isNotBlank() } ?: relPath?.let { "$it$name" },
                        uriString = contentUri.toString(),
                        isDirectory = false,
                        sizeBytes = size,
                        lastModifiedMs = modSec * 1_000L,
                        mimeType = mime,
                        canWrite = true,
                        isMediaStore = true,
                    )
                }
            }
        }
        return results
    }

    private inline fun <T : Closeable> T.forRevision(entry: FileEntry, descriptor: T.() -> FileDescriptor): T? {
        val listed = entry.previewIdentity ?: return this
        if (runCatching { Os.fstat(descriptor()).identity() }.getOrNull() == listed) return this
        close()
        return null
    }

    private fun openLocalFile(entry: FileEntry) = entry.path?.let { path ->
        val file = File(path)
        if (file.isFile && file.canRead()) runCatching { file.inputStream().forRevision(entry) { fd } }.getOrNull() else null
    }

    private fun openInputStream(context: Context, entry: FileEntry) =
        entry.uriString?.takeIf { it.startsWith("content://", ignoreCase = true) }?.let { raw ->
            runCatching { context.contentResolver.openInputStream(raw.toUri()) }.getOrNull()
        } ?: openLocalFile(entry)

    private fun openReadOnlyPfd(context: Context, entry: FileEntry): ParcelFileDescriptor? =
        entry.uriString?.takeIf { it.startsWith("content://", ignoreCase = true) }?.let { raw ->
            runCatching { context.contentResolver.openFileDescriptor(raw.toUri(), "r") }.getOrNull()
        } ?: entry.path?.let { path ->
            val file = File(path)
            if (file.isFile && file.canRead()) {
                runCatching {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).forRevision(entry) { fileDescriptor }
                }.getOrNull()
            } else {
                null
            }
        }
}
