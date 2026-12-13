package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val MESSAGES_SEARCH_LABEL = "Search messages"
internal const val MESSAGES_START_CHAT_LABEL = "Start chat"
internal const val MESSAGES_RECIPIENT_LABEL = "Recipient"
internal const val MESSAGES_PHONE_NUMBER_LABEL = "Phone number"
internal const val MESSAGES_OPTIONAL_MESSAGE_LABEL = "Message (optional)"
internal const val MESSAGES_CANCEL_NEW_CHAT_LABEL = "Cancel"
internal const val MESSAGES_BACK_LABEL = "Back"
internal const val MESSAGES_ATTACH_LABEL = "Attach"
internal const val MESSAGES_ATTACHMENTS_TITLE = "Attachments"
internal const val MESSAGES_CLOSE_ATTACHMENTS_LABEL = "Close attachments"
private const val MESSAGES_CONTROL_LIMIT = 16

internal val NewChatField.label: String
    get() = when (this) {
        NewChatField.RECIPIENT -> MESSAGES_RECIPIENT_LABEL
        NewChatField.PHONE_NUMBER -> MESSAGES_PHONE_NUMBER_LABEL
        NewChatField.MESSAGE -> MESSAGES_OPTIONAL_MESSAGE_LABEL
    }

internal class MountedMessageControl(val stillDrawn: () -> Boolean)
internal class MountedMessageList(val content: MountedMessageControl, val startChat: MountedMessageControl)
internal class MessagesForegroundVisit
internal enum class EarlierPage(val key: String, val label: String) {
    CONVERSATIONS("earlier-threads", "Load earlier conversations"),
    MESSAGES("earlier-messages", "Load earlier messages"),
}

internal class DrawnMessagePage(
    val pane: EarlierPage,
    val viewport: Any,
    val state: MessagesUiState,
    val stillDrawn: () -> Boolean,
)

internal class MountedEarlier(val page: DrawnMessagePage, val stillDrawn: (Float) -> Boolean)

internal class MountedMessageRow(
    val list: MountedMessageList,
    val thread: MessageThread,
    val position: Int,
    val stillDrawn: (Float) -> Boolean,
)
internal class MountedReadThread(
    val visit: ReadConversationVisit,
    val back: MountedMessageControl,
    val body: MountedMessageControl,
)
internal class MountedMessageReply(
    val threadId: String,
    val transport: MessageTransportKind,
    val readVisit: ReadConversationVisit?,
    val drawnText: () -> String?,
)
internal data class DrawnMessageReply(val mount: MountedMessageReply, val text: String? = mount.drawnText())

internal data class DrawnReadThread(
    val mount: MountedReadThread,
    val backDrawn: Boolean = mount.back.stillDrawn(),
    val bodyDrawn: Boolean = mount.body.stillDrawn(),
) {
    fun stillDrawn() = backDrawn && bodyDrawn && mount.back.stillDrawn() && mount.body.stillDrawn()
}
internal data class DrawnMessageList(
    val mount: MountedMessageList,
    val query: String,
    val contentDrawn: Boolean = mount.content.stillDrawn(),
    val startDrawn: Boolean = mount.startChat.stillDrawn(),
)
internal class MountedNewChat(val visit: NewChatVisit, val title: MountedMessageControl)
internal data class DrawnNewChat(
    val mount: MountedNewChat,
    val draft: NewChatDraft,
    val fields: Map<NewChatField, MountedMessageControl>,
    val cancel: MountedMessageControl?,
    val titleDrawn: Boolean = mount.title.stillDrawn(),
) {
    fun visible() = copy(
        fields = fields.filterValues { it.stillDrawn() },
        cancel = cancel?.takeIf { it.stillDrawn() },
        titleDrawn = mount.title.stillDrawn(),
    )
}

