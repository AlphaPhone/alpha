package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TurnAuthor {
    USER,
    ASSISTANT,
}

data class AssistantTurn(
    val id: String,
    val author: TurnAuthor,
    val text: String,
    val timestampLabel: String,
    val receipts: List<ToolCallReceipt> = emptyList(),
)

data class AssistantThread(
    val id: String,
    val title: String,
    val updatedLabel: String,
    val turns: List<AssistantTurn>,
)

data class AssistantUiState(
    val threads: List<AssistantThread> = defaultAssistantThreads(),
    val activeThreadId: String = "thread-today",
    val composerText: String = "",
    val isSending: Boolean = false,
    val isVoiceSheetOpen: Boolean = false,
    val voiceMode: VoiceCaptureMode = VoiceCaptureMode.IDLE,
    val voiceTranscript: String = "",
    val isRuntimeSheetOpen: Boolean = false,
) {
    val activeThread: AssistantThread
        get() = threads.firstOrNull { it.id == activeThreadId } ?: threads.first()
}

fun defaultAssistantThreads(): List<AssistantThread> = listOf(
    AssistantThread(
        id = "thread-today",
        title = "Design sync & shipment",
        updatedLabel = "2:14 PM",
        turns = listOf(
            AssistantTurn(
                id = "t1",
                author = TurnAuthor.USER,
                text = "Move my 3pm design sync with Maya to 4:30 and text her the update.",
                timestampLabel = "2:12 PM",
            ),
            AssistantTurn(
                id = "t2",
                author = TurnAuthor.ASSISTANT,
                text = "Moved Design Sync to 4:30 PM and sent Maya a message with the new time.",
                timestampLabel = "2:12 PM",
                receipts = listOf(
                    ToolCallReceipt(
                        id = "r-cal-1",
                        category = ToolReceiptCategory.CALENDAR,
                        title = "Calendar · Event updated",
                        summary = "Design Sync · Today, 4:30 - 5:00 PM",
                        executionTier = "AppFunctions",
                        verified = true,
                    ),
                    ToolCallReceipt(
                        id = "r-msg-1",
                        category = ToolReceiptCategory.MESSAGES,
                        title = "Messages · Sent to Maya Lin",
                        summary = "Moved our design sync to 4:30 PM today.",
                        executionTier = "Direct OS",
                        verified = true,
                    ),
                ),
            ),
            AssistantTurn(
                id = "t3",
                author = TurnAuthor.USER,
                text = "Check if my Keychron order shipped yet.",
                timestampLabel = "2:14 PM",
            ),
            AssistantTurn(
                id = "t4",
                author = TurnAuthor.ASSISTANT,
                text = "Order #KC-4821 left the warehouse via UPS Ground and is scheduled to arrive Thursday by 2:00 PM.",
                timestampLabel = "2:14 PM",
                receipts = listOf(
                    ToolCallReceipt(
                        id = "r-pu-1",
                        category = ToolReceiptCategory.PHONE_USE,
                        title = "Phone Use · VirtualDisplay",
                        summary = "Shop #KC-4821 · In transit, ETA Thu 2:00 PM",
                        executionTier = "VirtualDisplay",
                        verified = true,
                    ),
                ),
            ),
        ),
    ),
    AssistantThread(
        id = "thread-morning",
        title = "Voicemail & clinic callback",
        updatedLabel = "10:05 AM",
        turns = listOf(
            AssistantTurn(
                id = "m1",
                author = TurnAuthor.USER,
                text = "Summarize the voicemail from Dr. Priya Nair.",
                timestampLabel = "10:05 AM",
            ),
            AssistantTurn(
                id = "m2",
                author = TurnAuthor.ASSISTANT,
                text = "Your lab results are back. Call the front desk before 5:00 PM today to confirm your preferred pharmacy.",
                timestampLabel = "10:05 AM",
                receipts = listOf(
                    ToolCallReceipt(
                        id = "r-call-1",
                        category = ToolReceiptCategory.CONTACTS,
                        title = "Phone · Voicemail transcript",
                        summary = "Dr. Priya Nair · 0:38 on-device transcription",
                        executionTier = "Direct OS",
                        verified = true,
                    ),
                ),
            ),
        ),
    ),
)

