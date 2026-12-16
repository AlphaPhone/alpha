package ai.alphacompute.nativeapp.files

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaActionCallback
import ai.alphacompute.ipc.IAlphaFilesActionSource
import ai.alphacompute.nativeapp.common.ipc.AgentOpenTarget
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import android.content.Context
import android.os.Binder
import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.lang.ref.WeakReference
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface FilesRequestedAction {
    data class Open(val path: String) : FilesRequestedAction
    data class Filter(val section: FilesSection, val directory: String?, val kind: FileKind?, val query: String) : FilesRequestedAction {
        fun matches(state: FilesUiState): Boolean = state.section == section && !state.isLoading && !state.isHomeScreen &&
            state.kindFilter == kind && state.searchQuery == query && (directory == null || state.currentDirectoryPath == directory)
    }

    companion object {
        // spec/app/files/index.md, "Another area opens Files at Downloads: the Download folder of the main volume where the phone has one, else the Downloads category; the owner's own move to the top, a volume or a category ends that walk"
        fun isDownloadsView(route: AgentOpenTarget?): Boolean = route != null &&
            AlphaAgentOpenRouter.hostMatchesView(route.host, "files") && route.pathSegments == listOf("downloads") &&
            route.queryParams.isEmpty() && route.payloadString("filesAction", "search", "q", "sort", "kind", "folder") == null

        suspend fun downloads(root: String, readable: suspend (String) -> Boolean): Filter {
            val folder = resolveFilesPath(root, "Download")?.takeIf { readable(it) }
            return Filter(if (folder == null) FilesSection.DOWNLOADS else FilesSection.BROWSE, folder, null, "")
        }

        fun parse(request: VerifiedAgentOpen, root: String): FilesRequestedAction? {
            val route = request.parseTarget() ?: return null
            if (route.host != "files" || route.pathSegments.size != 1 || request.claimId.isNullOrBlank()) return null
            val segment = route.firstSegment()
            if (route.payloadString("filesAction") == "open") {
                if (segment != "open" || route.queryParams.keys != setOf("path")) return null
                val path = route.query("path") ?: return null
                return Open(resolveFilesPath(root, path) ?: return null)
            }
            if (route.payloadString("filesAction") != "filter") return null
            return parseFilter(route, root)
        }

        fun parseFilter(route: AgentOpenTarget, root: String): Filter? {
            if (route.host != "files" || route.pathSegments.size != 1 ||
                route.queryParams.keys.any { it !in setOf("q", "kind", "folder") }
            ) return null
            val section = FilesSection.fromWire(route.firstSegment()) ?: return null
            if (section == FilesSection.TRASH) return null
            val directory = route.query("folder")?.let {
                if (section != FilesSection.BROWSE) return null
                resolveFilesPath(root, it) ?: return null
            }
            val kind = when (route.query("kind")) {
                null -> null
                "image" -> FileKind.IMAGE
                "video" -> FileKind.VIDEO
                "audio" -> FileKind.AUDIO
                "document" -> FileKind.DOCUMENT
                "pdf" -> FileKind.PDF
                "folder" -> FileKind.DIRECTORY
                else -> return null
            }
            val query = route.query("q").orEmpty()
            if (query.length > 120 || query.any { it.isISOControl() }) return null
            return Filter(section, directory ?: root.takeIf { section == FilesSection.BROWSE }, kind, query)
        }
    }
}

data class FilesEntryIdentity(
    val device: Long,
    val inode: Long,
    val size: Long,
    val modified: Long,
    val modifiedNs: Long,
    val changed: Long,
    val changedNs: Long,
)

internal class FilesReviewedEntry private constructor(
    val path: String,
    val entry: FileEntry,
    private val identity: FilesEntryIdentity,
    val listed: FileEntry,
) {
    constructor(path: String, entry: FileEntry, identity: FilesEntryIdentity) : this(path, entry, identity, entry)

    fun matches(other: FilesReviewedEntry?): Boolean = other != null && path == other.path &&
        entry == other.entry && identity == other.identity && listed == other.listed

    // spec/app/files/index.md, "A reviewed exact path opens its file or folder; a shown position is bound to the same path at review"
    fun forMediaRow(row: FileEntry, current: (FileEntry) -> Boolean): FilesReviewedEntry? {
        if (!row.isMediaStore || row.uriString == null || row.id != "ms:${row.uriString}" ||
            row.isDirectory || row.trashOrigin != null || row.trashRevision != null ||
            entry.isMediaStore || entry.uriString != null || entry.isDirectory || entry.id != "file:$path" ||
            (row.kind != FileKind.PDF && row.kind != FileKind.IMAGE) || row.kind != entry.kind ||
            row.path != path || entry.path != path || row.name != entry.name ||
            row.sizeBytes != entry.sizeBytes || row.sizeBytes != identity.size ||
            row.lastModifiedMs != identity.modified * 1000L || entry.lastModifiedMs / 1000L != identity.modified ||
            row.previewIdentity != identity || entry.previewIdentity != identity || !current(row)
        ) return null
        return FilesReviewedEntry(path, entry, identity, row)
    }
}

