package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val INBOX_SEARCH_LABEL = "Search mail"

class InboxScreenFrame internal constructor(
    internal val state: InboxUiState,
)

internal class InboxScreenFrames {
    private var current: InboxScreenFrame? = null

    fun capture(state: InboxUiState?): InboxScreenFrame? {
        if (state == null) {
            current = null
        } else if (current?.state !== state) {
            current = InboxScreenFrame(state)
        }
        return current
    }
}

internal fun InboxStore.inboxScreenSurface(frame: InboxScreenFrame): ScreenSurface {
    val state = frame.state
    val compose = state.composeDraft
    if (compose != null) {
        val controls = listOf(
            ScreenControl.Button("Close compose") {
                closeCompose()
                uiState.value.composeDraft == null
            },
            ScreenControl.Field("To") { value ->
                updateComposeDraft { it.copy(toText = value) }
                uiState.value.composeDraft?.toText == value
            },
            ScreenControl.Field("Subject") { value ->
                updateComposeDraft { it.copy(subject = value) }
                uiState.value.composeDraft?.subject == value
            },
            ScreenControl.Field("Message body", multiline = true) { value ->
                updateComposeDraft { it.copy(bodyText = value) }
                uiState.value.composeDraft?.bodyText == value
            },
            ScreenControl.Button("Send email") {
                sendCurrentDraft()
            },
        )
        return ScreenSurface("inbox", "inbox-compose", controls)
    }

    val selectedId = state.selectedMessageId
    if (selectedId != null) {
        val activeSummary = state.threadMessages.lastOrNull()?.summary
            ?: state.messages.firstOrNull { it.id == selectedId }
        val controls = buildList {
            add(
                ScreenControl.Button("Back to list") {
                    closeMessage()
                    uiState.value.selectedMessageId == null
                },
            )
            if (activeSummary != null) {
                add(
                    ScreenControl.Button("Reply") {
                        openReply(activeSummary, replyAll = false)
                        uiState.value.composeDraft != null
                    },
                )
                add(
                    ScreenControl.Button("Forward") {
                        openForward(activeSummary)
                        uiState.value.composeDraft != null
                    },
                )
                if (state.folder == MailFolder.TRASH || state.folder == MailFolder.ARCHIVE || activeSummary.labels.contains("TRASH")) {
                    add(
                        ScreenControl.Button("Restore to Inbox") {
                            restoreMessage(activeSummary.id)
                        },
                    )
                } else {
                    add(
                        ScreenControl.Button("Archive") {
                            archiveMessage(activeSummary.id)
                        },
                    )
                }
                add(
                    ScreenControl.Button(if (activeSummary.isStarred) "Unstar" else "Star") {
                        toggleStar(activeSummary.id)
                    },
                )
                add(
                    ScreenControl.Button("Mark unread") {
                        markReadState(activeSummary.id, unread = true)
                    },
                )
            }
        }
        return ScreenSurface("inbox", "inbox-message", controls)
    }

    val controls = buildList {
        add(
            ScreenControl.Field(INBOX_SEARCH_LABEL) { value ->
                updateSearchQuery(value)
                uiState.value.searchQuery == value
            },
        )
        add(
            ScreenControl.Button("Compose") {
                openCompose()
                uiState.value.composeDraft != null
            },
        )
        add(
            ScreenControl.Button("Unread filter") {
                toggleUnreadOnly()
                true
            },
        )
        add(
            ScreenControl.Button("Refresh mail") {
                refreshAll()
                true
            },
        )
        if (state.pendingUndo != null) {
            add(
                ScreenControl.Button("Undo") {
                    undoLastAction()
                },
            )
        }
        for (folder in MailFolder.entries) {
            add(
                ScreenControl.Button("Folder ${folder.label}") {
                    selectFolder(folder)
                    uiState.value.folder == folder
                },
            )
        }
    }
    return ScreenSurface("inbox", "inbox-list", controls)
}