class AssistantStore(
    private val transport: AlphaAgentTransport,
    private val persistence: AssistantPersistence = InMemoryAssistantPersistence(),
    private val voiceBridge: AssistantVoiceBridge = NoOpVoiceBridge(),
    initialThreads: List<AssistantThread> = defaultAssistantThreads(),
) {
    private val _uiState: MutableStateFlow<AssistantUiState>
    val uiState: StateFlow<AssistantUiState>

    private var turnCounter = 100
    private var threadCounter = 10
    private var epochClock = System.currentTimeMillis() / 1_000L

    init {
        val loaded = if (!persistence.isSeeded()) {
            persistence.saveSeedThreads(initialThreads, epochClock)
            persistence.markSeeded()
            persistence.loadThreads()
        } else {
            persistence.loadThreads()
        }.ifEmpty { initialThreads }
        _uiState = MutableStateFlow(
            AssistantUiState(
                threads = loaded,
                activeThreadId = loaded.first().id,
            ),
        )
        uiState = _uiState.asStateFlow()
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun selectThread(threadId: String) {
        if (_uiState.value.threads.any { it.id == threadId }) {
            _uiState.update { it.copy(activeThreadId = threadId) }
        }
    }

    fun startNewThread() {
        epochClock += 1L
        val newId = "thread-${epochClock}-${++threadCounter}"
        val fresh = AssistantThread(
            id = newId,
            title = "New conversation",
            updatedLabel = "Now",
            turns = emptyList(),
        )
        persistence.saveThreadHeader(fresh, epochClock)
        _uiState.update { state ->
            state.copy(
                threads = listOf(fresh) + state.threads,
                activeThreadId = newId,
                composerText = "",
            )
        }
    }

    fun openVoiceSheet(onAutoSubmitFinal: ((String) -> Unit)? = null) {
        val mode = voiceBridge.beginCapture(
            onPartial = { partial ->
                _uiState.update { it.copy(voiceTranscript = partial) }
            },
            onFinal = { finalText ->
                _uiState.update { it.copy(voiceTranscript = finalText, voiceMode = VoiceCaptureMode.IDLE) }
                onAutoSubmitFinal?.invoke(finalText)
            },
            onEnded = {
                _uiState.update { it.copy(voiceMode = VoiceCaptureMode.MANUAL_FALLBACK) }
            },
        )
        _uiState.update {
            it.copy(
                isVoiceSheetOpen = true,
                voiceMode = mode,
                voiceTranscript = "",
            )
        }
    }

    fun closeVoiceSheet() {
        voiceBridge.endCapture()
        _uiState.update {
            it.copy(
                isVoiceSheetOpen = false,
                voiceMode = VoiceCaptureMode.IDLE,
                voiceTranscript = "",
            )
        }
    }

    fun updateVoiceTranscript(transcript: String) {
        _uiState.update { it.copy(voiceTranscript = transcript) }
    }

    fun setRuntimeSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isRuntimeSheetOpen = open) }
    }

    suspend fun submitPrompt(explicitPrompt: String? = null) {
        val prompt = (explicitPrompt ?: _uiState.value.composerText).trim()
        if (prompt.isEmpty() || _uiState.value.isSending) return

        voiceBridge.endCapture()
        val currentThread = _uiState.value.activeThread
        val threadId = currentThread.id
        epochClock += 1L
        val userSeq = currentThread.turns.size
        val userTurn = AssistantTurn(
            id = "u-${epochClock}-${++turnCounter}",
            author = TurnAuthor.USER,
            text = prompt,
            timestampLabel = "Now",
        )
        val updatedTitle = if (currentThread.turns.isEmpty()) prompt.take(32) else currentThread.title
        persistence.saveThreadHeader(
            currentThread.copy(title = updatedTitle, updatedLabel = "Now"),
            epochClock,
        )
        persistence.appendTurn(threadId, userTurn, userSeq)

        _uiState.update { state ->
            val updatedThreads = state.threads.map { thread ->
                if (thread.id == threadId) {
                    thread.copy(
                        title = updatedTitle,
                        updatedLabel = "Now",
                        turns = thread.turns + userTurn,
                    )
                } else {
                    thread
                }
            }
            state.copy(
                threads = updatedThreads,
                composerText = if (explicitPrompt == null) "" else state.composerText,
                isSending = true,
                isVoiceSheetOpen = false,
                voiceMode = VoiceCaptureMode.IDLE,
                voiceTranscript = "",
            )
        }

        val reply = transport.sendAssistantPrompt(prompt = prompt, threadId = threadId)
        epochClock += 1L
        val assistantTurn = AssistantTurn(
            id = "a-${epochClock}-${++turnCounter}",
            author = TurnAuthor.ASSISTANT,
            text = reply.text,
            timestampLabel = "Now",
            receipts = reply.receipts,
        )
        persistence.saveThreadHeader(
            currentThread.copy(title = updatedTitle, updatedLabel = "Now"),
            epochClock,
        )
        persistence.appendTurn(threadId, assistantTurn, userSeq + 1)

        _uiState.update { state ->
            val updatedThreads = state.threads.map { thread ->
                if (thread.id == threadId) {
                    thread.copy(
                        updatedLabel = "Now",
                        turns = thread.turns + assistantTurn,
                    )
                } else {
                    thread
                }
            }
            state.copy(
                threads = updatedThreads,
                isSending = false,
            )
        }
    }

    fun release() {
        voiceBridge.release()
    }

    fun currentModelLabel(): String {
        return transport.connectionState.value.modelLabel.ifBlank { AlphaBinderContract.DEFAULT_LOCAL_MODEL }
    }
}