private fun FilesScreenFrame.idleForAction(): Boolean = visible.isNotEmpty() && with(state) {
    hasAllFilesAccess && !isHomeScreen && section != FilesSection.TRASH && !isLoading && !hasOwnerDialog &&
        !isOpenDocumentMode && selection == null && previewState == null && selectedInfoEntry == null && menu == null && statusMessage == null
}

/** An opaque challenge stays inside the signed Binder pair. Re-rendering the same public counts cannot revive it. */
internal class FilesTurnFrame private constructor(
    private val token: String,
    private val session: ResidentSession,
    private val frame: FilesScreenFrame,
    private val started: Long,
) {
    fun matches(ticket: String?, owner: ResidentSession, current: FilesScreenFrame?, now: Long) =
        ticket == token && owner === session && frame === current && now - started in 0L..180_000L

    companion object {
        fun bind(token: String, owner: ResidentSession, current: FilesScreenFrame, now: Long): FilesTurnFrame? =
            if (token.isBlank() || !current.idleForAction()) null else FilesTurnFrame(token, owner, current, now)
    }
}

/** A ticket names only this owner session, app visit and exact rendered listing. */
internal class FilesActionReview private constructor(
    val ticket: String,
    private val owner: ResidentSession,
    val frame: FilesScreenFrame,
    val folder: String?,
    val entry: FileEntry?,
    private val started: Long,
    private val pinned: FilesReviewedEntry? = null,
    val filter: FilesRequestedAction.Filter? = null,
) {
    private var submitted = false

    suspend fun stillPresent(context: Context): Boolean {
        val original = pinned ?: return true
        return original.matches(AndroidFilesRepository.reviewForOpen(context, original.path, original.listed))
    }

    fun matches(id: String, session: ResidentSession?, current: FilesScreenFrame?, now: Long): Boolean =
        !submitted && id == ticket && owner === session && frame === current && now - started in 0L..180_000L

    fun consume(id: String, session: ResidentSession?, current: FilesScreenFrame?, now: Long): Boolean {
        if (!matches(id, session, current, now)) return false
        submitted = true
        return true
    }

    companion object {
        fun prepare(
            ticket: String,
            owner: ResidentSession,
            frame: FilesScreenFrame,
            parent: String?,
            name: String?,
            shown: Int,
            now: Long,
            pinned: FilesReviewedEntry? = null,
            filter: FilesRequestedAction.Filter? = null,
        ): FilesActionReview? {
            val state = frame.state
            if (ticket.isBlank() || !frame.idleForAction()) return null
            if (filter != null) {
                if (parent != null || name != null || shown != 0 || pinned != null) return null
                return FilesActionReview(ticket, owner, frame, null, null, now, filter = filter)
            }
            if (name == null) {
                val activeDirectory = state.currentDirectoryPath.takeIf {
                    state.section == FilesSection.BROWSE && !state.isHomeScreen
                }
                val entry = when {
                    shown > 0 && parent == null -> state.visibleEntries.getOrNull(shown - 1)
                    shown == 0 && !parent.isNullOrEmpty() && pinned != null &&
                        matchesRequestedOpenPath(state.rootPath, activeDirectory, parent, pinned.path) -> pinned.entry
                    else -> null
                } ?: return null
                if (pinned != null && pinned.listed != entry) return null
                if (entry.isMediaStore && (pinned == null || pinned.entry.isMediaStore)) return null
                return FilesActionReview(ticket, owner, frame, null, pinned?.entry ?: entry, now, pinned)
            }
            if (shown != 0 || state.section != FilesSection.BROWSE || state.showsFilter || parent == null ||
                name.trim() != name || FilesOrganizer.validateFileName(name) != null || name.any { it.isISOControl() }
            ) return null
            val path = resolveFilesPath(state.rootPath, parent) ?: return null
            if (path != state.currentDirectoryPath || state.entries.any { it.name == name }) return null
            return FilesActionReview(ticket, owner, frame, name, null, now)
        }
    }
}

internal fun resolveFilesPath(root: String, relative: String): String? {
    if (relative.isEmpty()) return root
    if (relative.length > 1024 || relative.split('/').any {
            it.trim() != it || it.any { c -> c.isISOControl() } || FilesOrganizer.validateFileName(it) != null
        }
    ) return null
    return "$root/$relative"
}

private fun isVisibleStorageSegment(segment: String): Boolean =
    segment.isNotEmpty() && !segment.startsWith('.') && segment.trim() == segment &&
        segment.none { it.isISOControl() } && FilesOrganizer.validateFileName(segment) == null