internal data class MessageScreenAnchors(
    val composer: String? = null,
    val reply: DrawnMessageReply? = null,
    val attachment: MessageAttachmentVisit? = null,
    val list: DrawnMessageList? = null,
    val foreground: MessagesForegroundVisit? = null,
    val rows: Map<Int, MountedMessageRow> = emptyMap(),
    val page: DrawnMessagePage? = null,
    val earlier: MountedEarlier? = null,
    val readThread: DrawnReadThread? = null,
    val newChat: DrawnNewChat? = null,
    val search: DrawnSearchPill<MessagesUiState>? = null,
)

internal class MessagesScreenMounts(val rowViewportBottom: () -> Float) {
    val drawn = MutableStateFlow(MessageScreenAnchors())
    private var presented: MessagesScreenFrame? = null
    val searchPills = SearchPillFrames<MessagesUiState> { it.searchQuery }

    fun frame(state: MessagesUiState?): MessagesScreenFrame? {
        val search = searchPills.capture(state?.takeIf { it.activeThreadId == null && it.newChatDraft == null })
        val placement = drawn.value
        val bottom = rowViewportBottom()
        val rows = placement.rows.filterValues { it.list === placement.list?.mount && it.stillDrawn(bottom) }
        val earlier = placement.earlier?.takeIf {
            it.page === placement.page && it.page.state === state && it.page.stillDrawn() && it.stillDrawn(bottom)
        }
        val anchors = placement.copy(search = search, rows = rows, earlier = earlier)
        return state?.let { visible ->
            presented?.takeIf { it.state === visible && it.anchors == anchors } ?: MessagesScreenFrame(visible, anchors)
        }.also { presented = it }
    }

    fun composer(threadId: String, visible: Boolean) {
        drawn.update { it.copy(composer = if (visible) threadId else it.composer.takeUnless { id -> id == threadId }) }
    }

    fun reply(reply: DrawnMessageReply) {
        drawn.update { it.copy(reply = reply) }
    }

    fun retireReply(mount: MountedMessageReply) {
        drawn.update { it.copy(reply = it.reply.takeUnless { previous -> previous?.mount === mount }) }
    }

    fun attachment(visit: MessageAttachmentVisit, visible: Boolean) {
        drawn.update { it.copy(attachment = if (visible) visit else it.attachment.takeUnless { previous -> previous === visit }) }
    }

    fun list(list: DrawnMessageList) {
        drawn.update { it.copy(list = list) }
    }

    fun retireList(mount: MountedMessageList) {
        drawn.update { frame ->
            frame.copy(
                list = frame.list.takeUnless { it?.mount === mount },
                rows = frame.rows.filterValues { it.list !== mount },
            )
        }
    }

    fun releaseProviderRows() {
        presented = null
        drawn.update { it.copy(rows = emptyMap(), readThread = null, reply = null, page = null, earlier = null) }
    }

    fun page(page: DrawnMessagePage, visible: Boolean) {
        drawn.update { anchors ->
            if (visible) anchors.copy(page = page)
            else if (anchors.page === page) anchors.copy(page = null)
            else anchors
        }
    }

    fun earlier(button: MountedEarlier, visible: Boolean) {
        drawn.update { anchors ->
            if (visible) anchors.copy(earlier = button)
            else if (anchors.earlier === button) anchors.copy(earlier = null)
            else anchors
        }
    }

    fun foregroundChanged(visible: Boolean) {
        searchPills.foregroundChanged(visible)
        drawn.update { it.copy(foreground = if (visible) it.foreground ?: MessagesForegroundVisit() else null) }
    }

    fun row(row: MountedMessageRow, visible: Boolean) {
        drawn.update { frame ->
            if (visible) frame.copy(rows = frame.rows + (row.position to row))
            else if (frame.rows[row.position] === row) frame.copy(rows = frame.rows - row.position)
            else frame
        }
    }

    fun readThread(thread: DrawnReadThread) {
        drawn.update { it.copy(readThread = thread) }
    }

