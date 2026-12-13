package ai.alphacompute.nativeapp.files

import android.app.PendingIntent
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_TRASH_SELECTION = 200

internal val FilesUiState.reviewingTrash: Boolean
    get() = selectionOperation == FilesSelectionOperation.DELETE || deleteTarget != null && section != FilesSection.TRASH

internal fun FilesUiState.trashSelection(): List<FileEntry>? {
    if (selectionOperation != null && selectionOperation != FilesSelectionOperation.DELETE) return null
    val single = deleteTarget
    if (single != null && (selectionOperation != null || selection != null && selection.singleOrNull() !== single ||
            previewState != null && previewState.entry !== single)) return null
    val normal = if (single == null) copy(selectionOperation = null) else copy(deleteTarget = null, previewState = null)
    val picked = if (single == null) selection ?: return null else setOf(single)
    if (!normal.canChooseFiles || !hasAllFilesAccess || menu != null || picked.size !in 1..MAX_TRASH_SELECTION) return null
    val visible = selectionEntries.associateBy { it.id }
    val paths = mutableSetOf<String>()
    for (item in picked) {
        val path = item.path ?: return null
        val relative = path.removePrefix("$rootPath/")
        if (visible[item.id] !== item || item.isDirectory || item.kind == FileKind.DIRECTORY ||
            resolveFilesPath(rootPath, relative) != path || relative.split('/').any { it.startsWith('.') } ||
            relative.substringBefore('/') == "Trash" || File(path).name != item.name || !paths.add(path)
        ) return null
        if (item.isMediaStore) {
            if (item.uriString == null || item.id != "ms:${item.uriString}") return null
        } else if (item.uriString != null || item.id != "file:$path") return null
    }
    return picked.toList()
}

internal data class FilesTrashRow(
    val id: Long,
    val generation: Long,
    val path: String,
    val bytes: Long,
    val modifiedSeconds: Long,
    val mediaType: Int,
    val download: Boolean,
) {
    fun matches(item: FileEntry, file: FilesReviewedEntry): Boolean {
        if (id <= 0 || generation <= 0 || path != item.path || path != file.path || file.entry.isDirectory ||
            item.name != file.entry.name || bytes != item.sizeBytes || bytes != file.entry.sizeBytes ||
            modifiedSeconds != file.entry.lastModifiedMs / 1000
        ) return false
        if (!item.isMediaStore) return item == file.entry
        if (item.lastModifiedMs != modifiedSeconds * 1000) return false
        val base = "content://media/external"
        return when (item.uriString) {
            "$base/file/$id" -> true
            "$base/downloads/$id" -> download
            "$base/images/media/$id" -> mediaType == FileColumns.MEDIA_TYPE_IMAGE
            "$base/video/media/$id" -> mediaType == FileColumns.MEDIA_TYPE_VIDEO
            "$base/audio/media/$id" -> mediaType == FileColumns.MEDIA_TYPE_AUDIO
            else -> false
        }
    }

    val supportsMediaPrompt: Boolean get() = when (mediaType) {
        FileColumns.MEDIA_TYPE_IMAGE, FileColumns.MEDIA_TYPE_VIDEO, FileColumns.MEDIA_TYPE_AUDIO -> true
        else -> false
    }

    fun requestUri() = ContentUris.withAppendedId(
        when (mediaType) {
            FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            FileColumns.MEDIA_TYPE_AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        },
        id,
    )
}

internal class FilesTrashTarget(val item: FileEntry, val file: FilesReviewedEntry, val row: FilesTrashRow)

internal class FilesTrashReview(
    internal val shown: FilesUiState,
    internal val version: String,
    internal val targets: List<FilesTrashTarget>,
) {
    val entries: List<FileEntry> = java.util.Collections.unmodifiableList(targets.map { it.item })
    private val consumed = AtomicBoolean()

    fun matches(current: FilesUiState): Boolean {
        if (current !== shown || !current.reviewingTrash) return false
        val picked = current.trashSelection() ?: return false
        return picked.size == entries.size && picked.indices.all { picked[it] === entries[it] }
    }

    internal fun claim(fresh: FilesTrashReview): Boolean =
        fresh.shown === shown && matches(shown) && version == fresh.version &&
            targets.size == fresh.targets.size && targets.indices.all { i ->
                val before = targets[i]
                val after = fresh.targets[i]
                before.item === after.item && before.row == after.row && before.file.matches(after.file)
            } && consumed.compareAndSet(false, true)

    internal fun visibleInTrash(versionNow: String, trash: List<FileEntry>): Boolean {
        if (!consumed.get() || versionNow != version || targets.isEmpty()) return false
        return targets.all { target ->
            val uri = "content://media/external/file/${target.row.id}"
            val found = trash.singleOrNull { it.uriString == uri } ?: return@all false
            found.id == "ms-trash:$uri" && found.isMediaStore && !found.isDirectory &&
                found.name == target.item.name && found.sizeBytes == target.item.sizeBytes &&
                found.path?.substringBeforeLast('/') == target.row.path.substringBeforeLast('/')
        }
    }
}

