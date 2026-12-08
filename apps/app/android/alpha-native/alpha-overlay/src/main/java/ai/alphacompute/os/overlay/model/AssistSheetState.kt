package ai.alphacompute.os.overlay.model

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport

/** Subtle foreground context surfaced in the top pill of the Ask Alpha bottom sheet. */
data class ActiveAppContext(
    val appName: String,
    val packageName: String,
    val pillLabel: String,
    val availableAppFunctions: Int,
    val usesAppFunctions: Boolean,
)

/** Clean structured tool execution receipt rendered inside an Ask Alpha turn. */
data class AssistToolReceipt(
    val id: String,
    val tier: ControlLadderTier,
    val toolLabel: String,
    val detail: String,
    val readbackSnapId: Int,
    val verified: Boolean = true,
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
)

/** Immutable state for the pure native Ask Alpha System Bottom Sheet. */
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
) {
    val activeContext: ActiveAppContext?
        get() = contexts.getOrNull(activeContextIndex)

    val canSendPrompt: Boolean
        get() = !isSending && (composerText.isNotBlank() || attachedScreenshots.isNotEmpty())

    companion object {
        fun defaultState(): AssistSheetState = AssistSheetState()
    }
}

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
internal class OwnerComposerVisit {
    sealed interface Submission {
        data object Send : Submission
        data class KeepDraft(val state: AssistSheetState) : Submission
    }

    private var editedText: String? = null

    fun edit(state: AssistSheetState, text: String): AssistSheetState {
        if (text != state.composerText) editedText = text
        return AssistSheetReducer.updateComposer(state, text)
    }

    fun retire() {
        editedText = null
    }

    fun submit(state: AssistSheetState, foreground: () -> Boolean): Submission {
        val request = state.composerText
        val editedHere = editedText == request
        retire()
        if (!request.startsWith(FILL_PREFIX, ignoreCase = true)) return Submission.Send

        val suffix = request.substring(FILL_PREFIX.length)
        if (suffix.isNotEmpty() && !suffix.first().isWhitespace()) return Submission.Send
        val literal = suffix.drop(1)
        if (!editedHere || !suffix.startsWith(' ') || literal.isBlank() || literal.length > MAX_DRAFT_LENGTH ||
            literal.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } ||
            state.isSending || state.isVoiceListening || !foreground()
        ) return Submission.KeepDraft(state)

        return Submission.KeepDraft(AssistSheetReducer.updateComposer(state, literal))
    }

    private companion object {
        const val FILL_PREFIX = "Fill Message Alpha with"
        const val MAX_DRAFT_LENGTH = 4_000
    }
}

/**
 * Pure reducer for Ask Alpha System Bottom Sheet interactions backed by live `IAlphaAgentBroker`
 * `/api/chat` replies. Never fabricates tool receipts or fake success answers when offline.
 */
object AssistSheetReducer {
    internal enum class SubmissionOrigin { Owner, Launch }

    internal sealed interface Submission {
        data class Local(val state: AssistSheetState) : Submission
        data class Broker(val state: AssistSheetState, val turnId: Int) : Submission
    }

    fun updateComposer(state: AssistSheetState, text: String): AssistSheetState =
        state.copy(composerText = text)

    fun toggleVoiceListening(state: AssistSheetState): AssistSheetState =
        state.copy(isVoiceListening = !state.isVoiceListening)

