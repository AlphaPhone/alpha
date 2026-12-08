package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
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
    val attachments: List<AssistantScreenshotAttachment> = emptyList(),
)

data class AssistantThread(
    val id: String,
    val title: String,
    val updatedLabel: String,
    val turns: List<AssistantTurn>,
)

data class AssistantVoiceInput(val mode: VoiceCaptureMode, val transcript: String = "")

data class AssistantUiState(
    val threads: List<AssistantThread> = emptyList(),
    val activeThreadId: String = "",
    val composerText: String = "",
    val attachedScreenshots: List<AssistantScreenshotAttachment> = emptyList(),
    val isSending: Boolean = false,
    val voiceVisit: Long = 0L,
    val voiceInput: AssistantVoiceInput? = null,
    val isRuntimeSheetOpen: Boolean = false,
    val lastError: String? = null,
    val retryablePrompt: String? = null,
    val retryableAttachments: List<AssistantScreenshotAttachment> = emptyList(),
) {
    val isVoiceSheetOpen: Boolean
        get() = voiceInput != null

    internal val canFillVoicePrompt: Boolean
        get() = !isSending && voiceInput?.mode == VoiceCaptureMode.MANUAL_INPUT_ONLY

    internal val canCloseEmptyVoiceInput: Boolean
        get() = canFillVoicePrompt && voiceInput?.transcript == ""

    internal val canStartEmptyThread: Boolean
        get() = composerText.isEmpty() && attachedScreenshots.isEmpty() && !isSending &&
            voiceInput == null && !isRuntimeSheetOpen && lastError == null &&
            retryablePrompt == null && retryableAttachments.isEmpty()

    val activeThread: AssistantThread?
        get() = threads.firstOrNull { it.id == activeThreadId } ?: threads.firstOrNull()

    val canSendPrompt: Boolean
        get() = !isSending && (composerText.isNotBlank() || attachedScreenshots.isNotEmpty())
}

