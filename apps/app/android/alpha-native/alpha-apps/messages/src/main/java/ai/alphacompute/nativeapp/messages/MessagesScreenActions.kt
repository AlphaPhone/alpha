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

internal data class MessageScreenAnchors(
    val composer: String? = null,
    val attachment: MessageAttachmentVisit? = null,
    val newChat: NewChatDraft? = null,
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

    fun newChat(draft: NewChatDraft, visible: Boolean) {
        drawn.update { it.copy(newChat = if (visible) draft else it.newChat.takeUnless { previous -> previous?.visit === draft.visit }) }
    }
}

class MessagesScreenFrame internal constructor(internal val state: MessagesUiState, internal val anchors: MessageScreenAnchors)

internal fun MessagesStore.messagesScreenSurface(frame: MessagesScreenFrame, mounts: MessagesScreenMounts): ScreenSurface? {
    val state = frame.state
    val anchors = frame.anchors
    if (anchors.newChat != null && anchors.newChat.visit !== state.newChatDraft?.visit) return null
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
        return ScreenSurface("messages", "messages-new-conversation", buildList {
            add(ScreenControl.Field(MESSAGES_RECIPIENT_LABEL) { value ->
                updateNewChatDraft(NewChatField.RECIPIENT, value)
                uiState.value.newChatDraft?.recipient == value
            })
            add(ScreenControl.Field(MESSAGES_PHONE_NUMBER_LABEL) { value ->
                updateNewChatDraft(NewChatField.PHONE_NUMBER, value)
                uiState.value.newChatDraft?.phoneNumber == value
            })
            if (anchors.newChat == draft) {
                add(ScreenControl.Field(MESSAGES_OPTIONAL_MESSAGE_LABEL, multiline = true) { value ->
                    fillDrawnNewChatMessage(draft, value, mounts)
                })
            }
            add(ScreenControl.Button(MESSAGES_CANCEL_NEW_CHAT_LABEL) {
                setNewChatDialogOpen(false)
                uiState.value.newChatDraft == null
            })
        })
    }
    return ScreenSurface("messages", "messages-list", buildList {
        add(ScreenControl.Field(MESSAGES_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        })
        if (state.searchQuery.isNotEmpty()) frame.anchors.search?.clearButton(uiState, state.copy(searchQuery = ""))?.let(::add)
        add(ScreenControl.Button(MESSAGES_START_CHAT_LABEL) {
            setNewChatDialogOpen(true)
            uiState.value.newChatDraft != null
        })
    })
}

private suspend fun MessagesStore.fillDrawnNewChatMessage(
    before: NewChatDraft,
    value: String,
    mounts: MessagesScreenMounts,
): Boolean? {
    if (mounts.drawn.value.newChat != before || !updateNewChatDraft(NewChatField.MESSAGE, value, before)) return false
    val written = before.copy(message = value)
    return combine(uiState, mounts.drawn) { state, mounted ->
        if (state.activeThreadId != null || state.newChatDraft != written || mounted.newChat?.visit !== before.visit) false
        else if (mounted.newChat == state.newChatDraft) true
        else null
    }.first { it != null }?.takeIf { it }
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