internal object FilesTrash {
    fun eligible(shown: FilesUiState): Boolean =
        Build.VERSION.SDK_INT >= 30 && shown.trashSelection() != null

    private suspend fun <T> safely(block: suspend () -> T?): T? = try {
        withContext(Dispatchers.IO) { block() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun prepare(context: Context, shown: FilesUiState): FilesTrashReview? = safely {
        if (Build.VERSION.SDK_INT < 30 || !shown.reviewingTrash ||
            !Environment.isExternalStorageManager() || shown.rootPath != AndroidFilesRepository.externalRootPath()
        ) return@safely null
        val selection = shown.trashSelection() ?: return@safely null
        val version = MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val onlyTrash = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
        val existing = context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(MediaColumns._ID), onlyTrash, null,
        )?.use { it.count } ?: return@safely null
        if (existing > MAX_TRASH_SELECTION - selection.size) return@safely null
        val seen = mutableSetOf<Long>()
        val targets = selection.map { item ->
            val path = item.path ?: return@safely null
            val file = AndroidFilesRepository.reviewEntry(path) ?: return@safely null
            val row = lookup(context, path) ?: return@safely null
            if (!seen.add(row.id) || !row.matches(item, file)) return@safely null
            FilesTrashTarget(item, file, row)
        }
        FilesTrashReview(shown, version, targets)
    }

    sealed interface Submission {
        data class Consent(val prompt: PendingIntent) : Submission
        data object CheckTrash : Submission
    }

    @Suppress("DEPRECATION")
    suspend fun submit(context: Context, review: FilesTrashReview, current: () -> Boolean): Submission? {
        if (!current()) return null
        val fresh = prepare(context, review.shown) ?: return null
        if (!current() || !review.claim(fresh)) return null
        return safely {
            if (Build.VERSION.SDK_INT < 30 || !Environment.isExternalStorageManager() || !current()) return@safely null
            val resolver = context.contentResolver
            if (fresh.targets.all { it.row.supportsMediaPrompt }) {
                val uris = fresh.targets.map { it.row.requestUri() }
                return@safely Submission.Consent(MediaStore.createTrashRequest(resolver, uris, true))
            }
            val edits = fresh.targets.mapTo(arrayListOf()) { target ->
                val row = target.row
                ContentProviderOperation.newUpdate(row.requestUri())
                    .withSelection(
                        "${MediaColumns.DATA} = ? AND ${MediaColumns.GENERATION_MODIFIED} = ? AND " +
                            "${MediaColumns.IS_PENDING} = 0 AND ${MediaColumns.IS_TRASHED} = 0",
                        arrayOf(row.path, row.generation.toString()),
                    )
                    .withValue(MediaColumns.IS_TRASHED, 1)
                    .withExpectedCount(1)
                    .build()
            }
            if (!current() || MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY) != fresh.version) {
                return@safely null
            }
            resolver.applyBatch(MediaStore.AUTHORITY, edits)
            Submission.CheckTrash
        }
    }

    suspend fun verified(context: Context, review: FilesTrashReview): Boolean = safely {
        if (Build.VERSION.SDK_INT < 30 || !Environment.isExternalStorageManager() ||
            review.shown.rootPath != AndroidFilesRepository.externalRootPath()
        ) return@safely false
        val trash = AndroidFilesRepository.loadSection(context, FilesSection.TRASH, review.shown.rootPath)
        review.visibleInTrash(MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY), trash)
    } == true

    @Suppress("DEPRECATION")
    private fun lookup(context: Context, path: String): FilesTrashRow? {
        val columns = arrayOf(
            MediaColumns._ID, MediaColumns.GENERATION_MODIFIED, MediaColumns.DATA, MediaColumns.SIZE,
            MediaColumns.DATE_MODIFIED, FileColumns.MEDIA_TYPE, MediaColumns.IS_DOWNLOAD, MediaColumns.DISPLAY_NAME,
        )
        return context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), columns,
            "${MediaColumns.DATA} = ? AND ${MediaColumns.IS_PENDING} = 0 AND ${MediaColumns.IS_TRASHED} = 0",
            arrayOf(path), null,
        )?.use { cursor ->
            if (cursor.count != 1 || !cursor.moveToFirst() || columns.indices.any { it != 6 && cursor.isNull(it) } ||
                cursor.getString(7) != File(path).name
            ) return@use null
            FilesTrashRow(
                cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getLong(3),
                cursor.getLong(4), cursor.getInt(5), !cursor.isNull(6) && cursor.getInt(6) == 1,
            )
        }
    }
}