private fun isVisibleRelativePath(relative: String): Boolean {
    if (relative.isEmpty() || relative.length > 1024) return false
    val segments = relative.split('/')
    return segments.isNotEmpty() && !segments.first().equals("Android", ignoreCase = true) &&
        segments.all(::isVisibleStorageSegment)
}

internal fun matchesRequestedOpenPath(
    root: String,
    currentDirectoryPath: String?,
    requested: String,
    resolvedPath: String,
): Boolean {
    val exact = resolveFilesPath(root, requested) ?: return false
    if (resolvedPath == exact) return true
    if (requested.isEmpty() || '/' in requested || requested.startsWith('.')) return false
    if (!resolvedPath.startsWith("$root/")) return false
    val relative = resolvedPath.removePrefix("$root/")
    if (!isVisibleRelativePath(relative)) return false
    val segments = relative.split('/')
    if (segments.size < 2 || segments.last() != requested) return false
    if (segments.size == 2) return true
    return currentDirectoryPath != null && resolvedPath == "$currentDirectoryPath/$requested"
}

private fun readableNonSymlinkPath(file: File): String? {
    val path = file.toPath()
    if (Files.isSymbolicLink(path) || !file.exists() || !file.canRead()) return null
    val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return null
    return file.absolutePath.takeIf { canonical == it }
}

internal fun resolveOpenTargetPath(rootPath: String, currentDirectoryPath: String?, requested: String): String? {
    if (rootPath.isEmpty()) return null
    val rootFile = File(rootPath)
    if (!rootFile.isDirectory || Files.isSymbolicLink(rootFile.toPath())) return null
    if (runCatching { rootFile.canonicalPath }.getOrNull() != rootFile.absolutePath) return null
    val exact = resolveFilesPath(rootPath, requested) ?: return null
    val exactFile = File(exact)
    if (exactFile.exists() || Files.isSymbolicLink(exactFile.toPath())) {
        return readableNonSymlinkPath(exactFile)
    }
    if (requested.isEmpty() || '/' in requested || requested.startsWith('.')) return null
    if (currentDirectoryPath != null && currentDirectoryPath != rootPath && currentDirectoryPath.startsWith("$rootPath/")) {
        val currentRelative = currentDirectoryPath.removePrefix("$rootPath/")
        if (isVisibleRelativePath(currentRelative)) {
            val currentDir = File(currentDirectoryPath)
            if (currentDir.isDirectory && !Files.isSymbolicLink(currentDir.toPath()) &&
                runCatching { currentDir.canonicalPath }.getOrNull() == currentDir.absolutePath
            ) {
                val inCurrent = File(currentDir, requested)
                if (inCurrent.exists() || Files.isSymbolicLink(inCurrent.toPath())) {
                    return readableNonSymlinkPath(inCurrent)
                }
            }
        }
    }
    val topLevel = rootFile.listFiles() ?: return null
    var uniqueMatch: String? = null
    for (dir in topLevel) {
        val name = dir.name
        if (!isVisibleStorageSegment(name) || name.equals("Android", ignoreCase = true)) continue
        if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) continue
        if (runCatching { dir.canonicalPath }.getOrNull() != dir.absolutePath) continue
        val candidate = File(dir, requested)
        val candidatePath = candidate.toPath()
        if (Files.isSymbolicLink(candidatePath)) return null
        if (!candidate.exists()) continue
        val valid = readableNonSymlinkPath(candidate) ?: return null
        if (uniqueMatch != null) return null
        uniqueMatch = valid
    }
    return uniqueMatch
}

internal fun filesReceipt(action: String): String = """{"view":"files","action":"$action"}"""

internal suspend fun resolveFilesActionOwner(
    current: () -> ResidentSession?,
    awaitOwner: suspend () -> ResidentSession?,
    remainingMs: Long,
    maxWaitMs: Long = 1_500L,
): ResidentSession? {
    current()?.let { return it }
    if (remainingMs !in 1L..5_000L) return null
    return withTimeoutOrNull(minOf(remainingMs, maxWaitMs)) { awaitOwner() }
}

/** Only Core receives this callback through its signature-protected registration. No activity switch is needed. */
internal class FilesActionSource(activity: FilesActivity) : IAlphaFilesActionSource.Stub() {
    private val host = WeakReference(activity)
    private var pending: FilesActionReview? = null
    private var turn: FilesTurnFrame? = null
    private var lastOwner: ResidentSession? = null

    fun retire() {
        pending = null
        turn = null
    }

    fun syncOwner(owner: ResidentSession?) {
        if (lastOwner != null && lastOwner !== owner) retire()
        lastOwner = owner
    }

