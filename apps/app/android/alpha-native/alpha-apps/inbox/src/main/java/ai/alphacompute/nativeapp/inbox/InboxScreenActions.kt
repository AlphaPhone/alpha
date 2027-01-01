package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async

internal const val INBOX_SIGNED_OUT_TITLE = "Sign in to Alpha"
internal const val INBOX_SEARCH_LABEL = "Search mail"
internal const val INBOX_CLOSE_SEARCH = "Close search"
internal const val INBOX_OPTIONS = "More mail options"
internal const val INBOX_NEW = "New email"
internal const val INBOX_CLEAR_UNREAD = "Clear unread filter"
internal const val INBOX_LOAD_MORE = "Load older messages"
internal const val INBOX_CLOSE_COMPOSE = "Close compose"
internal const val INBOX_BODY = "Message"

internal enum class InboxGroup { MAIN, MENU, REVIEW }

internal class InboxVisit {
    var active = true
}

internal class MountedInboxRow(val position: Int, val message: MailSummary)

class InboxScreenFrame internal constructor(
    internal val state: InboxUiState,
    internal val visible: Set<String>,
    internal val search: DrawnSearchPill<InboxUiState>? = null,
    internal val visit: InboxVisit = InboxVisit(),
    internal val rows: List<MountedInboxRow> = emptyList(),
    internal val body: MailFullMessage? = null,
)

