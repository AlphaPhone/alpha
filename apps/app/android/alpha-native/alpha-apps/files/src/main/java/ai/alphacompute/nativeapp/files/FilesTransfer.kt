package ai.alphacompute.nativeapp.files

import android.content.Context
import android.media.MediaScannerConnection
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val FILES_CHANGING = "A file change is still running"

class FilesDestination internal constructor(
    internal val path: String,
    internal val key: Any,
    internal val folders: List<FileEntry>,
) {
    internal fun current(): Boolean = runCatching {
        val directory = File(path).toPath()
        val attributes = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        attributes.isDirectory && attributes.fileKey() == key && directory.toRealPath() == directory
    }.getOrDefault(false)
}

// spec/app/files/change.md, "Story: Change my files"
internal object FilesTransfer {
    data class Result(
        val succeeded: Set<String>,
        val failed: Map<String, String>,
        val uncertain: Set<String>,
        val pendingIndex: Set<String> = emptySet(),
    )

    private val busy = AtomicBoolean()
    val running: Boolean get() = busy.get()
    private class Refused(val reason: String) : IOException()
    private fun checkItem(allowed: Boolean, reason: String = "Item changed or unavailable") {
        if (!allowed) throw Refused(reason)
    }

    private fun verified(root: Path, raw: String): Path {
        val path = File(raw).toPath()
        checkItem(root.isAbsolute && root.parent != null && path.startsWith(root) &&
            path.normalize() == path && path.toRealPath() == path && root.toRealPath() == root)
        return path
    }