    fun retireReadThread(mount: MountedReadThread) {
        drawn.update { it.copy(readThread = it.readThread.takeUnless { thread -> thread?.mount === mount }) }
    }

    fun newChat(chat: DrawnNewChat) {
        drawn.update { it.copy(newChat = chat.visible()) }
    }

    fun retireNewChat(mount: MountedNewChat) {
        drawn.update { it.copy(newChat = it.newChat.takeUnless { previous -> previous?.mount === mount }) }
    }
}

class MessagesScreenFrame internal constructor(internal val state: MessagesUiState, internal val anchors: MessageScreenAnchors)

internal fun MessagesStore.messagesScreenSurface(
    frame: MessagesScreenFrame,
    mounts: MessagesScreenMounts,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    refreshThread: () -> Unit = {},
    current: () -> Boolean = { true },
): ScreenSurface? {
    val state = frame.state
    val anchors = frame.anchors
    fun earlier(pane: EarlierPage): ScreenControl.Button? {
        val button = anchors.earlier ?: return null
        val foreground = anchors.foreground ?: return null
        if (button.page.pane != pane || !current() || !canLoadEarlier(state, pane)) return null
        return ScreenControl.Button(pane.label) {
            fun active() = current() && mounts.drawn.value.foreground === foreground
            val loaded = loadEarlier(state, pane, dispatcher) {
                active() && mounts.frame(uiState.value) === frame
            } ?: return@Button false
            fun receipt(live: MessagesUiState, drawn: MessageScreenAnchors): Boolean? {
                if (live !== loaded || !active() || !confirmsPage(live) ||
                    drawn.newChat != null || drawn.attachment != null) return false
                val page = drawn.page ?: return null
                if (page.viewport !== button.page.viewport || page.pane != pane) return false
                return true.takeIf { page.state === loaded && page.stillDrawn() }
            }
            val result = combine(uiState, mounts.drawn, ::receipt).first { it != null }
            true.takeIf { result == true && receipt(uiState.value, mounts.drawn.value) == true }
        }
    }
    if (anchors.newChat != null && anchors.newChat.mount.visit !== state.newChatDraft?.visit) return null
    if (anchors.readThread != null && anchors.readThread.mount.visit !== state.readConversationVisit) return null
    if (state.activeThreadId != null) {
        val thread = state.activeThread ?: return null
        if (state.newChatDraft != null || MessagesOrganizer.looksLikeSensitiveOtp(thread)) return null
        val visit = state.attachmentVisit
        if (visit != null) {
            if (anchors.attachment !== visit || visit.threadId != thread.id) return null
            return ScreenSurface("messages", "messages-attachments", listOf(
                ScreenControl.Button(MESSAGES_CLOSE_ATTACHMENTS_LABEL) { changeAttachmentView(state, mounts, false) },
            ))
        }
        if (anchors.attachment != null) return null
        val readVisit = state.readConversationVisit
        val readThread = anchors.readThread
        val foreground = anchors.foreground
        if (readVisit != null && (readThread == null || !readThread.stillDrawn() || foreground == null)) return null
        return ScreenSurface("messages", "messages-thread", buildList {
            add(ScreenControl.Button(MESSAGES_BACK_LABEL) {
                if (readThread != null && foreground != null) closeDrawnReadThread(state, readThread, foreground, mounts)
                else {
                    closeThread()
                    uiState.value.activeThreadId == null
                }
            })
            earlier(EarlierPage.MESSAGES)?.let(::add)
            val reply = anchors.reply
            if (reply != null && foreground != null && eligibleReply(reply.mount, state, anchors) && reply.shows(state.composerText)) {
                add(ScreenControl.Field(thread.transport.composerLabel, multiline = true) { value ->
                    fillDrawnMessageReply(state, reply.mount, foreground, value, mounts)
                })
            }
            if (anchors.composer == thread.id) {
                add(ScreenControl.Button(MESSAGES_ATTACH_LABEL) { changeAttachmentView(state, mounts, true) })
            }
        })
    }
    state.newChatDraft?.let { draft ->
        val chat = anchors.newChat?.takeIf { it.draft === draft } ?: return null
        return ScreenSurface("messages", "messages-new-conversation", buildList {
            for ((field, mounted) in chat.fields) {
                if (!mounted.stillDrawn()) continue
                add(ScreenControl.Field(field.label, multiline = field == NewChatField.MESSAGE) { value ->
                    fillDrawnNewChatField(state, chat, field, mounted, value, mounts)
                })
            }
            val list = anchors.list
            val cancel = chat.cancel
            if (list != null && list.query == state.searchQuery && cancel != null && cancel.stillDrawn()) {
                add(ScreenControl.Button(MESSAGES_CANCEL_NEW_CHAT_LABEL) { cancelDrawnNewChat(state, list, chat, cancel, mounts) })
            }
        })
    }
    return ScreenSurface("messages", "messages-list", buildList {
        frame.anchors.search?.let { search ->
            add(search.fillField(MESSAGES_SEARCH_LABEL, uiState, ::replaceSearchOnScreen))
            search.clearButton(uiState, ::replaceSearchOnScreen)?.let(::add)
        }
        val list = anchors.list
        if (list != null && list.query == state.searchQuery && list.startDrawn && list.mount.startChat.stillDrawn()) {
            add(ScreenControl.Button(MESSAGES_START_CHAT_LABEL) { openDrawnNewChat(state, list, mounts) })
        }
        if (list != null && list.query == state.searchQuery) earlier(EarlierPage.CONVERSATIONS)?.let(::add)
        val foreground = anchors.foreground
        if (foreground != null && list != null && list.query == state.searchQuery && anchors.rows.isNotEmpty() && canReadConversationRows(state)) {
            val order = MessagesOrganizer.filterThreads(state.threads, list.query)
            val rows = anchors.rows.values.filter { row ->
                row.position in screenRowPositions && row.thread.canOpenReadConversation() &&
                    order.getOrNull(row.position - 1) == row.thread
            }.sortedBy { it.position }
            for (row in rows.take(MESSAGES_CONTROL_LIMIT - size)) {
                add(ScreenControl.Button("Open conversation in position ${row.position}") {
                    openDrawnReadThread(state, row, foreground, mounts).also { if (it == true && current()) refreshThread() }
                })
            }
        }
    })
}