    override fun bindFrame(
        ownerScope: String?, epoch: Long, deadlineMs: Long, visit: String?, reply: IAlphaActionCallback?,
    ) = respond(ownerScope, epoch, deadlineMs, visit, reply) { owner, frame, id ->
        turn = FilesTurnFrame.bind(id, owner, frame, SystemClock.elapsedRealtime())
        "ready".takeIf { turn != null }
    }

    override fun prepareBound(
        ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, visit: String?, path: String?, shown: Int,
        filterUri: String?, reply: IAlphaActionCallback?,
    ) = respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, frame, id ->
        if (turn?.matches(visit, owner, frame, SystemClock.elapsedRealtime()) != true) return@respond null
        turn = null
        val filter = if (filterUri == null) null else {
            if (path != null || shown != 0) return@respond null
            val route = AlphaAgentOpenRouter.parse(filterUri) ?: return@respond null
            FilesRequestedAction.parseFilter(route, frame.state.rootPath) ?: return@respond null
        }
        prepareAction(id, owner, frame, path, null, shown, filter)
    }

    override fun prepare(
        ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, parent: String?, name: String?, shown: Int,
        reply: IAlphaActionCallback?,
    ) = respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, frame, id ->
        prepareAction(id, owner, frame, parent, name, shown, null)
    }

    private suspend fun FilesActivity.prepareAction(
        id: String, owner: ResidentSession, frame: FilesScreenFrame, parent: String?, name: String?, shown: Int,
        filter: FilesRequestedAction.Filter?,
    ): String? {
        pending = null
        val listed = if (shown > 0) frame.state.visibleEntries.getOrNull(shown - 1) else null
        val activeDirectory = frame.state.currentDirectoryPath.takeIf {
            frame.state.section == FilesSection.BROWSE && !frame.state.isHomeScreen
        }
        val path = if (name != null || filter != null) null else when {
            shown > 0 && parent == null -> listed?.path ?: return null
            shown == 0 && !parent.isNullOrEmpty() -> withContext(Dispatchers.IO) {
                resolveOpenTargetPath(frame.state.rootPath, activeDirectory, parent)
            } ?: return null
            else -> return null
        }
        val pin = if (path == null) null else AndroidFilesRepository.reviewForOpen(this, path, listed) ?: return null
        if (frame !== filesFrame() || owner !== filesOwner()) return null
        pending = FilesActionReview.prepare(id, owner, frame, parent, name, shown, SystemClock.elapsedRealtime(), pin, filter)
        return "ready".takeIf { pending != null }
    }

    override fun verify(ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, reply: IAlphaActionCallback?) =
        respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, _, id ->
            val request = pending ?: return@respond null
            "ready".takeIf {
                request.ticket == id && request.stillPresent(this) && request === pending && owner === filesOwner() &&
                    request.matches(id, owner, filesFrame(), SystemClock.elapsedRealtime())
            }
        }

    override fun commit(ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, reply: IAlphaActionCallback?) =
        respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, _, id ->
            val request = pending ?: return@respond null
            if (request.ticket != id || !request.stillPresent(this) || request !== pending || owner !== filesOwner() ||
                !request.consume(id, owner, filesFrame(), SystemClock.elapsedRealtime())
            ) return@respond null
            retire()
            runFilesAction(request, owner, deadlineMs)
        }

    private fun respond(
        scope: String?,
        epoch: Long,
        deadline: Long,
        ticket: String?,
        reply: IAlphaActionCallback?,
        handle: suspend FilesActivity.(ResidentSession, FilesScreenFrame, String) -> String?,
    ) {
        val activity = host.get() ?: return
        if (reply == null || ticket == null || ticket.length != 36 ||
            !AlphaCameraCaptureHandoff.signedOnlyPackage(activity, Binder.getCallingUid(), AlphaIpcContract.CORE_PACKAGE)
        ) return
        activity.lifecycleScope.launch {
            val initialRemaining = deadline - SystemClock.elapsedRealtime()
            var result: String? = null
            var failure = "NotReady"
            try {
                if (initialRemaining !in 1L..5_000L || !reply.asBinder().isBinderAlive) return@launch
                val owner = resolveFilesActionOwner(activity::filesOwner, activity::awaitFilesOwner, initialRemaining)
                val frame = activity.filesFrame()
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (owner == null || owner.ownerScope != scope || owner.epoch != epoch || frame == null ||
                    remaining !in 1L..5_000L || !reply.asBinder().isBinderAlive
                ) return@launch
                failure = "Broken"
                withTimeoutOrNull(remaining) {
                    result = activity.handle(owner, frame, ticket)
                    if (result == null) failure = "NotReady"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = "Broken"
            } finally {
                runCatching {
                    reply.onResult(ticket, result != null, result?.let(::filesReceipt), if (result == null) failure else null)
                }
            }
        }
    }
}