internal val InboxUiState.unreadAction get() = if (unreadOnly) "Show all mail" else "Unread only"

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
internal fun InboxStore.inboxScreenSurface(
    frame: InboxScreenFrame,
    scope: CoroutineScope,
    refreshPhotos: () -> Unit = {},
    currentVisit: () -> Boolean = { frame.visit.active },
    confirm: suspend (InboxUiState, (InboxScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (state !== uiState.value || !frame.visit.active) return null
    if (state.hasPrivatePrompt || state.isSending || state.isOperating || frame.visible.isEmpty()) return null
    val controls = mutableListOf<ScreenControl>()
    fun button(label: String, action: suspend () -> Boolean?) {
        if (label in frame.visible) controls.add(ScreenControl.Button(label, action))
    }
    suspend fun drawn(matches: (InboxUiState) -> Boolean): Boolean? =
        confirm(uiState.value) { it.visible.isNotEmpty() && matches(it.state) }

    suspend fun load(
        folder: MailFolder = state.folder,
        unreadOnly: Boolean = state.unreadOnly,
        operation: suspend () -> Boolean,
    ): Boolean? {
        val expected = scope.async(start = CoroutineStart.UNDISPATCHED) {
            if (operation()) uiState.value else null
        }.await() ?: return null
        if (expected.activeAccountId != state.activeAccountId || expected.folder != folder ||
            expected.searchQuery != state.searchQuery || expected.showsSearch != state.showsSearch ||
            expected.unreadOnly != unreadOnly || expected.isLoadingList || expected.disconnected ||
            expected.menuOpen || expected.composeDraft != null || expected.selectedMessageId != null
        ) return null
        return confirm(expected) {
            INBOX_OPTIONS in it.visible && (!expected.showsSearch || INBOX_SEARCH_LABEL in it.visible)
        }
    }

    val draft = state.composeDraft
    val layer = when {
        draft != null -> {
            if (draft == ComposeDraft()) {
                button(INBOX_CLOSE_COMPOSE) {
                    if (uiState.value !== state) return@button false
                    closeCompose()
                    drawn { it.composeDraft == null && it.selectedMessageId == state.selectedMessageId }
                }
            }
            fun field(label: String, replace: (String) -> ComposeDraft) {
                if (label !in frame.visible) return
                controls.add(ScreenControl.Field(label, multiline = label == INBOX_BODY) { value ->
                    if (uiState.value !== state || !frame.visit.active) return@Field false
                    val next = replace(value)
                    updateComposeDraft { next }
                    confirm(uiState.value) { label in it.visible && it.state.composeDraft == next }
                })
            }
            field("To") { draft.copy(toText = it) }
            field("Cc") { draft.copy(ccText = it) }
            field("Subject") { draft.copy(subject = it) }
            field(INBOX_BODY) { draft.copy(bodyText = it) }
            "inbox-compose"
        }
        state.selectedMessageId != null -> {
            button("Back") {
                closeMessage()
                drawn { it.selectedMessageId == null && it.composeDraft == null }
            }
            val message = state.activeSummary
            if (message != null && !state.isLoadingThread) {
                if (state.selectedMessageId == message.id && !message.historyId.isNullOrBlank() &&
                    (state.folder == MailFolder.TRASH || state.folder == MailFolder.ARCHIVE || "TRASH" in message.labels)
                ) {
                    button("Restore to Inbox") {
                        if (uiState.value !== state || !frame.visit.active) return@button false
                        if (!restoreMessage(message.id) { frame.visit.active }) return@button null
                        confirm(uiState.value) {
                            INBOX_OPTIONS in it.visible && it.state.selectedMessageId == null &&
                                it.state.activeAccountId == state.activeAccountId && it.state.folder == state.folder
                        }
                    }
                }
                button("Forward") {
                    openForward(message)
                    confirm(uiState.value) {
                        INBOX_CLOSE_COMPOSE in it.visible && it.state.composeDraft?.mode == ComposeMode.FORWARD &&
                            it.state.selectedMessageId == state.selectedMessageId
                    }
                }
                for (all in listOf(false, true)) {
                    button(if (all) "Reply all" else "Reply") {
                        openReply(message, replyAll = all)
                        drawn { it.composeDraft?.replyMessageId == message.id }
                    }
                }
            }
            "inbox-message"
        }
        state.disconnected -> {
            if (state.connectionStatus != InboxConnectionStatus.UNLINKED || state.showsSearch || state.menuOpen ||
                state.isLoadingList || state.isLoadingThread ||
                !frame.visit.active || INBOX_SIGNED_OUT_TITLE !in frame.visible
            ) return null
            return ScreenSurface("inbox", "inbox-signed-out", listOf(ScreenControl.Heading(INBOX_SIGNED_OUT_TITLE)))
        }
        state.menuOpen -> {
            if (!state.isLoadingList) {
                button("Refresh mail") {
                    setMenuOpen(false)
                    load {
                        refreshPhotos()
                        refreshAll()
                    }
                }
                button(state.unreadAction) {
                    setMenuOpen(false)
                    toggleUnreadOnly()
                    load(unreadOnly = !state.unreadOnly) { refreshFolderList() }
                }
            }
            "inbox-menu"
        }
        else -> {
            if (state.showsSearch) {
                suspend fun replace(value: String): Boolean? {
                    updateSearchQuery(value)
                    return confirm(uiState.value) { INBOX_SEARCH_LABEL in it.visible && it.state.searchQuery == value }
                }
                if (INBOX_SEARCH_LABEL in frame.visible) {
                    controls.add(ScreenControl.Field(INBOX_SEARCH_LABEL) { value -> replace(value) })
                }
                if (state.searchQuery.isNotEmpty()) button(CLEAR_SEARCH_LABEL) { replace("") }
                button(INBOX_CLOSE_SEARCH) {
                    setSearchOpen(false)
                    drawn { !it.showsSearch && it.searchQuery.isEmpty() }
                }
                if (state.searchQuery.isNotBlank() && !state.isLoadingList) {
                    button("Search") {
                        load { refreshFolderList() }
                    }
                }
            } else {
                button(INBOX_SEARCH_LABEL) {
                    setSearchOpen(true)
                    confirm(uiState.value) { it.state.showsSearch && INBOX_SEARCH_LABEL in it.visible }
                }
            }
            button(INBOX_NEW) {
                openCompose()
                drawn { it.composeDraft == ComposeDraft() }
            }
            button(INBOX_OPTIONS) {
                setMenuOpen(true)
                drawn { it.menuOpen }
            }
            if (!state.isLoadingList) {
                val pending = state.pendingUndo
                if (pending != null && pending.accountId == state.activeAccountId && pending.notice == state.statusNotice &&
                    pending.sourceFolder == state.folder && pending.undoKind in setOf("unarchive", "untrash")
                ) {
                    button("Undo") {
                        if (uiState.value !== state || !frame.visit.active) return@button false
                        if (!undoLastAction { frame.visit.active }) return@button null
                        confirm(uiState.value) {
                            INBOX_OPTIONS in it.visible && it.state.pendingUndo == null &&
                                it.state.activeAccountId == pending.accountId && it.state.folder == pending.sourceFolder &&
                                it.state.messages.any { item -> item.id == pending.message.id }
                        }
                    }
                }
                if (state.unreadOnly) {
                    button(INBOX_CLEAR_UNREAD) {
                        toggleUnreadOnly()
                        load(unreadOnly = false) { refreshFolderList() }
                    }
                }
                if (!state.nextPageToken.isNullOrBlank()) {
                    button(INBOX_LOAD_MORE) {
                        load { refreshFolderList(loadMore = true) }
                    }
                }
                for (folder in MailFolder.entries) {
                    button(folder.label) {
                        load(folder, folder == MailFolder.INBOX && state.unreadOnly) { selectFolder(folder) }
                    }
                }
                for (row in frame.rows) {
                    if (controls.size >= SCREEN_CONTROL_LIMIT) break
                    val position = row.position
                    if (position !in screenRowPositions || reviewableRow(state, position) != row.message) continue
                    controls.add(ScreenControl.ReviewedRow("Open email in position $position") {
                        val result = openReviewedRow(state, position, currentVisit)
                        if (result != true) return@ReviewedRow result
                        val reader = uiState.value
                        val message = reader.threadMessages.singleOrNull { it.summary.id == row.message.id }
                            ?: return@ReviewedRow null
                        if (message.previewOnly || reader.selectedMessageId != row.message.id ||
                            reader.activeAccount != state.activeAccount || reader.folder != state.folder ||
                            reader.composeDraft != null || reader.isLoadingThread || !currentVisit()
                        ) return@ReviewedRow null
                        confirm(reader) { currentVisit() && it.body === message && "Back" in it.visible }
                    })
                }
            }
            if (state.showsSearch) "inbox-search" else "inbox-list"
        }
    }
    return if (controls.isEmpty()) null else ScreenSurface("inbox", layer, controls)
}
