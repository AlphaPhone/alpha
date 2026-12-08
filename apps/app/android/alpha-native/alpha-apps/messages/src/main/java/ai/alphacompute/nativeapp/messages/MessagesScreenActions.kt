package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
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

internal val NewChatField.label: String
    get() = when (this) {
        NewChatField.RECIPIENT -> MESSAGES_RECIPIENT_LABEL
        NewChatField.PHONE_NUMBER -> MESSAGES_PHONE_NUMBER_LABEL
        NewChatField.MESSAGE -> MESSAGES_OPTIONAL_MESSAGE_LABEL
    }

internal class MountedMessageControl(val stillDrawn: () -> Boolean)
internal class MountedMessageList(val content: MountedMessageControl, val startChat: MountedMessageControl)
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
    val attachment: MessageAttachmentVisit? = null,
    val list: DrawnMessageList? = null,
    val newChat: DrawnNewChat? = null,
    val search: DrawnSearchPill<MessagesUiState>? = null,
)

internal class MessagesScreenMounts {
    val drawn = MutableStateFlow(MessageScreenAnchors())
    private var presented: MessagesScreenFrame? = null
    val searchPills = SearchPillFrames<MessagesUiState>()

    fun frame(state: MessagesUiState?): MessagesScreenFrame? {
        val search = searchPills.capture(state?.takeIf { it.activeThreadId == null && it.newChatDraft == null })
        val anchors = drawn.value.copy(search = search)
        return state?.let { visible ->
            presented?.takeIf { it.state === visible && it.anchors == anchors } ?: MessagesScreenFrame(visible, anchors)
        }.also { presented = it }
    }

    fun composer(threadId: String, visible: Boolean) {
        drawn.update { it.copy(composer = if (visible) threadId else it.composer.takeUnless { id -> id == threadId }) }
    }

    fun attachment(visit: MessageAttachmentVisit, visible: Boolean) {
        drawn.update { it.copy(attachment = if (visible) visit else it.attachment.takeUnless { previous -> previous === visit }) }
    }

    fun list(list: DrawnMessageList) {
        drawn.update { it.copy(list = list) }
    }

    fun retireList(mount: MountedMessageList) {
        drawn.update { it.copy(list = it.list.takeUnless { previous -> previous?.mount === mount }) }
    }

    fun newChat(chat: DrawnNewChat) {
        drawn.update { it.copy(newChat = chat.visible()) }
    }

    fun retireNewChat(mount: MountedNewChat) {
        drawn.update { it.copy(newChat = it.newChat.takeUnless { previous -> previous?.mount === mount }) }
    }
}

class MessagesScreenFrame internal constructor(internal val state: MessagesUiState, internal val anchors: MessageScreenAnchors)

internal fun MessagesStore.messagesScreenSurface(frame: MessagesScreenFrame, mounts: MessagesScreenMounts): ScreenSurface? {
    val state = frame.state
    val anchors = frame.anchors
    if (anchors.newChat != null && anchors.newChat.mount.visit !== state.newChatDraft?.visit) return null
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
        return ScreenSurface("messages", "messages-thread", buildList {
            add(ScreenControl.Button(MESSAGES_BACK_LABEL) {
                closeThread()
                uiState.value.activeThreadId == null
            })
            add(ScreenControl.Field(thread.transport.composerLabel) { value ->
                updateComposer(value)
                val written = uiState.value
                written.activeThreadId == thread.id && written.composerText == value
            })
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
        add(ScreenControl.Field(MESSAGES_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        })
        if (state.searchQuery.isNotEmpty()) frame.anchors.search?.clearButton(uiState, state.copy(searchQuery = ""))?.let(::add)
        val list = anchors.list
        if (list != null && list.query == state.searchQuery && list.startDrawn && list.mount.startChat.stillDrawn()) {
            add(ScreenControl.Button(MESSAGES_START_CHAT_LABEL) { openDrawnNewChat(state, list, mounts) })
        }
    })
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