object AssistantShareIntentParser {
    fun extractDraft(
        action: String?,
        mimeType: String?,
        subject: String?,
        text: String?,
        streamUris: List<String>,
        explicitPrompt: String? = null,
    ): String? {
        if (action == "android.intent.action.SEND" || action == "android.intent.action.SEND_MULTIPLE") {
            val cleanSubject = subject?.trim().orEmpty()
            val cleanText = text?.trim().orEmpty()
            val cleanStreams = streamUris.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (cleanSubject.isEmpty() && cleanText.isEmpty() && cleanStreams.isEmpty()) {
                return null
            }
            val combinedText = when {
                cleanSubject.isNotEmpty() && cleanText.isNotEmpty() && !cleanText.startsWith(cleanSubject) ->
                    "$cleanSubject\n$cleanText"
                cleanText.isNotEmpty() -> cleanText
                else -> cleanSubject
            }
            val isImage = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty().startsWith("image/")
            val streamSummary = when {
                cleanStreams.isEmpty() -> ""
                cleanStreams.size == 1 -> {
                    val label = extractUriName(cleanStreams.first())
                    if (isImage) "Shared image: $label" else "Shared item: $label"
                }
                else -> {
                    val noun = if (isImage) "images" else "items"
                    "Shared ${cleanStreams.size} $noun"
                }
            }
            return when {
                combinedText.isNotEmpty() && streamSummary.isNotEmpty() -> "$combinedText\n$streamSummary"
                combinedText.isNotEmpty() -> combinedText
                else -> streamSummary
            }
        }
        return explicitPrompt?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun extractSharePayload(
        action: String?,
        mimeType: String?,
        subject: String?,
        text: String?,
        streamUris: List<String>,
        explicitPrompt: String? = null,
        sourcePackage: String? = null,
    ): AssistantSharePayload? {
        val isScreenshotAction = action == AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT
        val isSendAction = action == "android.intent.action.SEND" || action == "android.intent.action.SEND_MULTIPLE"
        if (!isScreenshotAction && !isSendAction) {
            val prompt = explicitPrompt?.trim().orEmpty()
            return if (prompt.isNotEmpty()) {
                AssistantSharePayload(
                    draftText = prompt,
                    suggestedDisplayName = null,
                    imageUris = emptyList(),
                    nonImageUris = emptyList(),
                    isScreenshotAction = false,
                    blockedSelfCapture = false,
                )
            } else {
                null
            }
        }
        val cleanSubject = subject?.trim().orEmpty()
        val cleanText = text?.trim().orEmpty()
        if (isScreenshotAction && AssistantScreenshotCodec.isSelfScreenshotSource(sourcePackage)) {
            return AssistantSharePayload(
                draftText = cleanText,
                suggestedDisplayName = cleanSubject.takeIf { it.isNotEmpty() },
                imageUris = emptyList(),
                nonImageUris = emptyList(),
                isScreenshotAction = true,
                blockedSelfCapture = true,
            )
        }
        val validUris = streamUris
            .map { it.trim() }
            .filter { AssistantScreenshotCodec.isAllowedAttachmentUri(it) }
            .distinct()
            .take(AssistantScreenshotCodec.MAX_ATTACHMENTS)
        val imageUris = mutableListOf<String>()
        val nonImageUris = mutableListOf<String>()
        for (uri in validUris) {
            if (isScreenshotAction || AssistantScreenshotCodec.isImageMimeOrUri(mimeType, uri)) {
                imageUris += uri
            } else {
                nonImageUris += uri
            }
        }
        val draftText = if (isScreenshotAction || imageUris.isNotEmpty()) {
            cleanText
        } else {
            when {
                cleanSubject.isNotEmpty() && cleanText.isNotEmpty() && !cleanText.startsWith(cleanSubject) ->
                    "$cleanSubject\n$cleanText"
                cleanText.isNotEmpty() -> cleanText
                else -> cleanSubject
            }
        }
        if (draftText.isEmpty() && imageUris.isEmpty() && nonImageUris.isEmpty()) {
            return null
        }
        return AssistantSharePayload(
            draftText = draftText,
            suggestedDisplayName = cleanSubject.takeIf { it.isNotEmpty() },
            imageUris = imageUris,
            nonImageUris = nonImageUris,
            isScreenshotAction = isScreenshotAction,
            blockedSelfCapture = false,
        )
    }

    private fun extractUriName(rawUri: String): String {
        val stripped = rawUri.substringBefore('?').substringBefore('#').trimEnd('/')
        val segment = stripped.substringAfterLast('/').trim()
        return segment.ifEmpty { rawUri }
    }
}

class AssistantStore(
    private val transport: AlphaAgentTransport,
    private val persistence: AssistantPersistence = InMemoryAssistantPersistence(),
    private val voiceBridge: AssistantVoiceBridge = NoOpVoiceBridge(),
    initialThreads: List<AssistantThread> = emptyList(),
) {
    private val _uiState: MutableStateFlow<AssistantUiState>
    val uiState: StateFlow<AssistantUiState>

    private var turnCounter = 100
    private var threadCounter = 10
    private var epochClock = System.currentTimeMillis() / 1_000L

    init {
        val loaded = persistence.loadThreads().ifEmpty { initialThreads }
        _uiState = MutableStateFlow(
            AssistantUiState(
                threads = loaded,
                activeThreadId = loaded.firstOrNull()?.id.orEmpty(),
            ),
        )
        uiState = _uiState.asStateFlow()
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun applySharedDraft(draft: String) {
        val clean = draft.trim()
        if (clean.isEmpty()) return
        _uiState.update { it.copy(composerText = clean) }
    }

    fun attachScreenshots(
        incoming: List<AssistantScreenshotAttachment>,
        draftText: String? = null,
    ) {
        if (incoming.isEmpty() && draftText.isNullOrBlank()) return
        _uiState.update { state ->
            val existingBySource = state.attachedScreenshots.mapNotNull { it.sourceUri }.toMutableSet()
            val combined = state.attachedScreenshots.toMutableList()
            for (shot in incoming) {
                if (shot.sourceUri != null && shot.sourceUri in existingBySource) continue
                if (!AssistantScreenshotCodec.batchFits(combined, shot)) continue
                combined += shot
                if (shot.sourceUri != null) existingBySource += shot.sourceUri
            }
            val nextText = if (!draftText.isNullOrBlank()) draftText.trim() else state.composerText
            state.copy(
                attachedScreenshots = combined,
                composerText = nextText,
            )
        }
    }

    fun removeScreenshot(attachmentId: String) {
        _uiState.update { state ->
            val filtered = state.attachedScreenshots.filterNot { it.id == attachmentId }
            if (filtered.size == state.attachedScreenshots.size) state else state.copy(attachedScreenshots = filtered)
        }
    }

    fun clearScreenshots() {
        _uiState.update { state ->
            if (state.attachedScreenshots.isEmpty()) state else state.copy(attachedScreenshots = emptyList())
        }
    }

    fun selectThread(threadId: String) {
        if (_uiState.value.threads.any { it.id == threadId }) {
            _uiState.update {
                it.copy(
                    activeThreadId = threadId,
                    lastError = null,
                    retryablePrompt = null,
                    retryableAttachments = emptyList(),
                )
            }
        }
    }

    fun startNewThread() {
        createThread()
    }

    internal fun startNewThread(expected: AssistantUiState): AssistantThread? =
        if (_uiState.value === expected && expected.canStartEmptyThread) createThread() else null

    private fun createThread(): AssistantThread {
        val existing = _uiState.value.threads
        var newId: String
        do {
            epochClock += 1L
            newId = "thread-${epochClock}-${++threadCounter}"
        } while (existing.any { it.id == newId })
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
                attachedScreenshots = emptyList(),
                lastError = null,
                retryablePrompt = null,
                retryableAttachments = emptyList(),
            )
        }
        return fresh
    }

