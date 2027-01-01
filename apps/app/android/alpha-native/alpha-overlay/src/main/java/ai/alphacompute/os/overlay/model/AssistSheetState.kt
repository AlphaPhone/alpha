package ai.alphacompute.os.overlay.model

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport

/** Subtle foreground context surfaced in the top pill of the Ask Alpha bottom sheet. */
data class ActiveAppContext(
    val appName: String,
    val packageName: String,
    val pillLabel: String,
    val availableAppFunctions: Int,
    val usesAppFunctions: Boolean,
    val webUri: String? = null,
    val isSensitive: Boolean = false,
)

/** Clean structured tool execution receipt rendered inside an Ask Alpha turn. */
data class AssistToolReceipt(
    val id: String,
    val tier: ControlLadderTier,
    val toolLabel: String,
    val detail: String,
    val readbackSnapId: Int,
    val verified: Boolean = false,
)

/** One user-and-Alpha exchange with structured receipts and honest error/pending status. */
data class AssistTurn(
    val id: Int,
    val userPrompt: String,
    val receipts: List<AssistToolReceipt>,
    val answer: String,
    val isPending: Boolean = false,
    val isError: Boolean = false,
    val attachments: List<ScreenshotAttachment> = emptyList(),
    val isLocal: Boolean = false,
    val quotedText: String? = null,
    val errorAction: AlphaOverlayBrokerProtocol.ChatFailureAction = AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
    val showErrorRecovery: Boolean = false,
    val canRetry: Boolean = false,
    val pendingEmail: Boolean = false,
    val calendar: CalendarTurn? = null,
) {
    internal fun withoutCalendar(): AssistTurn = if (calendar == null) this else copy(calendar = null)
}

/** Alpha dock presentation mode for the overlay bar and expanded sheet. */
enum class OverlayDockMode {
    EXPANDED_SHEET,
    IDLE_BAR,
    COMPACT_PILL,
    CAMERA_BUBBLE,
    ACTING_STRIP,
}

/** Alpha voice pipeline phase matching VoiceWaveform.tsx and tokens.json. */
enum class OverlayVoiceUiPhase {
    IDLE,
    LISTENING,
    PAUSED,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
}

/** Inline owner approval card rendered inside the Ask Alpha expanded sheet. */
data class InlineApprovalRequest(
    val id: String,
    val title: String,
    val detail: String,
    val approveLabel: String = "Approve",
    val declineLabel: String = "Decline",
)