private fun MessagesStore.eligibleReply(field: MountedMessageReply, state: MessagesUiState, anchors: MessageScreenAnchors): Boolean {
    val thread = state.activeThread ?: return false
    val readVisit = field.readVisit
    if (readVisit != null && (!canReadConversationRows(state) || !readVisit.accepts(thread))) return false
    return thread.id == field.threadId && thread.transport == field.transport && state.readConversationVisit === readVisit &&
        state.newChatDraft == null && state.attachmentVisit == null && anchors.newChat == null &&
        anchors.attachment == null && !MessagesOrganizer.looksLikeSensitiveOtp(thread) &&
        (readVisit == null || anchors.readThread?.let { it.mount.visit === readVisit && it.stillDrawn() } == true)
}

private fun DrawnMessageReply.shows(expected: String): Boolean =
    text == expected && mount.drawnText() == expected

private suspend fun MessagesStore.fillDrawnMessageReply(
    before: MessagesUiState,
    field: MountedMessageReply,
    foreground: MessagesForegroundVisit,
    value: String,
    mounts: MessagesScreenMounts,
): Boolean? {
    fun reply(state: MessagesUiState, anchors: MessageScreenAnchors): DrawnMessageReply? =
        anchors.reply?.takeIf { it.mount === field && anchors.foreground === foreground && eligibleReply(field, state, anchors) }

    val written = replaceComposer(value, before) {
        reply(before, mounts.drawn.value)?.shows(before.composerText) == true
    } ?: return false
    fun receipt(state: MessagesUiState, anchors: MessageScreenAnchors): Boolean? {
        if (state !== written) return false
        val drawn = reply(state, anchors) ?: return false
        return true.takeIf { drawn.shows(value) }
    }
    val settled = combine(uiState, mounts.drawn, ::receipt).first { it != null }
    return true.takeIf { settled == true && receipt(uiState.value, mounts.drawn.value) == true }
}