    fun openVoiceSheet(onAutoSubmitFinal: ((Long, String) -> Unit)? = null) {
        val visit = _uiState.getAndUpdate {
            it.copy(voiceVisit = it.voiceVisit + 1L, voiceInput = AssistantVoiceInput(VoiceCaptureMode.PREPARING))
        }.voiceVisit + 1L
        val mode = voiceBridge.beginCapture(
            onPartial = { partial -> changeRecognizingInput(visit) { it.copy(transcript = partial) } },
            onFinal = { finalText ->
                if (changeRecognizingInput(visit) { it.copy(mode = VoiceCaptureMode.IDLE, transcript = finalText) }) {
                    onAutoSubmitFinal?.invoke(visit, finalText)
                }
            },
            onEnded = { changeRecognizingInput(visit) { it.copy(mode = VoiceCaptureMode.MANUAL_FALLBACK) } },
        )
        _uiState.update { state ->
            val input = state.voiceInput
            if (state.voiceVisit == visit && input?.mode == VoiceCaptureMode.PREPARING) {
                state.copy(voiceInput = input.copy(mode = mode))
            } else state
        }
    }

    private fun changeRecognizingInput(visit: Long, change: (AssistantVoiceInput) -> AssistantVoiceInput): Boolean {
        fun AssistantUiState.recognizingInput() = voiceInput?.takeIf {
            voiceVisit == visit && (it.mode == VoiceCaptureMode.PREPARING || it.mode == VoiceCaptureMode.LISTENING_SPEECH_API)
        }
        val before = _uiState.getAndUpdate { state ->
            state.recognizingInput()?.let { state.copy(voiceInput = change(it)) } ?: state
        }
        return before.recognizingInput() != null
    }

    fun closeVoiceSheet(visit: Long? = null, expectedEmptyVoice: AssistantUiState? = null): Boolean {
        fun AssistantUiState.current() = (visit == null || voiceVisit == visit) &&
            (expectedEmptyVoice == null || this === expectedEmptyVoice && canCloseEmptyVoiceInput)
        val before = _uiState.getAndUpdate { state ->
            if (state.current()) state.copy(voiceInput = null) else state
        }
        if (!before.current()) return false
        voiceBridge.endCapture()
        return true
    }

    fun updateVoiceTranscript(visit: Long, transcript: String, expectedManualVoice: AssistantUiState? = null): Boolean {
        fun AssistantUiState.acceptsTranscript() = voiceVisit == visit && voiceInput != null &&
            (expectedManualVoice == null || this === expectedManualVoice && canFillVoicePrompt)
        val before = _uiState.getAndUpdate { state ->
            if (state.acceptsTranscript()) state.copy(voiceInput = state.voiceInput?.copy(transcript = transcript)) else state
        }
        return before.acceptsTranscript()
    }

    suspend fun submitVoiceTranscript(visit: Long, transcript: String) {
        val state = _uiState.value
        if (state.voiceVisit == visit && state.isVoiceSheetOpen) submitPrompt(explicitPrompt = transcript)
    }

