package ai.alphacompute.nativeapp.files

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_TRASH_SELECTION = 200

enum class FilesTrashAction { TRASH, RESTORE, ERASE }

internal val FilesUiState.reviewingTrash: Boolean
    get() = selectionOperation == FilesSelectionOperation.DELETE ||
        deleteTarget != null && (section != FilesSection.TRASH || FilesTrashActions.canManage(deleteTarget))

private val primaryTrashUri = Regex("content://media/external_primary/file/([1-9][0-9]*)")
private val trashPath = Regex("""[.]trashed-[0-9]+-(.+)""")

private fun FileEntry.primaryTrashId(): Long? {
    if (!isMediaStore || isDirectory || kind == FileKind.DIRECTORY || path.isNullOrBlank()) return null
    val uri = uriString ?: return null
    val row = primaryTrashUri.matchEntire(uri)?.groupValues?.get(1)?.toLongOrNull() ?: return null
    if (trashPath.matchEntire(File(path).name)?.groupValues?.get(1) != name) return null
    if (!id.startsWith("ms-trash:$uri@")) return null
    val parts = id.removePrefix("ms-trash:$uri@").split(':')
    if (parts.size != 2 || parts.any { (it.toLongOrNull() ?: 0) <= 0 }) return null
    return row
}

private fun FilesUiState.reviewItems(action: FilesTrashAction): List<FileEntry>? {
    if (action == FilesTrashAction.TRASH) return trashSelection()
    val item = deleteTarget ?: return null
    if (section != FilesSection.TRASH || isHomeScreen || isOpenDocumentMode || !hasAllFilesAccess ||
        listing != FilesListing.READY || selection != null || selectionOperation != null || selectedInfoEntry != null ||
        menu != null || nameDraft != null || resolvingDocument || previewState != null ||
        reviewingErase || trashMarked.isNotEmpty() ||
        !FilesTrashActions.canManage(item) || visibleEntries.singleOrNull { it.id == item.id } !== item
    ) return null
    return listOf(item)
}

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
        if (visible[item.id] !== item || !item.canWrite || item.isDirectory != (item.kind == FileKind.DIRECTORY) ||
            (item.isDirectory && item.isMediaStore) ||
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
    val added: Long,
    val trashed: Boolean = false,
) {
    fun original(root: String): String? {
        if (!trashed || added <= 0 || generation <= 0 || id <= 0 || !path.startsWith("$root/")) return null
        val name = trashPath.matchEntire(File(path).name)?.groupValues?.get(1) ?: return null
        val folder = path.substringBeforeLast('/')
        val candidate = "$folder/$name"
        val relative = candidate.removePrefix("$root/")
        if (relative.split('/').any { it.startsWith('.') } || relative.substringBefore('/') == "Trash") return null
        return candidate.takeIf { resolveFilesPath(root, relative) == candidate }
    }

    fun matchesTrash(item: FileEntry, root: String): Boolean {
        val destination = original(root) ?: return false
        return item.primaryTrashId() == id && item.id == "ms-trash:${item.uriString}@$added:$generation" &&
            item.path == path && item.name == File(destination).name && item.sizeBytes == bytes &&
            item.lastModifiedMs == modifiedSeconds * 1000
    }

    fun matches(item: FileEntry, file: FilesReviewedEntry): Boolean {
        if (trashed || id <= 0 || generation <= 0 || added <= 0 || path != item.path || path != file.path || file.entry.isDirectory ||
            item.name != file.entry.name || bytes != item.sizeBytes || bytes != file.entry.sizeBytes ||
            modifiedSeconds != file.entry.lastModifiedMs / 1000
        ) return false
        if (!item.isMediaStore) return item == file.entry
        if (item.lastModifiedMs != modifiedSeconds * 1000) return false
        val base = if (item.uriString?.startsWith("content://media/external_primary/") == true) {
            "content://media/external_primary"
        } else "content://media/external"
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
    val action: FilesTrashAction = FilesTrashAction.TRASH,
    val journal: List<BinReview> = emptyList(),
) {
    val entries: List<FileEntry> = java.util.Collections.unmodifiableList(
        if (journal.isEmpty()) targets.map { it.item } else requireNotNull(shown.trashSelection())
    )
    private val consumed = AtomicBoolean()
    private val awaitingGrant = AtomicBoolean()
    private val applied = AtomicBoolean()

    fun matches(current: FilesUiState): Boolean {
        if (current !== shown || current.trashAction != action || !current.reviewingTrash) return false
        val picked = current.reviewItems(action) ?: return false
        return picked.size == entries.size && picked.indices.all { picked[it] === entries[it] }
    }

    private fun unchanged(fresh: FilesTrashReview): Boolean =
        fresh.shown === shown && action == fresh.action && matches(shown) && version == fresh.version && journal == fresh.journal &&
            targets.size == fresh.targets.size && targets.indices.all { i ->
                val before = targets[i]
                val after = fresh.targets[i]
                before.item === after.item && before.row == after.row && before.file.matches(after.file)
            }

    internal fun claim(fresh: FilesTrashReview) = unchanged(fresh) && consumed.compareAndSet(false, true)
    internal fun awaitGrant() = consumed.get() && action != FilesTrashAction.TRASH &&
        targets.singleOrNull()?.row?.supportsMediaPrompt == true && awaitingGrant.compareAndSet(false, true)
    internal fun claimGranted(fresh: FilesTrashReview) = awaitingGrant.compareAndSet(true, false) && unchanged(fresh)
    internal fun recordWrite(count: Int): Boolean {
        if (action == FilesTrashAction.TRASH || !consumed.get() || count != 1) return false
        return applied.compareAndSet(false, true)
    }

    internal fun verifiedRows(versionNow: String, rows: List<FilesTrashRow>): Boolean {
        if (!consumed.get() || versionNow != version || targets.isEmpty()) return false
        if (action == FilesTrashAction.ERASE) return applied.get() && rows.isEmpty()
        if (action == FilesTrashAction.RESTORE && !applied.get()) return false
        if (rows.size != targets.size) return false
        val remaining = HashMap<Long, FilesTrashRow>(rows.size)
        for (row in rows) if (remaining.put(row.id, row) != null) return false
        return targets.all { target ->
            val before = target.row
            val after = remaining.remove(before.id) ?: return@all false
            before.added > 0 && after.added == before.added && after.generation > before.generation &&
                after.bytes == before.bytes && after.mediaType == before.mediaType &&
                if (action == FilesTrashAction.TRASH) after.original(shown.rootPath) == before.path
                else !after.trashed && after.path == before.original(shown.rootPath)
        }
    }
}

internal object FilesTrashActions {
    fun canManage(item: FileEntry) = item.primaryTrashId() != null

    fun eligible(shown: FilesUiState): Boolean =
        Build.VERSION.SDK_INT >= 30 && shown.trashSelection() != null

    private suspend fun <T> safely(block: suspend () -> T?): T? = try {
        withContext(Dispatchers.IO) { block() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    private fun enabled(shown: FilesUiState) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() &&
        shown.rootPath == AndroidFilesRepository.externalRootPath()

    suspend fun prepare(
        context: Context,
        shown: FilesUiState,
        action: FilesTrashAction,
        current: () -> Boolean,
    ): FilesTrashReview? = safely {
        if (!current() || !enabled(shown) || action != shown.trashAction || !shown.reviewingTrash) return@safely null
        val selection = shown.reviewItems(action) ?: return@safely null
        val version = MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val seen = mutableSetOf<Long>()
        val targets = selection.filterNot { it.isDirectory }.map { item ->
            currentCoroutineContext().ensureActive()
            val path = item.path ?: return@safely null
            val file = AndroidFilesRepository.reviewEntry(path) ?: return@safely null
            val row = if (action == FilesTrashAction.TRASH) {
                lookup(context, path)?.takeIf { it.matches(item, file) }
            } else {
                val id = item.primaryTrashId() ?: return@safely null
                readRows(context, listOf(id), MediaStore.MATCH_ONLY)?.singleOrNull()?.takeIf {
                    it.matchesTrash(item, shown.rootPath) && !file.entry.isDirectory &&
                        file.entry.sizeBytes == it.bytes && file.entry.lastModifiedMs / 1000 == it.modifiedSeconds
                }
            } ?: return@safely null
            if (!seen.add(row.id)) return@safely null
            FilesTrashTarget(item, file, row)
        }
        val media = targets.count { it.row.supportsMediaPrompt }
        if (media != 0 && media != selection.size) return@safely null
        val journal = if (action == FilesTrashAction.TRASH && media == 0) {
            FilesTrash.access(context, current) { selection.map(::review) }
        } else emptyList()
        FilesTrashReview(shown, version, targets, action, journal)
    }

    sealed interface Submission {
        data class Consent(val prompt: PendingIntent) : Submission
        data class Journal(val marks: List<String>) : Submission
        data object CheckTrash : Submission
    }

    @Suppress("DEPRECATION")
    suspend fun submit(context: Context, review: FilesTrashReview, current: () -> Boolean): Submission? {
        if (!current()) return null
        val fresh = prepare(context, review.shown, review.action, current) ?: return null
        if (!current() || !review.claim(fresh)) return null
        return safely {
            if (Build.VERSION.SDK_INT < 30 || !Environment.isExternalStorageManager() || !current()) return@safely null
            val resolver = context.contentResolver
            if (MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY) != review.version) return@safely null
            if (review.action != FilesTrashAction.TRASH) {
                val row = fresh.targets.single().row
                if (row.supportsMediaPrompt) {
                    val grant = MediaStore.createWriteRequest(resolver, listOf(row.requestUri()))
                    return@safely if (current() && review.awaitGrant()) Submission.Consent(grant) else null
                }
                return@safely if (writeReviewed(context, review, current)) Submission.CheckTrash else null
            }
            if (review.journal.isNotEmpty()) {
                val marks = FilesTrash.access(context, current) {
                    moveReviewed(review.entries, review.journal, System.currentTimeMillis(), current)
                }
                return@safely Submission.Journal(marks)
            }
            if (fresh.targets.isEmpty() || !fresh.targets.all { it.row.supportsMediaPrompt }) return@safely null
            Submission.Consent(MediaStore.createTrashRequest(resolver, fresh.targets.map { it.row.requestUri() }, true))
        }
    }

    suspend fun finishConsent(context: Context, review: FilesTrashReview, current: () -> Boolean): Boolean {
        if (!current() || review.action == FilesTrashAction.TRASH) return false
        val fresh = prepare(context, review.shown, review.action, current) ?: return false
        if (!current() || !review.claimGranted(fresh)) return false
        if (safely { writeReviewed(context, review, current) } != true) return false
        return current() && verified(context, review)
    }

    @Suppress("DEPRECATION")
    private fun writeReviewed(context: Context, review: FilesTrashReview, current: () -> Boolean): Boolean {
        val target = review.targets.singleOrNull() ?: return false
        val row = target.row
        if (!enabled(review.shown) || !row.matchesTrash(target.item, review.shown.rootPath) || !current()) return false
        val query = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaColumns._ID} = ? AND ${MediaColumns.DATA} = ? AND ${MediaColumns.GENERATION_ADDED} = ? AND " +
                    "${MediaColumns.GENERATION_MODIFIED} = ? AND ${MediaColumns.IS_PENDING} = 0 AND ${MediaColumns.IS_TRASHED} = 1")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(row.id.toString(), row.path, row.added.toString(), row.generation.toString()))
        }
        val resolver = context.contentResolver
        val uri = row.requestUri()
        val latest = readRows(context, listOf(row.id), MediaStore.MATCH_ONLY)?.singleOrNull()
        if (latest != row || MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY) != review.version) return false
        if (review.action == FilesTrashAction.RESTORE) {
            val destination = row.original(review.shown.rootPath)?.let(::File) ?: return false
            if (!vacant(destination)) return false
        }
        if (!current() || !enabled(review.shown)) return false
        val count = when (review.action) {
            FilesTrashAction.RESTORE -> resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, 0) }, query)
            FilesTrashAction.ERASE -> resolver.delete(uri, query)
            FilesTrashAction.TRASH -> return false
        }
        return review.recordWrite(count)
    }

    internal fun vacant(destination: File): Boolean {
        val parent = destination.parentFile ?: return false
        return parent.canonicalFile == parent.absoluteFile && parent.isDirectory &&
            Files.notExists(destination.toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    suspend fun verified(context: Context, review: FilesTrashReview): Boolean = safely {
        if (!enabled(review.shown)) return@safely false
        val mode = when (review.action) {
            FilesTrashAction.TRASH -> MediaStore.MATCH_ONLY
            FilesTrashAction.RESTORE -> MediaStore.MATCH_EXCLUDE
            FilesTrashAction.ERASE -> MediaStore.MATCH_INCLUDE
        }
        val rows = readRows(context, review.targets.map { it.row.id }, mode) ?: return@safely false
        review.verifiedRows(MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY), rows) && enabled(review.shown)
    } == true

    internal fun requestedIds(ids: List<Long>): Array<String>? =
        ids.takeIf { it.size in 1..MAX_TRASH_SELECTION && it.all { id -> id > 0 } && it.distinct().size == it.size }
            ?.map { it.toString() }?.toTypedArray()

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readRows(context: Context, ids: List<Long>, mode: Int): List<FilesTrashRow>? {
        val args = requestedIds(ids) ?: return null
        return queryRows(context, "${MediaColumns._ID} IN (${args.joinToString(",") { "?" }})", args, mode)
    }

    @Suppress("DEPRECATION")
    @RequiresApi(Build.VERSION_CODES.R)
    private fun lookup(context: Context, path: String): FilesTrashRow? =
        queryRows(context, "${MediaColumns.DATA} = ?", arrayOf(path), MediaStore.MATCH_EXCLUDE)?.singleOrNull()

    @Suppress("DEPRECATION")
    @RequiresApi(Build.VERSION_CODES.R)
    private fun queryRows(context: Context, where: String, args: Array<String>, mode: Int): List<FilesTrashRow>? {
        val columns = arrayOf(
            MediaColumns._ID, MediaColumns.GENERATION_MODIFIED, MediaColumns.DATA, MediaColumns.SIZE,
            MediaColumns.DATE_MODIFIED, FileColumns.MEDIA_TYPE, MediaColumns.IS_DOWNLOAD, MediaColumns.DISPLAY_NAME,
            MediaColumns.GENERATION_ADDED, MediaColumns.IS_TRASHED, MediaColumns.IS_PENDING, MediaColumns.VOLUME_NAME,
        )
        val query = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, mode)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
        }
        return context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), columns, query, null,
        )?.use { cursor ->
            if (cursor.count > args.size) return@use null
            val rows = mutableListOf<FilesTrashRow>()
            while (cursor.moveToNext()) {
                if (columns.indices.any { it != 6 && cursor.isNull(it) } || cursor.getInt(10) != 0 ||
                    cursor.getString(11) != MediaStore.VOLUME_EXTERNAL_PRIMARY) return@use null
                val path = cursor.getString(2)
                val hidden = cursor.getInt(9) == 1
                val name = cursor.getString(7)
                val actual = File(path).name
                if (name != actual && (!hidden || name != trashPath.matchEntire(actual)?.groupValues?.get(1))) return@use null
                if (mode == MediaStore.MATCH_ONLY && !hidden || mode == MediaStore.MATCH_EXCLUDE && hidden) return@use null
                rows += FilesTrashRow(
                    cursor.getLong(0), cursor.getLong(1), path, cursor.getLong(3),
                    cursor.getLong(4), cursor.getInt(5), !cursor.isNull(6) && cursor.getInt(6) == 1,
                    cursor.getLong(8), hidden,
                )
            }
            rows
        }
    }
}