    private fun Path.attrs() = Files.readAttributes(this, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    // spec/app/files/destination.md, "Story: Choose a destination"
    suspend fun folders(root: String, path: String): FilesDestination = withContext(Dispatchers.IO) {
        val here = verified(File(root).toPath(), path)
        val before = here.attrs()
        checkItem(before.isDirectory, "Folder unavailable")
        val children = Files.newDirectoryStream(here).use { listing ->
            listing.filter { !it.fileName.toString().startsWith(".") && Files.isDirectory(it, NOFOLLOW_LINKS) }
                .map { AndroidFilesRepository.fileToEntry(it.toFile()) }
                .sortedBy { it.name.lowercase() }
        }
        FilesDestination(path, requireNotNull(before.fileKey()), children).also {
            checkItem(it.current(), "Folder changed")
        }
    }

    /** What a confirmed move or copy came to, kept until Files is in front to tell it. */
    class Ended(val shown: FilesUiState, val changed: Boolean, val message: String)

    val ended = MutableStateFlow<Ended?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start(
        context: Context, shown: FilesUiState, selected: List<FileEntry>, destination: FilesDestination, move: Boolean,
    ): Job = scope.launch {
        ended.value = try {
            val result = transfer(context, shown.rootPath, selected, destination, move) { context.storageGranted() }
            val action = if (move) "Moved" else "Copied"
            if (result.succeeded.isEmpty() && result.uncertain.isEmpty()) {
                Ended(shown, false, result.failed.values.firstOrNull() ?: "Choose another folder")
            } else Ended(shown, true, when {
                result.uncertain.isNotEmpty() -> "Check the destination before retrying"
                result.failed.isNotEmpty() -> "$action ${result.succeeded.size} of ${selected.size}. ${result.failed.values.first()}"
                result.pendingIndex.isNotEmpty() -> "$action. Categories may take a moment to update."
                else -> "$action ${selected.size} " + if (selected.size == 1) "item" else "items"
            })
        } catch (_: Exception) {
            Ended(shown, false, "Couldn't confirm the change. Check Files.")
        }
    }

    suspend fun transfer(
        context: Context,
        root: String,
        entries: List<FileEntry>,
        destination: FilesDestination,
        move: Boolean,
        current: () -> Boolean = { true },
    ): Result = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        val storage = AndroidFilesRepository.externalRootPath()
        val device = runCatching { android.system.Os.lstat(storage).st_dev }.getOrNull()
        val result = execute(root, entries, destination.path, move, destinationKey = destination.key,
            current = { device != null && root == storage && job.isActive && current() },
            sameVolume = { android.system.Os.lstat(it.toString()).st_dev == device },
            mediaMatches = { AndroidFilesRepository.matchesTransferMedia(context, it) },
        )
        if (result.pendingIndex.isEmpty() || !destination.current()) return@withContext result
        val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { addAll(result.pendingIndex) }
        val complete = CompletableDeferred<Unit>()
        try {
            MediaScannerConnection.scanFile(context.applicationContext, pending.toTypedArray(), null) { path, uri ->
                if (uri != null && path != null) pending.remove(path)
                if (pending.isEmpty()) complete.complete(Unit)
            }
            withTimeoutOrNull(5_000) { complete.await() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext result
        }
        result.copy(pendingIndex = pending.toSet())
    }

    internal fun execute(
        root: String,
        entries: List<FileEntry>,
        destination: String,
        move: Boolean,
        current: () -> Boolean,
        sameVolume: (Path) -> Boolean,
        mediaMatches: (FileEntry) -> Boolean,
        destinationKey: Any? = null,
    ): Result {
        val selected = entries.toList()
        fun refuse(reason: String) = Result(emptySet(), selected.associate { it.id to reason }, emptySet())
        val paths = selected.mapNotNull { it.path }
        if (selected.map { it.id }.distinct().size != selected.size ||
            paths.distinct().size != paths.size) return refuse("Selection changed")
        val folders = selected.filter { it.isDirectory }.mapNotNull { it.path }.toSet()
        if (paths.any { path -> generateSequence(File(path).parentFile) { it.parentFile }.any { it.path in folders } }) {
            return refuse("Choose a folder or its contents")
        }
        if (!busy.compareAndSet(false, true)) return refuse("Another file change is running")
        try {
            val base = File(root).toPath()
            val done = linkedSetOf<String>()
            val failed = linkedMapOf<String, String>()
            val unsure = linkedSetOf<String>()
            val pendingIndex = linkedSetOf<String>()
            val (folder, folderKey) = try {
                checkItem(current())
                val directory = verified(base, destination)
                val observed = directory.attrs()
                checkItem(observed.isDirectory && sameVolume(directory))
                checkItem(destinationKey == null || observed.fileKey() == destinationKey)
                directory to requireNotNull(observed.fileKey())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return refuse("Folder unavailable")
            }
            for (entry in selected) {
                var committing = false
                val created = mutableListOf<Pair<Path, Any>>()
                try {
                    fun authorized() = checkItem(current(), "Selection changed")
                    authorized()
                    val source = verified(base, entry.path ?: throw Refused("Storage path unavailable"))
                    checkItem(source != base && source.fileName.toString() == entry.name && sameVolume(source))
                    checkItem(source.parent != folder && !folder.startsWith(source), "Choose another folder")
                    val target = folder.resolve(source.fileName)
                    checkItem(Files.notExists(target, NOFOLLOW_LINKS), "Name already in use")
                    val before = source.attrs()
                    checkItem(before.isDirectory == entry.isDirectory && (before.isDirectory || before.isRegularFile))
                    if (entry.isMediaStore) {
                        checkItem(before.isRegularFile && before.size() == entry.sizeBytes &&
                            before.lastModifiedTime().toMillis() / 1000L == entry.lastModifiedMs / 1000L && mediaMatches(entry))
                    } else {
                        checkItem(entry.uriString == null && AndroidFilesRepository.fileToEntry(source.toFile()) == entry)
                    }
                    val moved = mutableListOf<Pair<Path, Any>>()
                    val incoming = if (move) {
                        visit(source, null, sameVolume, ::authorized, moved)
                        source
                    } else {
                        authorized()
                        checkItem(verified(base, destination).attrs().fileKey() == folderKey)
                        val temp = Files.createTempDirectory(folder, ".alpha-copy-")
                        created.add(temp to requireNotNull(temp.attrs().fileKey()))
                        temp.resolve(source.fileName).also { visit(source, it, sameVolume, ::authorized, created) }
                    }
                    authorized()
                    checkItem(verified(base, destination).attrs().fileKey() == folderKey)
                    checkItem(verified(base, source.toString()).attrs().sameRevision(before))
                    checkItem(Files.notExists(target, NOFOLLOW_LINKS), "Name already in use")
                    val incomingKey = requireNotNull(incoming.attrs().fileKey())
                    if (!move) checkItem(incomingKey == created[1].second)
                    authorized()
                    committing = true
                    Files.move(incoming, target)
                    if (Files.notExists(incoming, NOFOLLOW_LINKS) && target.attrs().fileKey() == incomingKey) {
                        val indexed = mutableListOf<String>()
                        for ((path, key) in if (move) moved else created.drop(1)) {
                            val relative = incoming.relativize(path)
                            val published = target.resolve(relative)
                            if (base.relativize(published).any { it.toString().startsWith(".") }) continue
                            checkItem(published.toRealPath() == published)
                            val attributes = published.attrs()
                            checkItem(attributes.fileKey() == key)
                            if (attributes.isRegularFile) indexed.add(published.toString())
                        }
                        pendingIndex.addAll(indexed)
                        done.add(entry.id)
                    } else {
                        unsure.add(entry.id)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: FileAlreadyExistsException) {
                    committing = false
                    failed[entry.id] = "Name already in use"
                } catch (problem: Exception) {
                    if (committing) unsure.add(entry.id)
                    else failed[entry.id] = (problem as? Refused)?.reason ?: "Could not prepare item"
                } finally {
                    for ((path, key) in created.asReversed()) {
                        runCatching {
                            if (path.toRealPath() == path && path.attrs().fileKey() == key) Files.delete(path)
                        }
                    }
                }
            }
            return Result(done, failed, unsure, pendingIndex)
        } finally {
            busy.set(false)
        }
    }

    private fun BasicFileAttributes.sameRevision(other: BasicFileAttributes) =
        fileKey() == other.fileKey() && size() == other.size() && lastModifiedTime() == other.lastModifiedTime()

    private fun visit(
        from: Path,
        to: Path?,
        sameVolume: (Path) -> Boolean,
        authorized: () -> Unit,
        visited: MutableList<Pair<Path, Any>>,
        depth: Int = 0,
    ) {
        authorized()
        checkItem(depth <= 128 && from.toRealPath() == from && sameVolume(from))
        val before = from.attrs()
        checkItem(before.isDirectory || before.isRegularFile)
        if (to != null) checkItem(to.parent.toRealPath() == to.parent)
        if (before.isDirectory) {
            if (to != null) {
                Files.createDirectory(to)
                visited.add(to to requireNotNull(to.attrs().fileKey()))
            }
            Files.newDirectoryStream(from).use { children ->
                for (child in children) visit(child, to?.resolve(child.fileName), sameVolume, authorized, visited, depth + 1)
            }
        } else if (to != null) {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
            fun read(path: Path, output: FileChannel?): ByteArray {
                FileChannel.open(path, NOFOLLOW_LINKS, java.nio.file.StandardOpenOption.READ).use { input ->
                    while (input.read(buffer) >= 0) {
                        authorized()
                        buffer.flip()
                        digest.update(buffer.asReadOnlyBuffer())
                        if (output != null) while (buffer.hasRemaining()) output.write(buffer)
                        buffer.clear()
                    }
                }
                return digest.digest()
            }
            val expected = FileChannel.open(to, CREATE_NEW, WRITE).use { output ->
                visited.add(to to requireNotNull(to.attrs().fileKey()))
                read(from, output).also { output.force(true) }
            }
            checkItem(expected.contentEquals(read(to, null)), "Copy check failed")
        } else {
            visited.add(from to requireNotNull(before.fileKey()))
        }
        checkItem(from.attrs().sameRevision(before))
    }
}