/** Immutable state for the pure native Ask Alpha System Bottom Sheet and dock. */
data class AssistSheetState(
    val contexts: List<ActiveAppContext> = emptyList(),
    val activeContextIndex: Int = 0,
    val turns: List<AssistTurn> = emptyList(),
    val composerText: String = "",
    val sharedAttachments: List<String> = emptyList(),
    val attachedScreenshots: List<ScreenshotAttachment> = emptyList(),
    val isVoiceListening: Boolean = false,
    val isSending: Boolean = false,
    val brokerConnected: Boolean = false,
    val statusMessage: String? = null,
    val nextSnapId: Int = 1,
    val dockMode: OverlayDockMode = OverlayDockMode.EXPANDED_SHEET,
    val voicePhase: OverlayVoiceUiPhase = OverlayVoiceUiPhase.IDLE,
    val voiceLevel: Float = 0f,
    val voicePartialTranscript: String = "",
    val isSpeakerMuted: Boolean = false,
    val pendingApproval: InlineApprovalRequest? = null,
    val seeScreenEnabled: Boolean = true,
    val attachSheetOpen: Boolean = false,
    val replyQuoteText: String? = null,
    val editingTurnId: Int? = null,
    val readingAloudTurnId: Int? = null,
    val selectedActionMessageKey: String? = null,
    val hasOriginal: Boolean = false,
    internal val conversationVisit: Long = 0L,
    internal val screenshotRead: AlphaIntentUriGrants.SavedScreenshots? = null,
) {
    internal val composerNotice: String?
        get() = statusMessage?.takeUnless { notice -> turns.lastOrNull()?.let { it.isError && it.answer == notice } == true }

    private val textOnly: Boolean
        get() = screenshotRead == null && !isSending && pendingApproval == null && attachedScreenshots.isEmpty() &&
            sharedAttachments.isEmpty() && editingTurnId == null && replyQuoteText == null

    private val composerFree: Boolean get() = textOnly && composerText.isEmpty()

    internal val plainDraft: Boolean
        get() = textOnly && !isVoiceSessionActive && voicePartialTranscript.isEmpty() && !attachSheetOpen

    val canSwitchChat: Boolean get() = composerFree && !isVoiceSessionActive

    internal val canAddSavedScreenshot: Boolean
        get() = copy(screenshotRead = null, attachedScreenshots = emptyList(), attachSheetOpen = false).plainDraft

    internal val waitingForScreenshotOwner: Boolean get() = screenshotRead != null && !brokerConnected

    val canSendDictation: Boolean get() = composerFree && !attachSheetOpen

    val canReadAloud: Boolean
        get() = !isSending && !isSpeakerMuted && !isVoiceListening &&
            (voicePhase == OverlayVoiceUiPhase.IDLE || voicePhase == OverlayVoiceUiPhase.SPEAKING)

    val activeContext: ActiveAppContext?
        get() = contexts.getOrNull(activeContextIndex)

    val effectiveActiveContext: ActiveAppContext?
        get() = activeContext?.takeIf { seeScreenEnabled && !it.isSensitive }

    val canSendPrompt: Boolean
        get() = screenshotRead == null && !isSending && (composerText.isNotBlank() || attachedScreenshots.isNotEmpty())

    val canAttachMore: Boolean
        get() = screenshotRead == null && attachedScreenshots.size < ScreenshotAttachmentCodec.MAX_ATTACHMENTS

    val isVoiceSessionActive: Boolean
        get() = isVoiceListening || voicePhase != OverlayVoiceUiPhase.IDLE

    companion object {
        fun defaultState(): AssistSheetState = AssistSheetState()
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
internal class OwnerComposerVisit {
    sealed interface Submission {
        data object Send : Submission
        data class KeepDraft(val state: AssistSheetState) : Submission
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    private class Draft(val scope: String, val visit: String, val conversation: String, val text: String) {
        fun matches(session: ResidentSession, id: String?) =
            scope == session.ownerScope && visit == session.assistantDraftVisit && conversation == id
    }

    private var draft: Draft? = null
    private var unverifiedEdit = false
    private var editedText: String? = null
    private var startedHere = false

    fun ownsPlainInput(state: AssistSheetState): Boolean =
        startedHere && state.plainDraft && state.composerText.isNotBlank() && editedText == state.composerText

    fun edit(
        state: AssistSheetState,
        text: String,
        session: ResidentSession? = null,
        conversation: String? = null,
    ): AssistSheetState {
        if (state.waitingForScreenshotOwner || text == state.composerText) return state
        startedHere = session != null && state.plainDraft && (state.composerText.isEmpty() || startedHere && editedText == state.composerText)
        editedText = text
        unverifiedEdit = session == null && text.isNotEmpty()
        if (session == null) {
            draft = null
        } else {
            val previous = draft
            val visit = session.assistantDraftVisit
            val typed = state.composerText.isEmpty() ||
                (previous != null && previous.text == state.composerText && previous.matches(session, conversation))
            draft = if (typed && state.plainDraft && text.isNotEmpty() && visit != null && !conversation.isNullOrBlank()) {
                Draft(session.ownerScope, visit, conversation, text)
            } else null
        }
        return AssistSheetReducer.updateComposer(state, text)
    }

    fun retire() {
        startedHere = false
        editedText = null
    }

    fun leaveForeground(connected: Boolean) {
        retire()
        if (!connected) draft = null
    }

    // spec/app/assistant/composer.md, "Text another area hands to Ask Alpha goes only into an empty composer, as a draft the owner sends"
    fun beginShare(share: ScreenshotIntentPayload?, hasStreams: Boolean): Boolean {
        if (draft != null || unverifiedEdit || share == null || share.blockedSelfCapture ||
            (hasStreams && share.imageUris.isEmpty() && share.nonImageUris.isEmpty())
        ) return false
        retire()
        return true
    }

    fun discardDraft() {
        retire()
        draft = null
        unverifiedEdit = false
    }

    fun disconnect(state: AssistSheetState, idle: Boolean) {
        retire()
        draft = draft?.takeIf {
            idle && state.plainDraft && it.text == state.composerText &&
                state.turns.none { turn -> turn.isPending || turn.pendingEmail }
        }
    }

    fun reconnect(state: AssistSheetState, session: ResidentSession, conversation: String?): AssistSheetState {
        retire()
        val next = if (unverifiedEdit) state.copy(composerText = "") else state
        unverifiedEdit = false
        val saved = draft?.takeIf {
            next.plainDraft && next.composerText.isEmpty() && it.matches(session, conversation) &&
                next.turns.none { turn -> turn.isPending || turn.pendingEmail }
        }
        draft = saved
        return if (saved == null) next else next.copy(composerText = saved.text)
    }

    fun submitVoice(state: AssistSheetState, words: String, foreground: () -> Boolean): Submission {
        retire()
        if (words.isBlank()) return Submission.KeepDraft(state)
        if (state.canSendDictation && !state.isVoiceSessionActive && foreground()) return Submission.Send
        val draft = state.composerText
        val separator = if (draft.isEmpty() || draft.last().isWhitespace()) "" else " "
        return Submission.KeepDraft(state.copy(composerText = draft + separator + words))
    }

    fun submit(state: AssistSheetState, foreground: () -> Boolean): Submission {
        val request = state.composerText
        val editedHere = editedText == request
        retire()
        val literal = AlphaIpcContract.localComposerDraft(request) ?: return Submission.Send
        if (!editedHere || literal.isBlank() || literal.length > MAX_DRAFT_LENGTH ||
            literal.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } ||
            !state.seeScreenEnabled || state.isSending || state.isVoiceSessionActive ||
            state.pendingApproval != null || state.attachSheetOpen || !foreground()
        ) return Submission.KeepDraft(state)

        return Submission.KeepDraft(AssistSheetReducer.updateComposer(state, literal))
    }

    private companion object {
        const val MAX_DRAFT_LENGTH = 4_000
    }
}

/**
 * Pure reducer for Ask Alpha System Bottom Sheet interactions backed by live `IAlphaAgentBroker`
 * `/api/chat` replies. Never fabricates tool receipts or fake success answers when offline.
 */
object AssistSheetReducer {
    internal enum class SubmissionOrigin { Owner, Launch, Choice, ReviewedEmail }

    internal sealed interface Submission {
        data class Local(val state: AssistSheetState) : Submission
        data class Broker(val state: AssistSheetState, val turnId: Int, val origin: SubmissionOrigin) : Submission
    }

    fun updateComposer(state: AssistSheetState, text: String): AssistSheetState =
        state.copy(composerText = text)

    fun toggleVoiceListening(state: AssistSheetState): AssistSheetState {
        val nextListening = !state.isVoiceListening
        return state.copy(
            isVoiceListening = nextListening,
            voicePhase = if (nextListening) OverlayVoiceUiPhase.LISTENING else OverlayVoiceUiPhase.IDLE,
            voiceLevel = if (nextListening) state.voiceLevel else 0f,
            voicePartialTranscript = if (nextListening) state.voicePartialTranscript else "",
        )
    }

    fun setVoiceListening(state: AssistSheetState, listening: Boolean): AssistSheetState =
        state.copy(
            isVoiceListening = listening,
            voicePhase = when {
                listening -> OverlayVoiceUiPhase.LISTENING
                state.voicePhase == OverlayVoiceUiPhase.PAUSED -> OverlayVoiceUiPhase.PAUSED
                state.voicePhase == OverlayVoiceUiPhase.SPEAKING -> OverlayVoiceUiPhase.SPEAKING
                state.voicePhase == OverlayVoiceUiPhase.TRANSCRIBING -> OverlayVoiceUiPhase.TRANSCRIBING
                state.voicePhase == OverlayVoiceUiPhase.THINKING -> OverlayVoiceUiPhase.THINKING
                else -> OverlayVoiceUiPhase.IDLE
            },
            voiceLevel = if (listening) state.voiceLevel else 0f,
        )

    fun setVoicePhase(
        state: AssistSheetState,
        phase: OverlayVoiceUiPhase,
        partialTranscript: String = state.voicePartialTranscript,
    ): AssistSheetState = state.copy(
        isVoiceListening = phase == OverlayVoiceUiPhase.LISTENING,
        voicePhase = phase,
        voicePartialTranscript = if (phase == OverlayVoiceUiPhase.IDLE) "" else partialTranscript,
        voiceLevel = if (phase == OverlayVoiceUiPhase.LISTENING) state.voiceLevel else 0f,
    )

    fun setVoiceLevel(state: AssistSheetState, level: Float): AssistSheetState {
        val clamped = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
        return state.copy(voiceLevel = clamped)
    }

    fun pauseVoice(state: AssistSheetState): AssistSheetState {
        if (!state.isVoiceListening && state.voicePhase != OverlayVoiceUiPhase.LISTENING) return state
        return state.copy(
            isVoiceListening = false,
            voicePhase = OverlayVoiceUiPhase.PAUSED,
            voicePartialTranscript = "",
            voiceLevel = 0f,
        )
    }

    fun resumeVoice(state: AssistSheetState): AssistSheetState {
        if (state.voicePhase != OverlayVoiceUiPhase.PAUSED) return state
        return state.copy(
            isVoiceListening = true,
            voicePhase = OverlayVoiceUiPhase.LISTENING,
        )
    }

    fun stopVoice(state: AssistSheetState): AssistSheetState = state.copy(
        readingAloudTurnId = null,
        isVoiceListening = false,
        voicePhase = OverlayVoiceUiPhase.IDLE,
        voiceLevel = 0f,
        voicePartialTranscript = "",
    )

    fun interruptSpeakingAndListen(state: AssistSheetState): AssistSheetState = state.copy(
        readingAloudTurnId = null,
        isVoiceListening = true,
        voicePhase = OverlayVoiceUiPhase.LISTENING,
        voicePartialTranscript = "",
    )

    fun toggleSpeakerMuted(state: AssistSheetState): AssistSheetState {
        val nextMuted = !state.isSpeakerMuted
        return state.copy(
            isSpeakerMuted = nextMuted,
            readingAloudTurnId = if (nextMuted) null else state.readingAloudTurnId,
            voicePhase = if (nextMuted && state.voicePhase == OverlayVoiceUiPhase.SPEAKING) {
                OverlayVoiceUiPhase.IDLE
            } else {
                state.voicePhase
            },
        )
    }

    fun setDockMode(state: AssistSheetState, dockMode: OverlayDockMode): AssistSheetState =
        state.copy(dockMode = dockMode)

    fun setPendingApproval(
        state: AssistSheetState,
        approval: InlineApprovalRequest?,
    ): AssistSheetState = state.copy(pendingApproval = approval)

    fun resolvePendingApproval(state: AssistSheetState): AssistSheetState =
        state.copy(pendingApproval = null)

    fun setSeeScreenEnabled(state: AssistSheetState, enabled: Boolean): AssistSheetState =
        if (enabled) state.copy(seeScreenEnabled = true)
        else state.copy(seeScreenEnabled = false, contexts = emptyList(), activeContextIndex = 0)

    fun setAttachSheetOpen(state: AssistSheetState, open: Boolean): AssistSheetState =
        state.copy(
            attachSheetOpen = open && state.canAttachMore,
            selectedActionMessageKey = if (open) null else state.selectedActionMessageKey,
        )

    fun toggleMessageActions(state: AssistSheetState, messageKey: String): AssistSheetState =
        state.copy(
            selectedActionMessageKey = if (state.selectedActionMessageKey == messageKey) null else messageKey,
            attachSheetOpen = false,
        )

    fun dismissMessageActions(state: AssistSheetState): AssistSheetState =
        if (state.selectedActionMessageKey == null) state else state.copy(selectedActionMessageKey = null)

    fun quoteMessage(state: AssistSheetState, text: String): AssistSheetState {
        if (state.screenshotRead != null) return dismissMessageActions(state)
        val clean = text.trim()
        if (clean.isEmpty()) return dismissMessageActions(state)
        return state.copy(
            replyQuoteText = clean,
            editingTurnId = null,
            selectedActionMessageKey = null,
        )
    }

    fun clearReplyQuote(state: AssistSheetState): AssistSheetState =
        if (state.replyQuoteText == null) state else state.copy(replyQuoteText = null)

    fun startEditingTurn(state: AssistSheetState, turnId: Int): AssistSheetState {
        if (state.screenshotRead != null) return dismissMessageActions(state)
        val turn = state.turns.firstOrNull { it.id == turnId } ?: return dismissMessageActions(state)
        return state.copy(
            composerText = turn.userPrompt,
            editingTurnId = turnId,
            replyQuoteText = null,
            selectedActionMessageKey = null,
        )
    }

    fun cancelEditing(state: AssistSheetState): AssistSheetState =
        if (state.editingTurnId == null) {
            state
        } else {
            state.copy(
                editingTurnId = null,
                composerText = "",
            )
        }

    fun setReadingAloudTurn(state: AssistSheetState, turnId: Int?): AssistSheetState {
        if (turnId == null) return if (state.readingAloudTurnId == null) state else stopVoice(state)
        if (!state.canReadAloud) return state
        return state.copy(
            readingAloudTurnId = turnId,
            voicePhase = OverlayVoiceUiPhase.SPEAKING,
        )
    }

    fun forkConversationFromTurn(
        state: AssistSheetState,
        turnId: Int,
        includeAssistantReply: Boolean,
    ): AssistSheetState {
        val targetIndex = state.turns.indexOfFirst { it.id == turnId }
        if (targetIndex < 0) return dismissMessageActions(state)
        val forkedTurns = if (includeAssistantReply) {
            state.turns.subList(0, targetIndex + 1).toList()
        } else {
            val prefix = state.turns.subList(0, targetIndex).toList()
            val target = state.turns[targetIndex]
            prefix + target.copy(receipts = emptyList(), answer = "", isPending = false, isError = false)
        }
        return state.copy(
            turns = forkedTurns.map(AssistTurn::withoutCalendar),
            conversationVisit = state.conversationVisit + 1,
            composerText = "",
            replyQuoteText = null,
            editingTurnId = null,
            readingAloudTurnId = null,
            selectedActionMessageKey = null,
            attachSheetOpen = false,
            pendingApproval = null,
            statusMessage = null,
        )
    }

    /** Prefixes the first turn of a fresh conversation with the turns still shown above it. */
    fun formatPromptWithHistory(history: List<AssistTurn>, prompt: String): String {
        val lines = history
            .filter { !it.isPending && !it.isError && !it.isLocal }
            .flatMap { turn ->
                listOfNotNull(
                    turn.userPrompt.trim().takeIf { it.isNotEmpty() }?.let { "User: ${it.take(HISTORY_TURN_CHARS)}" },
                    turn.answer.trim().takeIf { it.isNotEmpty() }?.let { "Alpha: ${it.take(HISTORY_TURN_CHARS)}" },
                )
            }
        val kept = ArrayDeque<String>()
        var size = 0
        for (line in lines.asReversed()) {
            if (size + line.length > HISTORY_TOTAL_CHARS) break
            kept.addFirst(line)
            size += line.length + 1
        }
        if (kept.isEmpty()) return prompt
        return "Earlier in this chat:\n${kept.joinToString("\n")}\n\n$prompt"
    }

    private const val HISTORY_TURN_CHARS = 2_000
    private const val HISTORY_TOTAL_CHARS = 16_000

    fun formatPromptWithQuote(prompt: String, quotedText: String?): String {
        val cleanPrompt = prompt.trim()
        val cleanQuote = quotedText?.trim().orEmpty()
        if (cleanQuote.isEmpty()) return cleanPrompt
        val singleLineQuote = cleanQuote.replace(Regex("\\s+"), " ").take(280)
        return "> $singleLineQuote\n\n$cleanPrompt"
    }

    fun setBrokerConnected(state: AssistSheetState, connected: Boolean): AssistSheetState =
        state.copy(
            brokerConnected = connected,
            statusMessage = if (connected) null else state.statusMessage,
        )

    fun withLoadedTurns(state: AssistSheetState, persistedTurns: List<AssistTurn>): AssistSheetState {
        if (persistedTurns.isEmpty()) return state
        val maxReceiptSnap = persistedTurns
            .flatMap { it.receipts }
            .maxOfOrNull { it.readbackSnapId } ?: 0
        return state.copy(
            turns = persistedTurns,
            conversationVisit = state.conversationVisit + 1,
            nextSnapId = maxOf(state.nextSnapId, maxReceiptSnap + 1),
        )
    }

    fun withForegroundContext(state: AssistSheetState, context: ActiveAppContext): AssistSheetState {
        if (!state.seeScreenEnabled) return state
        return state.copy(
            contexts = listOf(context) + state.contexts.filterNot { it.pillLabel == context.pillLabel }.take(7),
            activeContextIndex = 0,
        )
    }

    internal fun incomingContext(state: AssistSheetState, context: ActiveAppContext?, newLaunch: Boolean): AssistSheetState {
        val base = if (newLaunch && state.contexts.isNotEmpty()) state.copy(contexts = emptyList(), activeContextIndex = 0) else state
        return if (context == null) base else withForegroundContext(base, context)
    }

    internal fun leaveForeground(state: AssistSheetState): AssistSheetState =
        if (state.contexts.any { it.packageName.isNotBlank() || it.webUri != null }) {
            state.copy(contexts = emptyList(), activeContextIndex = 0)
        } else state

    fun clearActiveWebContext(state: AssistSheetState): AssistSheetState {
        val current = state.activeContext ?: return state
        if (current.webUri.isNullOrBlank()) return state
        val remaining = state.contexts.filterIndexed { index, _ -> index != state.activeContextIndex }
        return state.copy(
            contexts = remaining,
            activeContextIndex = 0,
        )
    }

    fun applySharedPayload(
        state: AssistSheetState,
        payload: AlphaOverlayBrokerProtocol.SharedPromptPayload,
    ): AssistSheetState {
        if (!state.canSwitchChat) return state
        val withContext = withForegroundContext(incomingContext(state, null, true), payload.context)
        return withContext.copy(
            composerText = payload.draftPrompt,
            sharedAttachments = payload.attachments,
        )
    }

    fun attachScreenshots(
        state: AssistSheetState,
        incoming: List<ScreenshotAttachment>,
        draftText: String? = null,
    ): AssistSheetState {
        if (incoming.isEmpty() && draftText.isNullOrBlank()) return state
        val existingBySource = state.attachedScreenshots.mapNotNull { it.sourceUri }.toMutableSet()
        val combined = state.attachedScreenshots.toMutableList()
        for (shot in incoming) {
            if (shot.sourceUri != null && shot.sourceUri in existingBySource) continue
            if (!ScreenshotAttachmentCodec.batchFits(combined, shot)) continue
            combined += shot
            if (shot.sourceUri != null) existingBySource += shot.sourceUri
        }
        val nextText = if (!draftText.isNullOrBlank()) draftText.trim() else state.composerText
        return state.copy(
            attachedScreenshots = combined,
            composerText = nextText,
        )
    }

    fun removeScreenshot(state: AssistSheetState, attachmentId: String): AssistSheetState {
        val filtered = state.attachedScreenshots.filterNot { it.id == attachmentId }
        if (filtered.size == state.attachedScreenshots.size) return state
        return state.copy(attachedScreenshots = filtered)
    }

    fun clearScreenshots(state: AssistSheetState): AssistSheetState =
        if (state.attachedScreenshots.isEmpty()) state else state.copy(attachedScreenshots = emptyList())

    fun cycleContext(state: AssistSheetState): AssistSheetState {
        if (state.contexts.size <= 1) return state
        return state.copy(activeContextIndex = (state.activeContextIndex + 1) % state.contexts.size)
    }

    internal fun answersScreenReadLocally(state: AssistSheetState, prompt: String, origin: SubmissionOrigin): Boolean =
        when (origin) {
            SubmissionOrigin.Choice, SubmissionOrigin.ReviewedEmail -> false
            SubmissionOrigin.Launch -> AlphaIpcContract.isExplicitScreenRead(prompt)
            SubmissionOrigin.Owner -> state.attachedScreenshots.isEmpty() && state.sharedAttachments.none { it.isNotBlank() } &&
                AlphaIpcContract.isExplicitScreenRead(prompt)
        }

    /** Appends a pending user turn (or rewinds/replaces when editing) before invoking `POST /api/chat`. */
    internal fun beginSubmission(
        state: AssistSheetState,
        rawPrompt: String = state.composerText,
        origin: SubmissionOrigin = SubmissionOrigin.Owner,
    ): Submission? {
        if (state.screenshotRead != null || state.isSending ||
            (origin == SubmissionOrigin.ReviewedEmail || origin == SubmissionOrigin.Choice) &&
                (!state.canSwitchChat || state.attachSheetOpen)
        ) return null
        if ((origin == SubmissionOrigin.Owner || origin == SubmissionOrigin.Launch) &&
            AlphaIpcContract.localComposerDraft(rawPrompt) != null
        ) return Submission.Local(if (state.composerText.isEmpty()) updateComposer(state, rawPrompt) else state)
        val trimmed = rawPrompt.trim()
        val screenshots = state.attachedScreenshots
        if (trimmed.isEmpty() && screenshots.isEmpty()) return null
        val localNextId = (state.turns.maxOfOrNull { it.id } ?: 0) + 1
        if (answersScreenReadLocally(state, rawPrompt, origin)) {
            val local = AssistTurn(
                id = localNextId,
                userPrompt = trimmed,
                receipts = emptyList(),
                answer = AlphaIpcContract.screenRead(rawPrompt).reply("I couldn’t see the active app screen from this Ask Alpha sheet."),
                isLocal = true,
            )
            val fromOwner = origin == SubmissionOrigin.Owner
            return Submission.Local(state.copy(
                turns = state.turns + local,
                composerText = if (fromOwner) "" else state.composerText,
                isVoiceListening = state.isVoiceListening && !fromOwner,
                statusMessage = null,
            ))
        }
        val effectivePrompt = trimmed.ifEmpty {
            ScreenshotAttachmentCodec.defaultPromptForAttachments(screenshots)
        }
        val activeQuote = state.replyQuoteText?.trim()?.takeIf { it.isNotEmpty() }
        val editIndex = state.editingTurnId?.let { targetId ->
            state.turns.indexOfFirst { it.id == targetId }
        } ?: -1
        val baseTurns = (if (editIndex >= 0) {
            state.turns.subList(0, editIndex).map(AssistTurn::withoutCalendar)
        } else {
            state.turns
        }).map { turn ->
            if (turn.showErrorRecovery) turn.copy(showErrorRecovery = false) else turn
        }
        val nextId = if (editIndex >= 0) {
            state.turns[editIndex].id
        } else {
            localNextId
        }
        val resolvedQuote = activeQuote ?: if (editIndex >= 0) state.turns[editIndex].quotedText else null
        val pendingTurn = AssistTurn(
            id = nextId,
            userPrompt = effectivePrompt,
            receipts = emptyList(),
            answer = "",
            isPending = true,
            isError = false,
            attachments = screenshots,
            quotedText = resolvedQuote,
            pendingEmail = origin == SubmissionOrigin.ReviewedEmail,
        )
        val nextState = state.copy(
            turns = baseTurns + pendingTurn,
            conversationVisit = if (editIndex >= 0) state.conversationVisit + 1 else state.conversationVisit,
            composerText = "",
            sharedAttachments = emptyList(),
            attachedScreenshots = emptyList(),
            replyQuoteText = null,
            editingTurnId = null,
            readingAloudTurnId = null,
            selectedActionMessageKey = null,
            attachSheetOpen = false,
            isVoiceListening = false,
            voicePhase = OverlayVoiceUiPhase.THINKING,
            voiceLevel = 0f,
            voicePartialTranscript = "",
            isSending = true,
            statusMessage = null,
        )
        return Submission.Broker(nextState, nextId, origin)
    }

    /** Settles a pending turn with a live `/api/chat` response from Alpha Core. */
    fun completeSubmission(
        state: AssistSheetState,
        turnId: Int,
        reply: AlphaOverlayBrokerProtocol.BrokerChatReply,
    ): AssistSheetState {
        if (state.turns.none { it.id == turnId && it.isPending }) return state
        val cleanAnswer = AntiSlopPolicy.stripCannedAckPrefix(reply.text)
        val maxSnap = reply.receipts.maxOfOrNull { it.readbackSnapId } ?: 0
        val updatedTurns = state.turns.map { turn ->
            if (turn.id == turnId) {
                turn.copy(
                    receipts = reply.receipts,
                    answer = cleanAnswer,
                    calendar = reply.calendar,
                    isPending = false,
                    isError = false,
                    pendingEmail = false,
                )
            } else {
                turn
            }
        }
        return state.copy(
            turns = updatedTurns,
            isSending = false,
            voicePhase = if (state.voicePhase == OverlayVoiceUiPhase.THINKING) {
                OverlayVoiceUiPhase.IDLE
            } else {
                state.voicePhase
            },
            statusMessage = null,
            nextSnapId = maxOf(state.nextSnapId, maxSnap + 1),
        )
    }

    // spec/app/assistant/index.md, "A stopped message that may have arrived is always checked, or the owner is told to look later"
    internal fun stopSubmission(state: AssistSheetState, shown: AssistTurn?): AssistSheetState {
        if (!state.isSending || shown?.isPending != true || state.turns.lastOrNull() !== shown) return state
        if (shown.pendingEmail) return unconfirmedEmail(state, shown.id)
        return state.copy(
            turns = state.turns.dropLast(1) + shown.copy(isPending = false, isError = true),
            isSending = false,
            voicePhase = OverlayVoiceUiPhase.IDLE,
            statusMessage = "Couldn’t confirm the reply stopped. Check this chat later.",
        )
    }

    private fun unconfirmedEmail(state: AssistSheetState, turnId: Int) = state.copy(
        turns = state.turns.filterNot { it.id == turnId },
        isSending = false,
        voicePhase = OverlayVoiceUiPhase.IDLE,
        statusMessage = "Email delivery unconfirmed. Check this chat before trying again from Inbox.",
    )

    fun failSubmission(
        state: AssistSheetState,
        turnId: Int,
        errorMessage: String,
        errorAction: AlphaOverlayBrokerProtocol.ChatFailureAction = AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
        canRetry: Boolean = true,
        receipts: List<AssistToolReceipt> = emptyList(),
    ): AssistSheetState {
        val pending = state.turns.firstOrNull { it.id == turnId && it.isPending } ?: return state
        if (pending.pendingEmail) return unconfirmedEmail(state, turnId)
        val message = errorMessage.trim().ifEmpty { "Alpha Core is unavailable." }
        val resolvedAction = if (errorAction != AlphaOverlayBrokerProtocol.ChatFailureAction.NONE) {
            errorAction
        } else {
            AlphaOverlayBrokerProtocol.classifyChatFailureAction(0, "", message)
        }
        val updatedTurns = state.turns.map { turn ->
            if (turn.id == turnId) {
                turn.copy(
                    receipts = receipts,
                    answer = message,
                    isPending = false,
                    isError = true,
                    errorAction = resolvedAction,
                    showErrorRecovery = canRetry || resolvedAction != AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
                    canRetry = canRetry,
                )
            } else {
                if (turn.showErrorRecovery) turn.copy(showErrorRecovery = false) else turn
            }
        }
        return state.copy(
            turns = updatedTurns,
            isSending = false,
            voicePhase = if (state.voicePhase == OverlayVoiceUiPhase.THINKING) {
                OverlayVoiceUiPhase.IDLE
            } else {
                state.voicePhase
            },
            nextSnapId = maxOf(state.nextSnapId, (receipts.maxOfOrNull { it.readbackSnapId } ?: 0) + 1),
            statusMessage = message,
        )
    }

    // spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again"
    fun prepareRetryTurn(state: AssistSheetState, turnId: Int): AssistSheetState? {
        if (!state.canSwitchChat || state.attachSheetOpen || state.voicePartialTranscript.isNotEmpty()) return null
        val target = state.turns.lastOrNull()?.takeIf { it.id == turnId && it.isError && it.showErrorRecovery && it.canRetry } ?: return null
        return state.copy(
            turns = state.turns.dropLast(1),
            composerText = target.userPrompt,
            attachedScreenshots = target.attachments,
            replyQuoteText = target.quotedText,
            selectedActionMessageKey = null,
            statusMessage = null,
        )
    }

    /** Runs a full Ask Alpha chat turn over [transport], returning the settled state. */
    suspend fun executeChatTurn(
        state: AssistSheetState,
        transport: OverlayChatTransport,
        rawPrompt: String = state.composerText,
    ): AssistSheetState {
        val started = when (val submission = beginSubmission(state, rawPrompt)) {
            null -> return state
            is Submission.Local -> return submission.state
            is Submission.Broker -> submission
        }
        val images = state.attachedScreenshots.map { it.toWireImage() }
        val attachments = state.sharedAttachments.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val activeContext = state.effectiveActiveContext
        val pendingQuote = state.replyQuoteText
        val (pendingState, turnId) = started
        val pendingTurn = pendingState.turns.lastOrNull { it.id == turnId }
        val basePrompt = pendingTurn?.userPrompt ?: rawPrompt.trim()
        val prompt = formatPromptWithQuote(basePrompt, pendingTurn?.quotedText ?: pendingQuote)
        return when (
            val outcome = if (images.isNotEmpty()) {
                transport.sendChat(
                    prompt = prompt,
                    activeContext = activeContext,
                    sharedAttachments = attachments,
                    images = images,
                    nextSnapId = pendingState.nextSnapId,
                )
            } else {
                transport.sendChat(
                    prompt = prompt,
                    activeContext = activeContext,
                    sharedAttachments = attachments,
                    nextSnapId = pendingState.nextSnapId,
                )
            }
        ) {
            is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success ->
                completeSubmission(pendingState, turnId, outcome.reply)
            is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable ->
                failSubmission(pendingState, turnId, outcome.reason)
            is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed ->
                failSubmission(pendingState, turnId, outcome.message, outcome.action, outcome.canRetry, outcome.receipts)
        }
    }
}
