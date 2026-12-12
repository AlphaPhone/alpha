package ai.alphacompute.nativeapp.files

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaActionCallback
import ai.alphacompute.ipc.IAlphaFilesActionSource
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import android.os.Binder
import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface FilesRequestedAction {
    data class Open(val path: String) : FilesRequestedAction
    data class Filter(val section: FilesSection, val directory: String?, val kind: FileKind?, val query: String) : FilesRequestedAction {
        fun matches(state: FilesUiState): Boolean = state.section == section && !state.isLoading && !state.isHomeScreen &&
            state.kindFilter == kind && state.searchQuery == query && (directory == null || state.currentDirectoryPath == directory)
    }

    companion object {
        fun parse(request: VerifiedAgentOpen, root: String): FilesRequestedAction? {
            val route = request.parseTarget() ?: return null
            if (route.host != "files" || route.pathSegments.size != 1 || request.claimId.isNullOrBlank()) return null
            val segment = route.firstSegment()
            if (route.payloadString("filesAction") == "open") {
                if (segment != "open" || route.queryParams.keys != setOf("path")) return null
                val path = route.query("path") ?: return null
                return Open(resolveFilesPath(root, path) ?: return null)
            }
            if (route.payloadString("filesAction") != "filter" || route.queryParams.keys.any { it !in setOf("q", "kind", "folder") }) return null
            val section = FilesSection.fromWire(segment) ?: return null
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

internal data class FilesEntryIdentity(
    val device: Long,
    val inode: Long,
    val size: Long,
    val modified: Long,
    val modifiedNs: Long,
    val changed: Long,
    val changedNs: Long,
)

internal class FilesReviewedEntry(val path: String, val entry: FileEntry, private val identity: FilesEntryIdentity) {
    fun matches(other: FilesReviewedEntry?): Boolean = other != null && path == other.path &&
        entry == other.entry && identity == other.identity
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
) {
    private var submitted = false

    suspend fun stillPresent(): Boolean {
        val original = pinned ?: return true
        return original.matches(AndroidFilesRepository.reviewEntry(original.path))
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
        ): FilesActionReview? {
            val state = frame.state
            if (ticket.isBlank() || frame.visible.isEmpty() || !state.hasAllFilesAccess || state.isHomeScreen || state.section == FilesSection.TRASH ||
                state.isLoading || state.hasOwnerDialog || state.isOpenDocumentMode || state.previewState != null ||
                state.selectedInfoEntry != null || state.menu != null || state.statusMessage != null
            ) return null
            if (name == null) {
                val entry = when {
                    shown > 0 && parent == null -> state.visibleEntries.getOrNull(shown - 1)
                    shown == 0 && !parent.isNullOrEmpty() && pinned != null &&
                        resolveFilesPath(state.rootPath, parent) == pinned.path -> pinned.entry
                    else -> null
                } ?: return null
                if (pinned != null && pinned.entry != entry) return null
                return FilesActionReview(ticket, owner, frame, null, entry, now, pinned)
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

internal fun filesReceipt(action: String): String = """{"view":"files","action":"$action"}"""

/** Only Core receives this callback through its signature-protected registration. No activity switch is needed. */
internal class FilesActionSource(activity: FilesActivity) : IAlphaFilesActionSource.Stub() {
    private val host = WeakReference(activity)
    private var pending: FilesActionReview? = null

    fun retire() {
        pending = null
    }

    override fun prepare(
        ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, parent: String?, name: String?, shown: Int,
        reply: IAlphaActionCallback?,
    ) = respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, frame, id ->
        pending = null
        val path = if (name != null) null else when {
            shown > 0 && parent == null -> frame.state.visibleEntries.getOrNull(shown - 1)?.path
            shown == 0 && !parent.isNullOrEmpty() -> resolveFilesPath(frame.state.rootPath, parent) ?: return@respond null
            else -> return@respond null
        }
        val pin = if (path == null) null else AndroidFilesRepository.reviewEntry(path) ?: return@respond null
        if (frame !== filesFrame() || owner !== filesOwner()) return@respond null
        pending = FilesActionReview.prepare(id, owner, frame, parent, name, shown, SystemClock.elapsedRealtime(), pin)
        "ready".takeIf { pending != null }
    }

    override fun verify(ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, reply: IAlphaActionCallback?) =
        respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, _, id ->
            val request = pending ?: return@respond null
            "ready".takeIf {
                request.ticket == id && request.stillPresent() && request === pending && owner === filesOwner() &&
                    request.matches(id, owner, filesFrame(), SystemClock.elapsedRealtime())
            }
        }

    override fun commit(ownerScope: String?, epoch: Long, deadlineMs: Long, ticket: String?, reply: IAlphaActionCallback?) =
        respond(ownerScope, epoch, deadlineMs, ticket, reply) { owner, _, id ->
            val request = pending ?: return@respond null
            if (request.ticket != id || !request.stillPresent() || request !== pending || owner !== filesOwner() ||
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
            val owner = activity.filesOwner()
            val frame = activity.filesFrame()
            val remaining = deadline - SystemClock.elapsedRealtime()
            var result: String? = null
            var failure = "NotReady"
            try {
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