private suspend fun MessagesStore.openDrawnReadThread(
    before: MessagesUiState,
    row: MountedMessageRow,
    foreground: MessagesForegroundVisit,
    mounts: MessagesScreenMounts,
): Boolean? {
    val visit = openReadConversation(before, row.thread, row.position) {
        val drawn = mounts.drawn.value
        val list = drawn.list
        drawn.foreground === foreground && list != null && list.mount === row.list && list.query == before.searchQuery
            && drawn.rows[row.position] === row && row.stillDrawn(mounts.rowViewportBottom()) && drawn.newChat == null && drawn.readThread == null
    } ?: return false
    fun receipt(state: MessagesUiState, anchors: MessageScreenAnchors): Boolean? {
        if (state.readConversationVisit !== visit || state.activeThread !== visit.thread || state.searchQuery != visit.query
            || state.newChatDraft != null || state.attachmentVisit != null || !canReadConversationRows(state)
            || anchors.foreground !== foreground) return false
        val drawn = anchors.readThread ?: return null
        if (drawn.mount.visit !== visit) return false
        return true.takeIf { anchors.list == null && drawn.stillDrawn() }
    }
    val settled = combine(uiState, mounts.drawn, ::receipt).first { it != null }
    return true.takeIf { settled == true && receipt(uiState.value, mounts.drawn.value) == true }
}

private suspend fun MessagesStore.closeDrawnReadThread(
    before: MessagesUiState,
    thread: DrawnReadThread,
    foreground: MessagesForegroundVisit,
    mounts: MessagesScreenMounts,
): Boolean? {
    val visit = thread.mount.visit
    val closed = closeReadConversation(before, visit) {
        val drawn = mounts.drawn.value
        drawn.foreground === foreground && drawn.readThread?.mount === thread.mount
            && thread.stillDrawn() && drawn.attachment == null && drawn.newChat == null
    } ?: return false
    fun receipt(state: MessagesUiState, anchors: MessageScreenAnchors): Boolean? {
        if (state !== closed || anchors.foreground !== foreground || anchors.newChat != null || anchors.attachment != null) return false
        if (anchors.readThread != null) return if (anchors.readThread.mount === thread.mount) null else false
        val list = anchors.list ?: return null
        if (list.query != visit.query) return false
        return true.takeIf { list.contentDrawn && list.mount.content.stillDrawn() }
    }
    val settled = combine(uiState, mounts.drawn, ::receipt).first { it != null }
    return true.takeIf { settled == true && receipt(uiState.value, mounts.drawn.value) == true }
}

private suspend fun MessagesStore.openDrawnNewChat(
    before: MessagesUiState,
    list: DrawnMessageList,
    mounts: MessagesScreenMounts,
): Boolean? {
    val opened = changeNewChatDialog(true) { state ->
        state === before && state.activeThreadId == null && state.newChatDraft == null
            && mounts.drawn.value.list == list && mounts.drawn.value.newChat == null && list.mount.startChat.stillDrawn()
    }?.newChatDraft ?: return false
    return awaitDrawnNewChat(opened, mounts) { state, anchors, chat ->
        if (state.searchQuery != before.searchQuery || anchors.list?.mount !== list.mount) false
        else chat.titleDrawn.takeIf { it && chat.mount.title.stillDrawn() }
    }
}

