package ai.alphacompute.nativeapp.files

import ai.eliza.plugins.filesystem.browser.StorageBrowser
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TRASH_FOLDER = ".Trash-alpha"
internal const val DAY_MS = 86_400_000L

internal data class BinReview(val root: File, val path: String, val identity: String)
internal data class TrashResult(val restored: List<String>, val erased: Int)

// spec/app/files/trash.md, "Story: Delete into the Trash"
// spec/app/files/trash.md, "Story: See what is in the Trash"
internal class FilesTrash(roots: List<File>) {
    private val volumes = roots.distinct().associateWith { StorageBrowser(it, TRASH_FOLDER) }

    fun review(entry: FileEntry): BinReview {
        val file = File(requireNotNull(entry.path))
        require(file.isAbsolute && entry.canWrite && file.name == entry.name)
        val root = volumes.keys.filter { file.path.startsWith(it.path + "/") }.maxBy { it.path.length }
        val browser = volumes.getValue(root)
        val path = file.path.removePrefix(root.path + "/")
        val resolved = browser.resolve(path, false)
        val identity = requireNotNull(browser.reviewedIdentities(listOf(path)).single())
        require(resolved.isDirectory == entry.isDirectory)
        require(entry.isDirectory || resolved.length() == entry.sizeBytes)
        val precision = if (entry.isMediaStore) 1_000 else 1
        require(resolved.lastModified() / precision == entry.lastModifiedMs / precision)
        return BinReview(root, path, identity)
    }

    fun move(review: BinReview, now: Long): String {
        val browser = volumes.getValue(review.root)
        val result = browser.trash(listOf(review.path), now, listOf(review.identity)).single()
        check(result.status == "trashed")
        return itemId(review.root, requireNotNull(result.to))
    }

    fun moveReviewed(entries: List<FileEntry>, reviewed: List<BinReview>, now: Long, current: () -> Boolean): List<String> {
        require(entries.isNotEmpty() && reviewed.size == entries.size && reviewed.distinct().size == entries.size)
        check(current() && entries.map(::review) == reviewed)
        return reviewed.map {
            check(current())
            move(it, now)
        }
    }

    private fun itemId(root: File, mark: String) = "${root.path}/$TRASH_FOLDER/files/$mark"

    private fun read(now: Long): List<FileEntry> = volumes.flatMap { (root, browser) ->
        if (!root.isDirectory || !root.canRead()) throw IOException("Storage is unavailable")
        val records = File(root, "$TRASH_FOLDER/info")
        if (records.exists() && (!records.isDirectory || !records.canRead())) throw IOException("Trash is unavailable")
        browser.trashList(now).map { row ->
            val id = itemId(root, row.id)
            val attributes = Files.readAttributes(File(id).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            check(attributes.isDirectory == row.directory && (row.directory || attributes.isRegularFile))
            FileEntry(
                id = id,
                name = row.name,
                path = null,
                uriString = null,
                isDirectory = row.directory,
                sizeBytes = row.size,
                lastModifiedMs = row.deletedAt,
                mimeType = row.mime,
                canWrite = false,
                trashOrigin = File(root, row.origin).path,
                trashRevision = "${attributes.fileKey()}:${attributes.creationTime()}:${attributes.lastModifiedTime()}:${attributes.size()}",
            )
        }
    }

    fun list(now: Long) = read(now).sortedByDescending { it.lastModifiedMs }

    // spec/app/files/trash.md, "Story: Bring something back"
    // spec/app/files/trash.md, "Confirming erases exactly the entries shown"
    fun finish(listing: List<FileEntry>?, selected: Set<String>, erase: Boolean, now: Long): TrashResult {
        require(selected.isNotEmpty() && (listing != null || (!erase && selected.size == 1)))
        val live = list(now)
        require(listing == null || listing == live)
        val requested = live.filter { it.id in selected }
        require(requested.size == selected.size)
        val restored = mutableListOf<String>()
        var erased = 0
        for ((root, browser) in volumes) {
            val marks = requested.filter { it.id.startsWith(itemId(root, "")) }.map { it.id.substringAfterLast('/') }
            if (marks.isEmpty()) continue
            if (erase) erased += browser.emptyTrash(marks)
            else browser.restore(marks).filter { it.status == "restored" }.mapTo(restored) { File(it.to).name }
        }
        return TrashResult(restored, erased)
    }

    companion object {
        private val worker = Dispatchers.IO.limitedParallelism(1)

        suspend fun <T> access(context: Context, current: () -> Boolean, work: FilesTrash.() -> T): T =
            withContext(worker) {
                val roots = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    context.getSystemService(StorageManager::class.java).storageVolumes
                        .filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
                        .map { requireNotNull(it.directory) }
                } else listOf(Environment.getExternalStorageDirectory())
                check(roots.isNotEmpty() && current())
                FilesTrash(roots).work()
            }
    }
}