    fun setVoiceListening(state: AssistSheetState, listening: Boolean): AssistSheetState =
        state.copy(isVoiceListening = listening)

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
            nextSnapId = maxOf(state.nextSnapId, maxReceiptSnap + 1),
        )
    }

    fun withForegroundContext(state: AssistSheetState, context: ActiveAppContext): AssistSheetState {
        val existingIndex = state.contexts.indexOfFirst { it.pillLabel == context.pillLabel }
        if (existingIndex >= 0) {
            return state.copy(activeContextIndex = existingIndex)
        }
        return state.copy(
            contexts = listOf(context) + state.contexts,
            activeContextIndex = 0,
        )
    }

    internal fun incomingContext(state: AssistSheetState, context: ActiveAppContext?, newLaunch: Boolean): AssistSheetState =
        if (context != null) withForegroundContext(state, context)
        else if (newLaunch && state.contexts.isNotEmpty()) state.copy(contexts = emptyList(), activeContextIndex = 0)
        else state

    fun applySharedPayload(
        state: AssistSheetState,
        payload: AlphaOverlayBrokerProtocol.SharedPromptPayload,
    ): AssistSheetState {
        val withContext = withForegroundContext(state, payload.context)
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
        AlphaIpcContract.isExplicitScreenRead(prompt) && (origin == SubmissionOrigin.Launch ||
            state.attachedScreenshots.isEmpty() && state.sharedAttachments.none { it.isNotBlank() })

    internal fun beginSubmission(
        state: AssistSheetState,
        rawPrompt: String = state.composerText,
        origin: SubmissionOrigin = SubmissionOrigin.Owner,
    ): Submission? {
        if (state.isSending) return null
        val trimmed = rawPrompt.trim()
        val screenshots = state.attachedScreenshots
        if (trimmed.isEmpty() && screenshots.isEmpty()) return null
        val nextId = (state.turns.maxOfOrNull { it.id } ?: 0) + 1
        if (answersScreenReadLocally(state, rawPrompt, origin)) {
            val local = AssistTurn(
                id = nextId,
                userPrompt = trimmed,
                receipts = emptyList(),
                answer = "I couldn’t see the active app screen from this Ask Alpha sheet.",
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
            ScreenshotAttachmentCodec.defaultPromptForAttachments(screenshots.size)
        }
        val pendingTurn = AssistTurn(
            id = nextId,
            userPrompt = effectivePrompt,
            receipts = emptyList(),
            answer = "",
            isPending = true,
            isError = false,
            attachments = screenshots,
        )
        val nextState = state.copy(
            turns = state.turns + pendingTurn,
            composerText = "",
            sharedAttachments = emptyList(),
            attachedScreenshots = emptyList(),
            isVoiceListening = false,
            isSending = true,
            statusMessage = null,
        )
        return Submission.Broker(nextState, nextId)
    }

    /** Settles a pending turn with a live `/api/chat` response from Alpha Core. */
    fun completeSubmission(
        state: AssistSheetState,
        turnId: Int,
        reply: AlphaOverlayBrokerProtocol.BrokerChatReply,
    ): AssistSheetState {
        val cleanAnswer = AntiSlopPolicy.stripCannedAckPrefix(reply.text)
        val maxSnap = reply.receipts.maxOfOrNull { it.readbackSnapId } ?: 0
        val updatedTurns = state.turns.map { turn ->
            if (turn.id == turnId) {
                turn.copy(
                    receipts = reply.receipts,
                    answer = cleanAnswer,
                    isPending = false,
                    isError = false,
                )
            } else {
                turn
            }
        }
        return state.copy(
            turns = updatedTurns,
            isSending = false,
            statusMessage = null,
            nextSnapId = maxOf(state.nextSnapId, maxSnap + 1),
        )
    }

    /** Settles a pending turn with an honest disconnected or error message, restoring screenshots for retry. */
    fun failSubmission(
        state: AssistSheetState,
        turnId: Int,
        errorMessage: String,
    ): AssistSheetState {
        val message = errorMessage.trim().ifEmpty { "Alpha Core is unavailable." }
        var failedAttachments: List<ScreenshotAttachment> = emptyList()
        val updatedTurns = state.turns.map { turn ->
            if (turn.id == turnId) {
                failedAttachments = turn.attachments
                turn.copy(
                    receipts = emptyList(),
                    answer = message,
                    isPending = false,
                    isError = true,
                )
            } else {
                turn
            }
        }
        val restoredScreenshots = if (state.attachedScreenshots.isEmpty() && failedAttachments.isNotEmpty()) {
            failedAttachments
        } else {
            state.attachedScreenshots
        }
        return state.copy(
            turns = updatedTurns,
            attachedScreenshots = restoredScreenshots,
            isSending = false,
            statusMessage = message,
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
        val activeContext = state.activeContext
        val (pendingState, turnId) = started
        val prompt = pendingState.turns.lastOrNull { it.id == turnId }?.userPrompt ?: rawPrompt.trim()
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
                failSubmission(pendingState, turnId, outcome.message)
        }
    }
}