private suspend fun MessagesStore.fillDrawnNewChatField(
    before: MessagesUiState,
    source: DrawnNewChat,
    field: NewChatField,
    control: MountedMessageControl,
    value: String,
    mounts: MessagesScreenMounts,
): Boolean? {
    val written = editNewChatDraft(field, value) { state ->
        val chat = mounts.drawn.value.newChat
        state === before && state.activeThreadId == null && state.newChatDraft === source.draft
            && chat != null && chat.mount === source.mount && chat.draft === source.draft
            && chat.fields[field] === control && control.stillDrawn()
    } ?: return false
    return awaitDrawnNewChat(written, mounts) { _, _, chat ->
        val fieldDrawn = chat.fields[field]
        if (chat.mount !== source.mount || (fieldDrawn != null && fieldDrawn !== control)) false
        else control.stillDrawn().takeIf { it && fieldDrawn === control }
    }
}

private suspend fun MessagesStore.awaitDrawnNewChat(
    expected: NewChatDraft,
    mounts: MessagesScreenMounts,
    confirms: (MessagesUiState, MessageScreenAnchors, DrawnNewChat) -> Boolean?,
): Boolean? {
    fun receipt(state: MessagesUiState, anchors: MessageScreenAnchors): Boolean? =
        if (state.activeThreadId != null || state.newChatDraft !== expected) false
        else anchors.newChat?.takeIf { it.draft === expected }?.let { confirms(state, anchors, it) }

    val settled = combine(uiState, mounts.drawn, ::receipt).first { it != null }
    return true.takeIf { settled == true && receipt(uiState.value, mounts.drawn.value) == true }
}

private suspend fun MessagesStore.cancelDrawnNewChat(
    before: MessagesUiState,
    list: DrawnMessageList,
    source: DrawnNewChat,
    control: MountedMessageControl,
    mounts: MessagesScreenMounts,
): Boolean? {
    changeNewChatDialog(false) { state ->
        val anchors = mounts.drawn.value
        val chat = anchors.newChat
        state === before && state.activeThreadId == null && state.newChatDraft === source.draft
            && chat != null && chat.mount === source.mount && chat.draft === source.draft
            && chat.cancel === control && control.stillDrawn() && anchors.list == list
    } ?: return false
    fun receipt(state: MessagesUiState, anchors: MessageScreenAnchors): Boolean? {
        val mountedList = anchors.list ?: return false
        if (state.activeThreadId != null || state.newChatDraft != null || state.searchQuery != list.query
            || mountedList.mount !== list.mount || mountedList.query != list.query) return false
        if (anchors.newChat != null) return if (anchors.newChat.mount === source.mount) null else false
        return mountedList.contentDrawn.takeIf { it && mountedList.mount.content.stillDrawn() }
    }
    val settled = combine(uiState, mounts.drawn, ::receipt).first { it != null }
    return true.takeIf { settled == true && receipt(uiState.value, mounts.drawn.value) == true }
}

private suspend fun MessagesStore.changeAttachmentView(
    before: MessagesUiState,
    mounts: MessagesScreenMounts,
    opening: Boolean,
): Boolean? {
    if (uiState.value !== before) return false
    val thread = before.activeThread ?: return false
    val drawn = mounts.drawn.value
    if (opening && (drawn.composer != thread.id || before.attachmentVisit != null)) return false
    if (!opening && (before.attachmentVisit == null || drawn.attachment !== before.attachmentVisit)) return false
    setAttachSheetOpen(opening)
    val requested = uiState.value.attachmentVisit
    if (opening != (requested != null)) return false
    return combine(uiState, mounts.drawn) { state, mounted ->
        val current = state.activeThread
        if (current == null || current.id != thread.id || current.transport != thread.transport ||
            state.composerText != before.composerText || state.attachmentVisit !== requested ||
            state.newChatDraft != null || MessagesOrganizer.looksLikeSensitiveOtp(current)
        ) false
        else if (mounted.attachment === requested && (opening || mounted.composer == thread.id)) true
        else null
    }.first { it != null }?.takeIf { it }
}
