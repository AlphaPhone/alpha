package ai.alphacompute.os.overlay.model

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
)

/** Immutable state for the pure native Ask Alpha System Bottom Sheet. */
data class AssistSheetState(
    val contexts: List<ActiveAppContext> = emptyList(),
    val activeContextIndex: Int = 0,
    val turns: List<AssistTurn> = emptyList(),
    val composerText: String = "",
    val sharedAttachments: List<String> = emptyList(),
    val isVoiceListening: Boolean = false,
    val isSending: Boolean = false,
    val brokerConnected: Boolean = false,
    val statusMessage: String? = null,
    val nextSnapId: Int = 1,
) {
    val activeContext: ActiveAppContext?
        get() = contexts.getOrNull(activeContextIndex)

    companion object {
        fun defaultState(): AssistSheetState = AssistSheetState()
    }
}

/**
 * Pure reducer for Ask Alpha System Bottom Sheet interactions backed by live `IAlphaAgentBroker`
 * `/api/chat` replies. Never fabricates tool receipts or fake success answers when offline.
 */
object AssistSheetReducer {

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

    fun cycleContext(state: AssistSheetState): AssistSheetState {
        if (state.contexts.size <= 1) return state
        return state.copy(activeContextIndex = (state.activeContextIndex + 1) % state.contexts.size)
    }

    /** Appends a pending user turn and clears composer before invoking `POST /api/chat`. */
    fun beginSubmission(
        state: AssistSheetState,
        rawPrompt: String = state.composerText,
    ): Pair<AssistSheetState, Int>? {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || state.isSending) return null
        val nextId = (state.turns.maxOfOrNull { it.id } ?: 0) + 1
        val pendingTurn = AssistTurn(
            id = nextId,
            userPrompt = prompt,
            receipts = emptyList(),
            answer = "",
            isPending = true,
            isError = false,
        )
        val nextState = state.copy(
            turns = state.turns + pendingTurn,
            composerText = "",
            sharedAttachments = emptyList(),
            isVoiceListening = false,
            isSending = true,
            statusMessage = null,
        )
        return nextState to nextId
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

    /** Settles a pending turn with an honest disconnected or error message (zero fake receipts). */
    fun failSubmission(
        state: AssistSheetState,
        turnId: Int,
        errorMessage: String,
    ): AssistSheetState {
        val message = errorMessage.trim().ifEmpty { "Alpha Core is unavailable." }
        val updatedTurns = state.turns.map { turn ->
            if (turn.id == turnId) {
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
        return state.copy(
            turns = updatedTurns,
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
        val attachments = state.sharedAttachments
        val activeContext = state.activeContext
        val started = beginSubmission(state, rawPrompt) ?: return state
        val (pendingState, turnId) = started
        val prompt = rawPrompt.trim()
        return when (
            val outcome = transport.sendChat(
                prompt = prompt,
                activeContext = activeContext,
                sharedAttachments = attachments,
                nextSnapId = pendingState.nextSnapId,
            )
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