    fun setRuntimeSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isRuntimeSheetOpen = open) }
    }

    suspend fun retryLastPrompt() {
        val state = _uiState.value
        val prompt = state.retryablePrompt ?: return
        submitPrompt(explicitPrompt = prompt, explicitAttachments = state.retryableAttachments)
    }

    suspend fun submitPrompt(
        explicitPrompt: String? = null,
        explicitAttachments: List<AssistantScreenshotAttachment>? = null,
    ) {
        val currentState = _uiState.value
        if (currentState.isSending) return
        val pendingScreenshots = explicitAttachments
            ?: if (explicitPrompt == null) currentState.attachedScreenshots else emptyList()
        val rawPrompt = (explicitPrompt ?: currentState.composerText).trim()
        if (rawPrompt.isEmpty() && pendingScreenshots.isEmpty()) return
        val prompt = rawPrompt.ifEmpty {
            AssistantScreenshotCodec.defaultPromptForAttachments(pendingScreenshots.size)
        }

        closeVoiceSheet()
        val existingThread = currentState.activeThread
        val currentThread = if (existingThread != null) {
            existingThread
        } else {
            epochClock += 1L
            val createdId = "thread-${epochClock}-${++threadCounter}"
            val created = AssistantThread(
                id = createdId,
                title = prompt.take(32),
                updatedLabel = "Now",
                turns = emptyList(),
            )
            persistence.saveThreadHeader(created, epochClock)
            _uiState.update { state ->
                state.copy(
                    threads = listOf(created) + state.threads,
                    activeThreadId = createdId,
                )
            }
            created
        }

        val threadId = currentThread.id
        val isRetryOfLastUserTurn = currentState.retryablePrompt == prompt &&
            currentThread.turns.lastOrNull()?.let { it.author == TurnAuthor.USER && it.text == prompt } == true
        val updatedTitle = if (currentThread.turns.isEmpty()) prompt.take(32) else currentThread.title
        val assistantSeq: Int

        if (isRetryOfLastUserTurn) {
            assistantSeq = currentThread.turns.size
            _uiState.update { state ->
                state.copy(
                    isSending = true,
                    lastError = null,
                    retryablePrompt = null,
                    retryableAttachments = emptyList(),
                )
            }
        } else {
            epochClock += 1L
            val userSeq = currentThread.turns.size
            assistantSeq = userSeq + 1
            val userTurn = AssistantTurn(
                id = "u-${epochClock}-${++turnCounter}",
                author = TurnAuthor.USER,
                text = prompt,
                timestampLabel = "Now",
                attachments = pendingScreenshots,
            )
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
                    attachedScreenshots = if (explicitAttachments == null && explicitPrompt == null) {
                        emptyList()
                    } else {
                        state.attachedScreenshots
                    },
                    isSending = true,
                    lastError = null,
                    retryablePrompt = null,
                    retryableAttachments = emptyList(),
                )
            }
        }

        val reply = try {
            if (pendingScreenshots.isEmpty()) {
                transport.sendAssistantPrompt(prompt = prompt, threadId = threadId)
            } else {
                transport.sendAssistantPrompt(
                    prompt = prompt,
                    threadId = threadId,
                    attachments = emptyList(),
                    images = pendingScreenshots.map { it.toWireImage() },
                )
            }
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isSending = false) }
            throw e
        } catch (t: Throwable) {
            val message = t.message?.trim()?.takeIf { it.isNotEmpty() } ?: "Could not reach Alpha right now."
            _uiState.update {
                it.copy(
                    isSending = false,
                    lastError = message,
                    retryablePrompt = prompt,
                    retryableAttachments = pendingScreenshots,
                )
            }
            return
        }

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
        persistence.appendTurn(threadId, assistantTurn, assistantSeq)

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
                lastError = null,
                retryablePrompt = null,
                retryableAttachments = emptyList(),
            )
        }
    }

    fun release() {
        _uiState.update { it.copy(voiceInput = null) }
        voiceBridge.release()
    }

    fun currentModelLabel(): String {
        return transport.connectionState.value.modelLabel.ifBlank { AlphaBinderContract.DEFAULT_LOCAL_MODEL }
    }
}

object AssistantContextBuilder {
    fun fromState(state: AssistantUiState): ForegroundContextSnapshot {
        val thread = state.activeThread
        val screen = if (state.isVoiceSheetOpen) "voice" else if (thread != null) "chat" else "home"
        return if (thread != null) {
            ForegroundContextSnapshot(
                view = "assistant",
                route = "/assistant/thread/${thread.id}",
                screen = screen,
                focusedEntityId = thread.id,
                summary = "Active conversation (${thread.turns.size} turns)",
                sensitive = false,
                metadata = mapOf(
                    "turnCount" to thread.turns.size.toString(),
                    "sending" to state.isSending.toString(),
                    "voiceOpen" to state.isVoiceSheetOpen.toString(),
                ),
            )
        } else {
            ForegroundContextSnapshot(
                view = "assistant",
                route = "/assistant",
                screen = screen,
                summary = "Alpha Assistant",
                sensitive = false,
                metadata = mapOf(
                    "threadCount" to state.threads.size.toString(),
                    "sending" to state.isSending.toString(),
                    "voiceOpen" to state.isVoiceSheetOpen.toString(),
                ),
            )
        }
    }
}

object AssistantAgentOpenHandler {
    fun apply(store: AssistantStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "assistant")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val first = target.firstSegment()?.lowercase(Locale.ROOT)
        val explicitThreadId = when {
            first == "thread" -> target.secondSegment()
            else -> target.queryOrPayload("threadId", "id")
        }
        when {
            first == "new" -> store.startNewThread()
            !explicitThreadId.isNullOrBlank() -> {
                val exists = store.uiState.value.threads.any { it.id == explicitThreadId }
                if (!exists) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                store.selectThread(explicitThreadId)
            }
        }
        val prompt = target.queryOrPayload("prompt", "draft", "text")
        if (!prompt.isNullOrBlank()) {
            store.applySharedDraft(prompt)
        }
        verified.reply(true, """{"view":"assistant"}""", null)
        return true
    }
}
