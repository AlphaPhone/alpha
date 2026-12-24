package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.SpeechOutput
import ai.alphacompute.nativeapp.common.ipc.ReplyQuestions
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.VoiceFinalizer
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AssistantReplyEnvelope
import ai.alphacompute.nativeapp.common.ipc.AssistantSendFailure
import ai.alphacompute.nativeapp.common.ipc.AssistantSendProblem
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.CalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.CalendarOrigin
import ai.alphacompute.nativeapp.common.ipc.CalendarSubmission
import ai.alphacompute.nativeapp.common.ipc.ConversationRoute
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import android.text.format.DateUtils
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

enum class TurnAuthor {
    USER,
    ASSISTANT,
}

enum class ComposerRightAction {
    MIC,
    SEND,
    STOP,
    CANCEL_ATTACHMENT,
}

data class AssistantTurn(
    val id: String,
    val author: TurnAuthor,
    val text: String,
    val timestampLabel: String,
    val receipts: List<ToolCallReceipt> = emptyList(),
    val attachments: List<AssistantScreenshotAttachment> = emptyList(),
    val quotedText: String? = null,
    val clientMessageId: String? = null,
    val calendarOrigin: CalendarOrigin? = null,
    val serverMessageId: String? = null,
) {
    internal val calendarText: Boolean get() = id.removePrefix("f-").startsWith("calendar-")

    internal fun replyContent() = if (calendarText) ParsedAssistantReply(text, text, text, emptyList())
        else AssistantRichTextParser.parse(text)

    internal fun forked() = copy(
        id = (if (calendarText) "f-calendar-" else "f-") + UUID.randomUUID(),
        clientMessageId = null, calendarOrigin = null, serverMessageId = null,
    )
}

data class AssistantThread(
    val id: String,
    val title: String,
    val updatedLabel: String,
    val turns: List<AssistantTurn>,
    val conversationId: String? = null,
    val originalThreadId: String? = null,
    val updatedEpochSec: Long = 0L,
) {
    internal fun updatedLabelAt(nowMs: Long): String {
        val updatedMs = updatedEpochSec * 1_000L
        return if (updatedLabel.isEmpty() || nowMs - updatedMs < DateUtils.MINUTE_IN_MILLIS) updatedLabel
        else DateUtils.getRelativeTimeSpanString(updatedMs, nowMs, DateUtils.MINUTE_IN_MILLIS).toString()
    }
}

private fun String.takeWholeCharacters(max: Int): String = take(max).dropLastWhile { it.isHighSurrogate() }

data class AssistantVoiceInput(val mode: VoiceCaptureMode, val transcript: String = "", internal val inputVisit: Any? = null)

// spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
private fun inputVisit(previous: String, prior: Any?, text: String, visit: Any?) =
    visit?.takeIf { text.isNotBlank() && (previous.isBlank() || prior === it) }

/** A voice session this app hands to Ask Alpha: the words heard so far, and whether its reply is still to be spoken here first. */
data class AssistantVoiceHandoff(
    val heard: String,
    val replyPending: Boolean,
    val finalWords: VoiceFinalizer.Ticket? = null,
)

class AssistantNoticePage(
    val turns: List<AssistantTurn>,
    val anchor: Int,
    val localSize: Int,
    val earlier: String?,
    val later: String?,
)

data class AssistantUiState(
    val threads: List<AssistantThread> = emptyList(),
    val activeThreadId: String = "",
    val composerText: String = "",
    val attachedScreenshots: List<AssistantScreenshotAttachment> = emptyList(),
    val isSending: Boolean = false,
    val voiceVisit: Long = 0L,
    val voiceInput: AssistantVoiceInput? = null,
    val voicePhase: VoiceUiPhase = VoiceUiPhase.IDLE,
    val voiceRmsLevel: Float = 0f,
    val isVoiceMicMuted: Boolean = false,
    val isSpeakerMuted: Boolean = false,
    val isAttachSheetOpen: Boolean = false,
    val attachmentNotice: String? = null,
    internal val attachmentRead: Long? = null,
    val selectedTurnId: String? = null,
    val replyingToTurn: AssistantTurn? = null,
    val editingTurn: AssistantTurn? = null,
    val readingAloudTurnId: String? = null,
    val isRuntimeSheetOpen: Boolean = false,
    val lastError: String? = null,
    internal val failedTurnId: String? = null,
    internal val failedQuote: AssistantTurn? = null,
    internal val recalledTurnId: String? = null,
    val noticePage: AssistantNoticePage? = null,
    internal val editorVisit: Long = 0,
    internal val recoveredBlank: Boolean = false,
    internal val unclaimedVoiceDraft: Boolean = false,
    internal val confirmedRequest: String? = null,
    internal val composerVisit: Any? = null,
    val openThreadsRequestNonce: Long = 0L,
) {
    internal fun directInput(visit: Any?, explicit: String?, voice: Boolean): Boolean {
        if (visit == null || replyingToTurn != null || editingTurn != null || recalledTurnId != null ||
            attachedScreenshots.isNotEmpty() || isAttachSheetOpen || isRuntimeSheetOpen || noticePage != null
        ) return false
        if (explicit == null) return !voice && !isVoiceSheetOpen && !unclaimedVoiceDraft && visit === composerVisit
        if (!voice || !isVoiceSheetOpen || explicit != voiceTranscript || composerText.isNotEmpty()) return false
        return (voiceMode == VoiceCaptureMode.IDLE && voicePhase == VoiceUiPhase.TRANSCRIBING && !isVoiceMicMuted) ||
            (canFillVoicePrompt && voiceInput?.inputVisit === visit)
    }

    internal val canReceiveCalendar: Boolean
        get() = !isSending && !isVoiceSheetOpen && readingAloudTurnId == null && noticePage == null && attachmentRead == null

    internal val failedTurn: AssistantTurn?
        get() = failedTurnId?.let { id -> activeThread?.turns?.lastOrNull()?.takeIf { it.id == id && it.author == TurnAuthor.USER } }

    val retryablePrompt: String? get() = failedTurn?.text
    val retryableAttachments: List<AssistantScreenshotAttachment> get() = failedTurn?.attachments.orEmpty()

    internal fun canOpenNotice(id: String): Boolean = readingAloudTurnId == null &&
        (canStartEmptyThread || (activeThread?.conversationId == id && copy(composerText = "").canStartEmptyThread))

    internal val visibleTurns: List<AssistantTurn>
        get() {
            val local = activeThread?.turns.orEmpty()
            val page = noticePage ?: return local
            return if (local.size <= page.localSize) page.turns else page.turns + local.drop(page.localSize)
        }

    val conversationRoute: ConversationRoute
        get() {
            val thread = activeThread ?: return if (recoveredBlank) ConversationRoute.New() else ConversationRoute.Latest
            val id = thread.conversationId ?: return ConversationRoute.New()
            return ConversationRoute.Existing(id)
        }

    val isVoiceSheetOpen: Boolean
        get() = voiceInput != null

    val voiceMode: VoiceCaptureMode
        get() = voiceInput?.mode ?: VoiceCaptureMode.IDLE

    // spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"
    internal val voiceHoldsScreen: Boolean
        get() = isVoiceSheetOpen && voicePhase != VoiceUiPhase.IDLE && when (voiceMode) {
            VoiceCaptureMode.IDLE, VoiceCaptureMode.PREPARING, VoiceCaptureMode.LISTENING_SPEECH_API -> true
            VoiceCaptureMode.STOPPED, VoiceCaptureMode.MANUAL_FALLBACK, VoiceCaptureMode.MANUAL_INPUT_ONLY -> false
        }

    val voiceTranscript: String
        get() = voiceInput?.transcript.orEmpty()

    internal val canFillVoicePrompt: Boolean
        get() = !isSending && voiceInput?.mode == VoiceCaptureMode.MANUAL_INPUT_ONLY

    internal val canCloseEmptyVoiceInput: Boolean
        get() = canFillVoicePrompt && voiceInput?.transcript == ""

    internal val canChangeThread: Boolean
        get() = attachmentRead == null && !isSending && voiceInput == null && composerText.isEmpty() && attachedScreenshots.isEmpty() &&
            editingTurn == null && replyingToTurn == null

    val originalThreadId: String?
        get() = activeThread?.originalThreadId?.takeIf { origin ->
            origin != activeThreadId && threads.any { it.id == origin }
        }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    internal fun canAnswer(turn: AssistantTurn): Boolean =
        turn.author == TurnAuthor.ASSISTANT && !turn.id.startsWith("f-") && !turn.calendarText &&
            noticePage?.later == null && visibleTurns.lastOrNull() === turn && canStartEmptyThread &&
            !isAttachSheetOpen && selectedTurnId == null && readingAloudTurnId == null &&
            recalledTurnId == null && !unclaimedVoiceDraft && voicePhase == VoiceUiPhase.IDLE

    internal val canStartEmptyThread: Boolean
        get() = canChangeThread && !isRuntimeSheetOpen && lastError == null &&
            retryablePrompt == null && retryableAttachments.isEmpty()

    val activeThread: AssistantThread?
        get() = threads.firstOrNull { it.id == activeThreadId } ?: threads.firstOrNull()

    val canSendPrompt: Boolean
        get() = attachmentRead == null && !isSending && (composerText.isNotBlank() || attachedScreenshots.isNotEmpty())

    val composerRightAction: ComposerRightAction
        get() = when {
            attachmentRead != null -> ComposerRightAction.CANCEL_ATTACHMENT
            isSending -> ComposerRightAction.STOP
            composerText.isNotBlank() || attachedScreenshots.isNotEmpty() -> ComposerRightAction.SEND
            else -> ComposerRightAction.MIC
        }

    internal val canOpenAttachments: Boolean
        get() = !isSending && attachmentRead == null && remainingAttachmentSlots > 0

    val remainingAttachmentSlots: Int
        get() = (AssistantScreenshotCodec.MAX_ATTACHMENTS - attachedScreenshots.size).coerceAtLeast(0)
}

internal const val ASSISTANT_SHARE_WAIT_MS = 3_000L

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
        alternateSourcePackage: String? = null,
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
        if (AssistantScreenshotCodec.isSelfScreenshotSource(sourcePackage) ||
            AssistantScreenshotCodec.isSelfScreenshotSource(alternateSourcePackage)
        ) {
            return AssistantSharePayload(
                draftText = "",
                suggestedDisplayName = null,
                imageUris = emptyList(),
                nonImageUris = emptyList(),
                isScreenshotAction = isScreenshotAction,
                blockedSelfCapture = true,
            )
        }
        val cleanSubject = subject?.trim().orEmpty()
        val cleanText = text?.trim().orEmpty()
        val validUris = streamUris
            .map { it.trim() }
            .filter { AssistantScreenshotCodec.isAllowedAttachmentUri(it) }
            .distinct()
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
    private var persistence: AssistantPersistence = InMemoryAssistantPersistence(),
    private val voiceBridge: AssistantVoiceBridge = NoOpVoiceBridge(),
    initialThreads: List<AssistantThread> = emptyList(),
    private val speechOutput: SpeechOutput = NoOpSpeechOutput(),
    private val questions: ReplyQuestions = ReplyQuestions(),
    private val voiceAllowed: () -> Boolean = { true },
) {
    private val _uiState: MutableStateFlow<AssistantUiState>
    val uiState: StateFlow<AssistantUiState>

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    internal class PlainDraft(
        val session: ResidentSession?,
        val localId: String,
        val conversation: String?,
        val text: String,
        val editorVisit: Long,
    )

    private class IncomingShare(
        val payload: AssistantSharePayload,
        val startedAtMs: Long,
        var destination: AssistantUiState,
        var session: ResidentSession?,
    )

    private var incomingShare: IncomingShare? = null
    internal val waitingForShare get() = incomingShare != null
    private var released = false
    internal val noticeRead = MutableStateFlow<Any?>(null)
    private var activeSession = transport.ownerSession.value
    private var waitingDraft: PlainDraft? = null
    private var nextAttachmentRead = 0L
    private var epochClock = System.currentTimeMillis() / 1_000L
    private var voiceAutoSubmitCallback: ((Long, String) -> Unit)? = null
    private class Send(val talk: Boolean)
    private var activeSend: Send? = null
    private var readVisit = Any()
    private var waitingForRead: kotlinx.coroutines.CompletableDeferred<String?>? = null

    internal fun retireReadReply() {
        readVisit = Any()
        waitingForRead?.complete(null)
        waitingForRead = null
    }
    internal val pendingSend: Any? get() = activeSend?.takeIf { uiState.value.isSending }
    private var handedOffReply: (() -> Unit)? = null
    private var captureAttempt = 0L

    private sealed interface Playback {
        data object Idle : Playback
        class Playing(val id: String = UUID.randomUUID().toString()) : Playback
        data object StopUnconfirmed : Playback
    }

    private var playback: Playback = Playback.Idle
    internal val playbackVisit: Any get() = playback

    private fun advanceClock() {
        epochClock = maxOf(epochClock + 1L, System.currentTimeMillis() / 1_000L)
    }

    private fun selectedThreadId(loaded: List<AssistantThread>): String {
        val selected = persistence.selectedThreadId
        return loaded.firstOrNull { it.id == selected }?.id ?: loaded.firstOrNull()?.id.orEmpty()
    }

    init {
        val loaded = persistence.loadThreads().ifEmpty { initialThreads }
        _uiState = MutableStateFlow(
            AssistantUiState(
                threads = loaded,
                activeThreadId = selectedThreadId(loaded),
            ),
        )
        uiState = _uiState.asStateFlow()
    }

    internal fun currentScreenState(): AssistantUiState? =
        uiState.value.takeIf { !released && activeSession === transport.ownerSession.value }

    internal fun currentEditor(shown: AssistantUiState): Boolean {
        val current = currentScreenState() ?: return false
        return current.editorVisit == shown.editorVisit && current.activeThreadId == shown.activeThreadId
    }

    internal fun retireWaitingDraft() {
        waitingDraft = null
        discardShare()
    }

    private fun plainDraft(previous: AssistantUiState): PlainDraft? {
        if (previous.composerText.isBlank() || previous.unclaimedVoiceDraft || previous.recalledTurnId != null ||
            !previous.copy(composerText = "").canStartEmptyThread
        ) return null
        return PlainDraft(
            activeSession, previous.activeThreadId, previous.activeThread?.conversationId, previous.composerText, previous.editorVisit,
        )
    }

    internal fun rotationDraft(): PlainDraft? = currentScreenState()?.let(::plainDraft)

    internal fun restoreRotationDraft(draft: PlainDraft) {
        val state = currentScreenState() ?: return
        if (activeSession !== draft.session || !state.canStartEmptyThread ||
            state.activeThreadId != draft.localId || state.activeThread?.conversationId != draft.conversation
        ) return
        _uiState.value = state.copy(
            composerText = draft.text,
            editorVisit = draft.editorVisit + 1,
            recoveredBlank = state.threads.isEmpty(),
        )
    }

    internal fun replaceOwner(
        next: AssistantPersistence,
        session: ResidentSession? = transport.ownerSession.value,
        visible: Boolean = true,
    ) {
        val previous = _uiState.value
        val reconnect = if (activeSession != null) {
            plainDraft(previous)?.takeIf { it.session?.assistantDraftVisit != null }
        } else waitingDraft?.takeIf { previous.canStartEmptyThread }
        waitingDraft = reconnect?.takeIf { visible && session == null }
        val share = incomingShare?.takeIf {
            activeSession == null && session != null && it.session == null && it.destination === previous
        }
        discardShare()
        retireReadReply()
        transport.retireChatTurn()
        activeSession = session
        noticeRead.value = null
        activeSend = null
        handedOffReply = null
        voiceAutoSubmitCallback = null
        _uiState.value = AssistantUiState(
            editorVisit = previous.editorVisit + 1,
            voiceVisit = previous.voiceVisit + 1,
        )
        voiceBridge.endCapture()
        stopSpeech()
        persistence = next
        val loaded = next.loadThreads()
        val selected = selectedThreadId(loaded)
        val restored = reconnect?.takeIf {
            visible && session != null && session === transport.ownerSession.value &&
                it.session != null && session.ownerScope == it.session.ownerScope &&
                session.assistantDraftVisit == it.session.assistantDraftVisit &&
                selected == it.localId && loaded.firstOrNull { thread -> thread.id == selected }?.conversationId == it.conversation
        }
        _uiState.update {
            it.copy(
                threads = loaded,
                activeThreadId = selected,
                recoveredBlank = restored != null && loaded.isEmpty(),
                composerText = restored?.text.orEmpty(),
            )
        }
        val current = currentScreenState()
        if (share != null && current != null && current.canStartEmptyThread) {
            share.session = session
            share.destination = current
            incomingShare = share
        }
    }

    fun updateComposer(text: String) = editComposer(text, null)

    internal fun editComposer(text: String, visit: Any?) {
        retireWaitingDraft()
        _uiState.update {
            it.copy(
                composerText = text, unclaimedVoiceDraft = false, recalledTurnId = null, selectedTurnId = null,
                composerVisit = inputVisit(it.composerText, it.composerVisit, text, visit),
            )
        }
    }

    // spec/app/assistant/composer.md, "Text another area hands to Ask Alpha goes only into an empty composer, as a draft the owner sends"
    internal fun stageShare(payload: AssistantSharePayload, nowMs: Long, coldStart: Boolean): Boolean {
        if (payload.blockedSelfCapture) return false
        val state = currentScreenState()
        if (state == null || (activeSession == null && (!coldStart || state.activeThread != null))) {
            setAttachmentNotice("Reconnect to Alpha, then share again.")
            return false
        }
        if (!state.canChangeThread || state.isRuntimeSheetOpen || state.isAttachSheetOpen) {
            setAttachmentNotice("Finish the current message before starting another.")
            return false
        }
        incomingShare = IncomingShare(payload, nowMs, state, activeSession)
        return true
    }

    internal fun discardShare() {
        incomingShare = null
    }

    internal fun expireShare(nowMs: Long) {
        val share = incomingShare ?: return
        if (nowMs - share.startedAtMs in 0L until ASSISTANT_SHARE_WAIT_MS) return
        discardShare()
        if (share.destination === currentScreenState()) setAttachmentNotice("Reconnect to Alpha, then share again.")
    }

    internal fun takeShare(nowMs: Long, unlocked: Boolean): AssistantSharePayload? {
        if (!unlocked) discardShare()
        expireShare(nowMs)
        val share = incomingShare ?: return null
        val session = activeSession ?: return null
        discardShare()
        if (share.session !== session || share.destination !== currentScreenState()) return null
        applySharedDraft(share.payload.draftText)
        return share.payload
    }

    fun applySharedDraft(draft: String) {
        val clean = draft.trim()
        if (clean.isEmpty()) return
        _uiState.update {
            if (it.canChangeThread) it.copy(composerText = clean, composerVisit = null, selectedTurnId = null)
            else it.copy(attachmentNotice = "Finish the current message before starting another.")
        }
    }

    fun setAttachSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isAttachSheetOpen = open, selectedTurnId = null) }
    }

    fun setAttachmentNotice(notice: String?) {
        _uiState.update { it.copy(attachmentNotice = notice) }
    }

    fun clearAttachmentNotice() {
        _uiState.update { it.copy(attachmentNotice = null) }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    internal fun beginAttachmentRead(): Long? {
        val state = currentScreenState() ?: return null
        if (state.attachmentRead != null || state.isSending || state.isVoiceSheetOpen || state.remainingAttachmentSlots == 0) return null
        val ticket = ++nextAttachmentRead
        _uiState.value = state.copy(attachmentRead = ticket, attachmentNotice = null)
        return ticket
    }

    internal fun cancelAttachmentRead(ticket: Long? = _uiState.value.attachmentRead) {
        if (ticket == null) return
        _uiState.update { state -> if (state.attachmentRead == ticket) state.copy(attachmentRead = null) else state }
    }

    internal fun finishAttachmentRead(
        ticket: Long,
        decoded: List<AssistantScreenshotAttachment>,
        notice: String? = null,
    ) {
        if (_uiState.value.attachmentRead != ticket) return
        cancelAttachmentRead(ticket)
        if (activeSession !== transport.ownerSession.value) return
        if (decoded.isNotEmpty()) attachScreenshots(decoded)
        if (notice != null) setAttachmentNotice(notice)
    }

    fun attachScreenshots(
        incoming: List<AssistantScreenshotAttachment>,
        draftText: String? = null,
    ) {
        if (incoming.isEmpty() && draftText.isNullOrBlank()) return
        _uiState.update { state ->
            val existingBySource = state.attachedScreenshots.mapNotNull { it.sourceUri }.toMutableSet()
            val combined = state.attachedScreenshots.toMutableList()
            var skippedCount = 0
            for (shot in incoming) {
                if (shot.sourceUri != null && shot.sourceUri in existingBySource) continue
                if (!AssistantScreenshotCodec.batchFits(combined, shot)) {
                    skippedCount += 1
                    continue
                }
                combined += shot
                if (shot.sourceUri != null) existingBySource += shot.sourceUri
            }
            val nextText = if (!draftText.isNullOrBlank()) draftText.trim() else state.composerText
            val notice = if (skippedCount > 0) {
                "Up to ${AssistantScreenshotCodec.MAX_ATTACHMENTS} files (15 MB total) can be attached."
            } else {
                null
            }
            state.copy(
                attachedScreenshots = combined,
                composerText = nextText,
                composerVisit = state.composerVisit.takeIf { draftText.isNullOrBlank() },
                attachmentNotice = notice,
                selectedTurnId = null,
            )
        }
    }

    fun removeScreenshot(attachmentId: String) {
        _uiState.update { state ->
            val filtered = state.attachedScreenshots.filterNot { it.id == attachmentId }
            if (filtered.size == state.attachedScreenshots.size) {
                state
            } else {
                state.copy(attachedScreenshots = filtered, attachmentNotice = null)
            }
        }
    }

    fun clearScreenshots() {
        _uiState.update { state ->
            if (state.attachedScreenshots.isEmpty()) state else state.copy(attachedScreenshots = emptyList(), attachmentNotice = null)
        }
    }

    fun toggleTurnSelection(turnId: String) {
        _uiState.update { state ->
            val next = if (state.selectedTurnId == turnId) null else turnId
            state.copy(selectedTurnId = next)
        }
    }

    fun clearTurnSelection() {
        _uiState.update { state ->
            if (state.selectedTurnId == null) state else state.copy(selectedTurnId = null)
        }
    }

    fun startReplyToTurn(turnId: String) {
        val turn = _uiState.value.visibleTurns.firstOrNull { it.id == turnId } ?: return
        _uiState.update {
            it.copy(
                replyingToTurn = turn,
                editingTurn = null,
                selectedTurnId = null,
            )
        }
    }

    fun clearReplyQuote() {
        _uiState.update { it.copy(replyingToTurn = null) }
    }

    // spec/app/assistant/composer.md, "Edit and resend puts a message the owner sent in an empty composer, to be sent as a new message"
    fun startEditingTurn(turnId: String) {
        val state = currentScreenState()?.takeIf { it.canStartEmptyThread } ?: return
        val turn = state.visibleTurns.firstOrNull {
            it.id == turnId && it.author == TurnAuthor.USER
        } ?: return
        _uiState.update {
            it.copy(
                editingTurn = turn,
                replyingToTurn = null,
                composerText = turn.text,
                composerVisit = null,
                attachedScreenshots = turn.attachments,
                selectedTurnId = null,
            )
        }
    }

    // spec/app/assistant/composer.md, "Back, or removing the mark, leaves an edit as an ordinary draft"
    fun cancelEditing() {
        _uiState.update { it.copy(editingTurn = null) }
    }

    fun forkConversationFromTurn(turnId: String): String? {
        val currentState = _uiState.value
        if (!currentState.canChangeThread) return null
        val active = currentState.activeThread ?: return null
        val index = currentState.visibleTurns.indexOfFirst { it.id == turnId }
        if (index < 0) return null
        stopReadAloud()
        advanceClock()
        val newThreadId = "thread-${UUID.randomUUID()}"
        val forkedTurns = currentState.visibleTurns.take(index + 1).map { source ->
            source.forked()
        }
        val titleSource = forkedTurns.firstOrNull { it.author == TurnAuthor.USER }?.text
            ?: active.title
        val forkedThread = AssistantThread(
            id = newThreadId,
            title = titleSource.trim().ifEmpty { "Forked conversation" }.takeWholeCharacters(32),
            updatedLabel = "Now",
            turns = forkedTurns,
            originalThreadId = active.id,
            updatedEpochSec = epochClock,
        )
        persistence.saveThreadHeader(forkedThread, epochClock)
        persistence.replaceThreadTurns(newThreadId, forkedTurns)
        retireReadReply()
        persistence.selectedThreadId = newThreadId
        transport.retireChatTurn()
        _uiState.update { state ->
            state.copy(
                threads = listOf(forkedThread) + state.threads,
                noticePage = null,
                activeThreadId = newThreadId,
                selectedTurnId = null,
                replyingToTurn = null,
                editingTurn = null,
                lastError = null,
                failedTurnId = null,
                failedQuote = null,
                recalledTurnId = null,
            )
        }
        return newThreadId
    }

    // spec/app/voice/output.md, "Only the current reading's audio plays, and it ends once, as its own answer says"
    private fun speak(text: String, finished: () -> Unit = {}) {
        val request = Playback.Playing()
        playback = request
        var dispatching = true
        var inlineResult: Boolean? = null
        fun settle(played: Boolean) {
            if (playback !== request) return
            if (dispatching) {
                if (inlineResult == null) inlineResult = played
                return
            }
            if (!stopSpeech()) return
            when {
                !voiceAllowed() -> retireVoice()
                played -> finished()
                else -> {
                    retireVoice()
                    _uiState.update { it.copy(lastError = "Alpha couldn’t read the reply aloud.") }
                }
            }
        }
        try {
            speechOutput.speak(request.id, text, { settle(true) }, { settle(false) })
        } catch (_: Exception) {
            inlineResult = false
        } finally {
            dispatching = false
        }
        inlineResult?.let(::settle)
    }

    /** Retire callbacks before stopping the engine. An uncertain stop keeps the microphone closed. */
    private fun stopSpeech(): Boolean {
        if (playback === Playback.Idle) return true
        if (playback is Playback.Playing) {
            playback = Playback.StopUnconfirmed
            if (runCatching { speechOutput.stop() }.getOrDefault(false)) {
                playback = Playback.Idle
                _uiState.update { it.copy(readingAloudTurnId = null) }
                return true
            }
        }
        handedOffReply = null
        voiceAutoSubmitCallback = null
        _uiState.update {
            it.copy(
                voiceInput = null,
                voicePhase = VoiceUiPhase.IDLE,
                voiceRmsLevel = 0f,
                readingAloudTurnId = null,
                lastError = "Speech could not be stopped. Restart Alpha.",
            )
        }
        return false
    }

    fun toggleReadAloud(turnId: String) {
        val state = _uiState.value
        if (state.readingAloudTurnId == turnId) {
            stopReadAloud()
            return
        }
        if (state.isVoiceSheetOpen || handedOffReply != null || activeSession !== transport.ownerSession.value || !voiceAllowed()) return
        val turn = state.visibleTurns.firstOrNull {
            it.id == turnId && it.author == TurnAuthor.ASSISTANT && it.text.isNotBlank()
        } ?: return
        val spoken = turn.replyContent().spokenText
        if (spoken.isEmpty() || !stopSpeech()) return
        _uiState.update { it.copy(readingAloudTurnId = turnId) }
        speak(spoken)
    }

    fun stopReadAloud() {
        if (_uiState.value.readingAloudTurnId != null) stopSpeech()
    }

    // spec/app/assistant/chats.md, "A page of the conversation showing is taken only from the newest asking"
    internal fun showNotice(expected: AssistantUiState, page: AssistantThread, window: AssistantNoticePage): Boolean {
        if (currentScreenState() !== expected || !expected.canOpenNotice(page.conversationId ?: return false)) return false
        val matches = expected.threads.filter { it.conversationId == page.conversationId }
        if (matches.size > 1) return false
        val thread = matches.singleOrNull() ?: page
        val storage = persistence
        val insertAt = if (matches.isEmpty()) epochClock + 1L else null
        fun current() = persistence === storage && currentScreenState() === expected
        try {
            if (expected.activeThreadId != thread.id && !storage.selectNoticeThread(thread, insertAt, ::current)) return false
        } catch (_: Exception) {
            return false
        }
        if (!current()) return false
        retireReadReply()
        if (expected.activeThreadId != thread.id) transport.retireChatTurn()
        if (insertAt != null) epochClock = insertAt
        _uiState.value = expected.copy(
            threads = if (matches.isEmpty()) listOf(thread) + expected.threads else expected.threads,
            activeThreadId = thread.id,
            selectedTurnId = null,
            isAttachSheetOpen = false,
            noticePage = window,
        )
        return true
    }

    fun selectThread(threadId: String) {
        if (_uiState.value.canChangeThread && _uiState.value.threads.any { it.id == threadId }) {
            if (threadId != _uiState.value.activeThreadId) retireReadReply()
            persistence.selectedThreadId = threadId
            if (_uiState.value.activeThreadId != threadId) transport.retireChatTurn()
            stopReadAloud()
            _uiState.update {
                it.copy(
                    noticePage = null,
                    activeThreadId = threadId,
                    selectedTurnId = null,
                    replyingToTurn = null,
                    editingTurn = null,
                    lastError = null,
                    failedTurnId = null,
                    failedQuote = null,
                    recalledTurnId = null,
                )
            }
        }
    }

    fun startNewThread() {
        if (_uiState.value.canChangeThread) createThread() else stopReadAloud()
    }

    internal fun startNewThread(expected: AssistantUiState): AssistantThread? =
        if (currentScreenState() === expected && expected.canStartEmptyThread) createThread() else null

    private fun createThread(): AssistantThread {
        retireReadReply()
        stopReadAloud()
        advanceClock()
        val newId = "thread-${UUID.randomUUID()}"
        val fresh = AssistantThread(
            id = newId,
            title = "New conversation",
            updatedLabel = "Now",
            turns = emptyList(),
            updatedEpochSec = epochClock,
        )
        persistence.saveThreadHeader(fresh, epochClock)
        persistence.selectedThreadId = newId
        transport.retireChatTurn()
        _uiState.update { state ->
            state.copy(
                threads = listOf(fresh) + state.threads,
                noticePage = null,
                activeThreadId = newId,
                composerText = "",
                composerVisit = null,
                attachedScreenshots = emptyList(),
                attachmentNotice = null,
                selectedTurnId = null,
                replyingToTurn = null,
                editingTurn = null,
                lastError = null,
                failedTurnId = null,
                failedQuote = null,
                recalledTurnId = null,
            )
        }
        return fresh
    }

    @JvmName("openVoiceSheetSimple")
    fun openVoiceSheet(onAutoSubmitFinal: (String) -> Unit) {
        openVoiceSheet { _, finalText -> onAutoSubmitFinal(finalText) }
    }

    fun openVoiceSheet(onAutoSubmitFinal: ((Long, String) -> Unit)? = null) {
        val current = currentScreenState() ?: return
        if (current.attachmentRead != null || current.isSending || current.isVoiceSheetOpen || handedOffReply != null) return
        if (!voiceAllowed() || !stopSpeech()) return
        voiceAutoSubmitCallback = onAutoSubmitFinal
        val visit = _uiState.getAndUpdate {
            it.copy(
                voiceVisit = it.voiceVisit + 1L,
                voiceInput = AssistantVoiceInput(VoiceCaptureMode.PREPARING),
                voicePhase = VoiceUiPhase.STARTING,
                isVoiceMicMuted = false,
                voiceRmsLevel = 0f,
                selectedTurnId = null,
                isAttachSheetOpen = false,
            )
        }.voiceVisit + 1L
        startVoiceListeningInternal(visit, onAutoSubmitFinal)
    }

    private fun changeRecognizingInput(
        visit: Long,
        change: (AssistantVoiceInput) -> AssistantVoiceInput,
        extra: (AssistantUiState) -> AssistantUiState = { it },
    ): Boolean {
        fun AssistantUiState.recognizingInput() = voiceInput?.takeIf {
            voiceVisit == visit && (it.mode == VoiceCaptureMode.PREPARING || it.mode == VoiceCaptureMode.LISTENING_SPEECH_API)
        }
        val before = _uiState.getAndUpdate { state ->
            state.recognizingInput()?.let { extra(state.copy(voiceInput = change(it))) } ?: state
        }
        return before.recognizingInput() != null
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    fun toggleVoiceMicMuted() {
        val state = _uiState.value
        if (!state.isVoiceSheetOpen || state.isSending || state.voicePhase.microphoneHeld) return
        val muted = !state.isVoiceMicMuted
        _uiState.value = state.copy(
            isVoiceMicMuted = muted,
            voiceInput = AssistantVoiceInput(VoiceCaptureMode.IDLE),
            voicePhase = if (muted) VoiceUiPhase.MUTED else VoiceUiPhase.STARTING,
            voiceRmsLevel = 0f,
        )
        if (muted) voiceBridge.endCapture() else resumeVoiceListeningIfActive()
    }

    fun toggleSpeakerMuted() {
        val previous = _uiState.value
        val wasSpeaking = previous.voicePhase == VoiceUiPhase.SPEAKING
        val nextMuted = !previous.isSpeakerMuted
        if (nextMuted && !stopSpeech()) return
        _uiState.update { state ->
            val nextPhase = if (nextMuted && state.voicePhase == VoiceUiPhase.SPEAKING) {
                if (state.isVoiceMicMuted) VoiceUiPhase.MUTED else VoiceUiPhase.LISTENING
            } else {
                state.voicePhase
            }
            state.copy(
                isSpeakerMuted = nextMuted,
                voicePhase = nextPhase,
                readingAloudTurnId = if (nextMuted) null else state.readingAloudTurnId,
            )
        }
        if (nextMuted && wasSpeaking && _uiState.value.isVoiceSheetOpen) {
            resumeVoiceListeningIfActive()
        }
    }

    // spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
    internal fun interruptVoiceReply(expectedPlayback: Any) {
        val state = currentScreenState() ?: return
        if (!state.isVoiceSheetOpen || state.voicePhase != VoiceUiPhase.SPEAKING ||
            playback !== expectedPlayback || playback !is Playback.Playing
        ) return
        if (!stopSpeech() || currentScreenState()?.voiceVisit != state.voiceVisit) return
        if (voiceBridge.hasMicPermission()) resumeVoiceListeningIfActive() else retireVoice()
    }

    // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
    internal fun stopVoiceConversation(visit: Long, cancelJob: () -> Unit) {
        val state = currentScreenState() ?: return
        if (!state.isVoiceSheetOpen || state.voiceVisit != visit) return
        val send = pendingSend
        if (!closeVoiceSheet(visit) || send == null || send !== pendingSend) return
        cancelSending()
        cancelJob()
    }

    fun closeVoiceSheet(visit: Long? = null, expectedEmptyVoice: AssistantUiState? = null): Boolean {
        fun AssistantUiState.current() = (visit == null || voiceVisit == visit) &&
            (expectedEmptyVoice == null || this === expectedEmptyVoice && canCloseEmptyVoiceInput)
        val before = _uiState.getAndUpdate { state ->
            if (state.current()) {
                state.copy(
                    voiceInput = null,
                    voicePhase = VoiceUiPhase.IDLE,
                    voiceRmsLevel = 0f,
                    isVoiceMicMuted = false,
                )
            } else {
                state
            }
        }
        if (!before.current()) return false
        captureAttempt++
        voiceAutoSubmitCallback = null
        voiceBridge.endCapture()
        if (before.voicePhase == VoiceUiPhase.SPEAKING) stopSpeech()
        return true
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    internal fun leaveVoiceScreen(allowHandoff: Boolean, onReplySpoken: () -> Unit): AssistantVoiceHandoff? {
        if (!_uiState.value.isVoiceSheetOpen && activeSession === transport.ownerSession.value &&
            voiceBridge.hasMicPermission()
        ) return null
        if (allowHandoff) handOffVoice(onReplySpoken)?.let { return it }
        closeVoiceSheet()
        return null
    }

    /**
     * Ends this app's voice session so Ask Alpha can continue it. A reply still being thought about or spoken is
     * still spoken here, and [onReplySpoken] runs once it has been; otherwise the session is handed over at once.
     */
    fun handOffVoice(onReplySpoken: () -> Unit): AssistantVoiceHandoff? {
        val state = _uiState.value
        if (!state.isVoiceSheetOpen || state.isVoiceMicMuted || !voiceAllowed() || !voiceBridge.hasMicPermission()) return null
        val replyPending = state.isSending || state.voicePhase == VoiceUiPhase.SPEAKING
        val queued = state.voiceMode == VoiceCaptureMode.PREPARING && voiceBridge.hasPendingCapture
        if (!replyPending && !queued && state.voiceMode != VoiceCaptureMode.LISTENING_SPEECH_API) return null
        val waiting = state.copy(voiceInput = null, voicePhase = VoiceUiPhase.IDLE, voiceRmsLevel = 0f, isVoiceMicMuted = false)
        if (currentScreenState() !== state || !_uiState.compareAndSet(state, waiting)) return null
        handedOffReply = if (replyPending) onReplySpoken else null
        if (!replyPending) voiceAutoSubmitCallback = null
        val session = activeSession
        val attempt = ++captureAttempt
        val heard = state.voiceTranscript.trim()
        val finalWords = if (replyPending) {
            voiceBridge.endCapture()
            null
        } else {
            // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
            voiceBridge.finishForHandoff { recognized ->
                if (captureAttempt != attempt) return@finishForHandoff
                captureAttempt++
                val words = recognized?.trim()?.takeIf { it.isNotEmpty() } ?: heard
                if (words.isEmpty() || session == null || session !== activeSession ||
                    !waiting.canStartEmptyThread || waiting.isAttachSheetOpen ||
                    !voiceAllowed() || !voiceBridge.hasMicPermission() || currentScreenState() !== waiting
                ) return@finishForHandoff
                _uiState.compareAndSet(
                    waiting,
                    waiting.copy(composerText = words, unclaimedVoiceDraft = true, recoveredBlank = waiting.threads.isEmpty()),
                )
            }
        }
        return AssistantVoiceHandoff(heard, replyPending, finalWords)
    }

    /** The owner came back before a handed-off reply was spoken: it is still spoken here, and nothing is handed over. */
    fun keepHandedOffReply() {
        if (handedOffReply == null) return
        handedOffReply = null
        _uiState.update { state ->
            state.copy(
                voiceInput = AssistantVoiceInput(VoiceCaptureMode.IDLE),
                voicePhase = if (state.isSending) VoiceUiPhase.THINKING else VoiceUiPhase.SPEAKING,
            )
        }
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    internal fun retireVoice(cancelJob: () -> Unit = {}) {
        if (activeSend?.talk == true && _uiState.value.isSending) {
            retireSending(null)
            cancelJob()
        }
        handedOffReply = null
        closeVoiceSheet()
        _uiState.update { it.copy(voiceVisit = it.voiceVisit + 1, readingAloudTurnId = null) }
        stopSpeech()
    }

    private fun settleVoiceReply() {
        if (!voiceAllowed()) {
            retireVoice()
            return
        }
        val handedOff = handedOffReply
        handedOffReply = null
        if (handedOff != null) {
            voiceAutoSubmitCallback = null
            handedOff()
        } else {
            resumeVoiceListeningIfActive()
        }
    }

    fun updateVoiceTranscript(
        visit: Long, transcript: String, expectedManualVoice: AssistantUiState? = null, ownerVisit: Any? = null,
    ): Boolean {
        fun AssistantUiState.acceptsTranscript() = voiceVisit == visit && voiceInput != null &&
            (expectedManualVoice == null || this === expectedManualVoice && canFillVoicePrompt)
        val before = _uiState.getAndUpdate { state ->
            val input = state.voiceInput
            if (input == null || !state.acceptsTranscript()) state else state.copy(
                voiceInput = input.copy(
                    transcript = transcript,
                    inputVisit = inputVisit(input.transcript, input.inputVisit, transcript, ownerVisit),
                ),
            )
        }
        return before.acceptsTranscript()
    }

    suspend fun submitVoiceTranscript(visit: Long, transcript: String) {
        val state = _uiState.value
        if (state.voiceVisit == visit && state.isVoiceSheetOpen) submitPrompt(explicitPrompt = transcript)
    }

    fun setRuntimeSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isRuntimeSheetOpen = open, selectedTurnId = null) }
    }

    fun requestOpenThreads() {
        _uiState.update {
            it.copy(
                isAttachSheetOpen = false,
                isRuntimeSheetOpen = false,
                selectedTurnId = null,
                openThreadsRequestNonce = it.openThreadsRequestNonce + 1L,
            )
        }
    }

    fun consumeOpenThreadsRequest(nonce: Long) {
        if (nonce <= 0L) return
        _uiState.update {
            if (it.openThreadsRequestNonce == nonce) it.copy(openThreadsRequestNonce = 0L) else it
        }
    }

    private fun AssistantUiState.stopSending() = copy(
        isSending = false,
        voiceInput = voiceInput?.copy(mode = VoiceCaptureMode.STOPPED),
        voicePhase = if (isVoiceSheetOpen) VoiceUiPhase.MUTED else VoiceUiPhase.IDLE,
        isVoiceMicMuted = isVoiceSheetOpen,
        voiceRmsLevel = 0f,
    )

    fun cancelSending() = retireSending("Couldn’t confirm the reply stopped. Check this chat later.")

    private fun retireSending(message: String?) {
        if (!_uiState.value.isSending) return
        activeSend = null
        handedOffReply = null
        transport.retireChatTurn()
        _uiState.update { state ->
            if (!state.isSending) state else state.stopSending().copy(lastError = message)
        }
    }

    // spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again"
    fun retryLastPrompt() {
        val state = currentScreenState()?.takeIf { it.canChangeThread } ?: return
        val failed = state.failedTurn ?: return
        _uiState.compareAndSet(
            state,
            state.copy(
                composerText = failed.text,
                composerVisit = null,
                attachedScreenshots = failed.attachments,
                replyingToTurn = state.failedQuote,
                recalledTurnId = failed.id,
                failedTurnId = null,
                failedQuote = null,
                lastError = null,
            ),
        )
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    internal fun questionAvailable(name: String): Boolean =
        activeSession?.let { questions.available(it, name) } == true

    internal suspend fun answerQuestion(shown: AssistantUiState, turn: AssistantTurn, name: String, index: Int) {
        val session = activeSession ?: return
        if (currentScreenState() !== shown || !shown.canAnswer(turn) || noticeRead.value != null ||
            waitingForShare || handedOffReply != null || playback !== Playback.Idle ||
            transport.connectionState.value.mode != TransportMode.BINDER_LIVE
        ) return
        val question = turn.replyContent().choices.singleOrNull { it.name == name } ?: return
        val option = question.options.getOrNull(index) ?: return
        questions.take(session, name) ?: return
        submitPrompt(explicitPrompt = option.value)
    }

    suspend fun submitPrompt(
        explicitPrompt: String? = null,
        fromVoice: Boolean = false,
        ownerVisit: () -> Any? = { null },
    ) {
        val currentState = currentScreenState() ?: return
        if (currentState.isSending || currentState.attachmentRead != null) return
        val sendingPersistence = persistence
        val sendingSession = activeSession
        if (sendingSession !== transport.ownerSession.value) return
        val pendingScreenshots = if (explicitPrompt == null) currentState.attachedScreenshots else emptyList()
        val rawPrompt = (explicitPrompt ?: currentState.composerText).trim()
        if (rawPrompt.isEmpty() && pendingScreenshots.isEmpty()) return
        // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
        val keepVoiceOpen = fromVoice && currentState.isVoiceSheetOpen && !currentState.isVoiceMicMuted
        if (keepVoiceOpen && !voiceAllowed()) return retireVoice()
        if (currentState.voicePhase == VoiceUiPhase.SPEAKING || handedOffReply != null) {
            if (!stopSpeech() || !currentEditor(currentState)) return
            handedOffReply = null
        }
        retireReadReply()
        val startedReadVisit = readVisit
        val send = Send(keepVoiceOpen)
        activeSend = send
        fun isCurrent() = activeSend === send && persistence === sendingPersistence &&
            transport.ownerSession.value === sendingSession
        fun acceptsReply(): Boolean {
            if (!isCurrent()) return false
            if (!send.talk || voiceAllowed()) return true
            retireVoice()
            return false
        }
        val prompt = rawPrompt.ifEmpty {
            AssistantScreenshotCodec.defaultPromptForAttachments(pendingScreenshots)
        }
        val activeQuote = if (explicitPrompt == null) {
            currentState.replyingToTurn?.let { turn ->
                val raw = if (turn.author == TurnAuthor.ASSISTANT) {
                    AssistantRichTextParser.toPlainText(turn.text)
                        .ifBlank { AssistantRichTextParser.toSpokenText(turn.text) }
                } else {
                    turn.text
                }
                raw.trim().takeIf { it.isNotEmpty() }
            }
        } else {
            null
        }
        val editingTurn = if (explicitPrompt == null) currentState.editingTurn else null
        val quotedPrompt = if (!activeQuote.isNullOrBlank()) {
            "Quoting: \"${activeQuote.takeWholeCharacters(280)}\"\n\n$prompt"
        } else {
            prompt
        }

        stopReadAloud()
        captureAttempt++
        voiceBridge.endCapture()
        val existingThread = currentState.activeThread
        val editIndex = editingTurn?.let { edit -> currentState.visibleTurns.indexOfFirst { it.id == edit.id } } ?: -1
        if (editingTurn != null && editIndex < 0) return
        val forkNotice = editIndex >= 0 && currentState.noticePage != null
        val currentThread = if (existingThread != null && !forkNotice) {
            existingThread
        } else {
            advanceClock()
            val createdId = "thread-${UUID.randomUUID()}"
            val created = AssistantThread(
                id = createdId,
                title = prompt.takeWholeCharacters(32),
                updatedLabel = "Now",
                turns = emptyList(),
                originalThreadId = existingThread?.id,
                updatedEpochSec = epochClock,
            )
            persistence.saveThreadHeader(created, epochClock)
            persistence.selectedThreadId = createdId
            transport.retireChatTurn()
            _uiState.update { state ->
                state.copy(
                    threads = listOf(created) + state.threads,
                    activeThreadId = createdId,
                    noticePage = null,
                )
            }
            created
        }

        val threadId = currentThread.id
        val recalled = currentThread.turns.lastOrNull()?.takeIf {
            explicitPrompt == null && editingTurn == null && it.id == currentState.recalledTurnId &&
                it.author == TurnAuthor.USER && it.text == prompt && it.quotedText == activeQuote &&
                it.attachments == pendingScreenshots
        }
        val baseTurns = when {
            forkNotice -> currentState.visibleTurns.take(editIndex).map { it.forked() }
            editIndex >= 0 -> currentThread.turns.take(editIndex).map {
                it.copy(clientMessageId = null, calendarOrigin = null, serverMessageId = null)
            }
            recalled != null -> currentThread.turns.dropLast(1)
            else -> currentThread.turns
        }
        val route = if (editIndex >= 0 || currentState.conversationRoute is ConversationRoute.New) {
            ConversationRoute.New(earlierTurns(baseTurns))
        } else {
            currentState.conversationRoute
        }
        val residentId = (route as? ConversationRoute.Existing)?.id
        if (!keepVoiceOpen) voiceAutoSubmitCallback = null
        val userSeq = baseTurns.size
        val assistantSeq = userSeq + 1
        val updatedTitle = if (baseTurns.isEmpty()) prompt.takeWholeCharacters(32) else currentThread.title
        val durable = sendingPersistence as? SqliteAssistantPersistence
        val request = if (durable != null && sendingSession != null) UUID.randomUUID().toString() else null
        val userTurn = recalled?.copy(clientMessageId = request) ?: AssistantTurn(
            id = "u-${UUID.randomUUID()}",
            author = TurnAuthor.USER,
            text = prompt,
            timestampLabel = "Now",
            attachments = pendingScreenshots,
            quotedText = activeQuote,
            clientMessageId = request,
        )
        val nextTurns = baseTurns + userTurn
        if (recalled != null) {
            if (request != null) persistence.appendTurn(threadId, userTurn, userSeq)
        } else {
            advanceClock()
            persistence.saveThreadHeader(
                currentThread.copy(title = updatedTitle, updatedLabel = "Now", conversationId = residentId),
                epochClock,
            )
            if (editIndex >= 0) {
                persistence.replaceThreadTurns(threadId, nextTurns)
            } else {
                persistence.appendTurn(threadId, userTurn, userSeq)
            }
        }

        _uiState.update { state ->
            val updatedThreads = state.threads.map { thread ->
                if (thread.id == threadId) {
                    thread.copy(
                        title = updatedTitle,
                        updatedLabel = "Now",
                        turns = nextTurns,
                        conversationId = residentId,
                        updatedEpochSec = epochClock,
                    )
                } else {
                    thread
                }
            }
            state.copy(
                threads = updatedThreads,
                composerText = if (explicitPrompt == null) "" else state.composerText,
                composerVisit = if (explicitPrompt == null) null else state.composerVisit,
                unclaimedVoiceDraft = explicitPrompt != null && state.unclaimedVoiceDraft,
                attachedScreenshots = if (explicitPrompt == null) {
                    emptyList()
                } else {
                    state.attachedScreenshots
                },
                attachmentNotice = null,
                replyingToTurn = if (explicitPrompt == null) null else state.replyingToTurn,
                editingTurn = if (explicitPrompt == null) null else state.editingTurn,
                selectedTurnId = null,
                isSending = true,
                voiceInput = if (keepVoiceOpen) AssistantVoiceInput(VoiceCaptureMode.IDLE, "") else null,
                voicePhase = if (keepVoiceOpen) VoiceUiPhase.THINKING else VoiceUiPhase.IDLE,
                isVoiceMicMuted = false,
                voiceRmsLevel = 0f,
                lastError = null,
                failedTurnId = null,
                failedQuote = null,
                recalledTurnId = null,
            )
        }

        val reply = try {
            transport.sendAssistantPromptFor(
                session = sendingSession,
                route = route,
                prompt = quotedPrompt,
                threadId = threadId,
                images = pendingScreenshots.map { it.toWireImage() },
                calendarRequest = { conversation ->
                    if (isCurrent() && sendingSession != null) runCatching {
                        durable?.storedRequest(sendingSession, threadId, conversation, userTurn)?.let {
                            CalendarSubmission(it, currentState.directInput(ownerVisit(), explicitPrompt, fromVoice))
                        }
                    }.getOrNull() else null
                },
                admitDestination = admit@{ id ->
                    if (!isCurrent()) return@admit false
                    val state = _uiState.value
                    val thread = state.activeThread?.takeIf { it.id == threadId } ?: return@admit false
                    if (thread.conversationId == id) return@admit true
                    if (thread.conversationId != null || id == null) return@admit false
                    val pinned = thread.copy(conversationId = id)
                    sendingPersistence.saveThreadHeader(pinned, epochClock)
                    _uiState.update { current ->
                        current.copy(threads = current.threads.map { if (it.id == threadId) pinned else it })
                    }
                    isCurrent()
                },
            )
        } catch (e: CancellationException) {
            if (acceptsReply()) cancelSending()
            throw e
        } catch (t: Throwable) {
            if (!acceptsReply()) return
            val failure = t as? AssistantSendFailure
            val problem = failure?.problem ?: AssistantSendProblem.UNKNOWN
            val interrupted = failure?.receipts?.takeIf { it.isNotEmpty() || problem == AssistantSendProblem.APPLIED }?.let {
                AssistantTurn(
                    id = "a-${UUID.randomUUID()}",
                    author = TurnAuthor.ASSISTANT,
                    text = problem.explanation,
                    timestampLabel = "Now",
                    receipts = it,
                )
            }
            if (interrupted != null) {
                runCatching { sendingPersistence.appendTurn(threadId, interrupted, assistantSeq) }
                if (!isCurrent()) return
            }
            val refusedHistory = route is ConversationRoute.New && route.earlierTurns.isNotBlank() &&
                (problem == AssistantSendProblem.REFUSED || problem == AssistantSendProblem.BUSY)
            if (refusedHistory) _uiState.value.threads.firstOrNull { it.id == threadId }?.let { pinned ->
                val unpinned = pinned.copy(conversationId = null)
                runCatching { sendingPersistence.saveThreadHeader(unpinned, epochClock) }
                _uiState.update { state -> state.copy(threads = state.threads.map { if (it.id == threadId) unpinned else it }) }
            }
            val review = interrupted == null && problem.canReview
            _uiState.update { state ->
                state.stopSending().copy(
                    threads = if (interrupted == null) state.threads else state.threads.map { thread ->
                        if (thread.id == threadId) thread.copy(turns = thread.turns + interrupted) else thread
                    },
                    lastError = problem.explanation.takeIf { interrupted == null },
                    failedTurnId = userTurn.id.takeIf { review },
                    failedQuote = currentState.replyingToTurn.takeIf { review && explicitPrompt == null },
                )
            }
            handedOffReply = null
            return
        }

        if (!acceptsReply()) {
            reply.reviewedRead?.complete(null)
            return
        }
        advanceClock()
        val origin = reply.calendarOrigin?.takeIf {
            sendingSession != null && it.matches(sendingSession) && it.requestId == request &&
                it.conversationId == reply.conversationId && it.conversationId == _uiState.value.activeThread?.conversationId
        }
        val assistantTurn = AssistantTurn(
            id = "a-${UUID.randomUUID()}",
            author = TurnAuthor.ASSISTANT,
            text = reply.text,
            timestampLabel = "Now",
            receipts = reply.receipts,
            calendarOrigin = origin,
            serverMessageId = reply.messageId.takeIf { origin != null },
        )
        persistence.saveThreadHeader(
            currentThread.copy(title = updatedTitle, updatedLabel = "Now", conversationId = reply.conversationId ?: residentId),
            epochClock,
        )
        persistence.appendTurn(threadId, assistantTurn, assistantSeq)

        val voiceStillHere = _uiState.value.isVoiceSheetOpen || handedOffReply != null
        val spokenReply = if (keepVoiceOpen && voiceStillHere && !_uiState.value.isSpeakerMuted) {
            assistantTurn.replyContent().spokenText
        } else ""
        val shouldSpeakVoiceReply = spokenReply.isNotBlank()
        _uiState.update { state ->
            val updatedThreads = state.threads.map { thread ->
                if (thread.id == threadId) {
                    thread.copy(
                        updatedLabel = "Now",
                        turns = thread.turns + assistantTurn,
                        conversationId = reply.conversationId ?: residentId,
                        updatedEpochSec = epochClock,
                    )
                } else {
                    thread
                }
            }
            state.copy(
                threads = updatedThreads,
                confirmedRequest = origin?.requestId,
                isSending = false,
                voicePhase = when {
                    !state.isVoiceSheetOpen -> VoiceUiPhase.IDLE
                    shouldSpeakVoiceReply -> VoiceUiPhase.SPEAKING
                    state.isVoiceMicMuted -> VoiceUiPhase.MUTED
                    else -> VoiceUiPhase.LISTENING
                },
                lastError = null,
                failedTurnId = null,
                failedQuote = null,
                recalledTurnId = null,
            )
        }

        // The reviewed answer may arrive while the first reply is still playing.
        var replyTail = assistantTurn.id
        if (shouldSpeakVoiceReply) {
            speak(spokenReply) {
                val current = _uiState.value
                if (isCurrent() && current.voiceVisit == currentState.voiceVisit &&
                    current.activeThread?.turns?.lastOrNull()?.id == replyTail &&
                    (current.voicePhase == VoiceUiPhase.SPEAKING || handedOffReply != null)
                ) settleVoiceReply()
            }
        } else if (keepVoiceOpen && voiceStillHere) {
            settleVoiceReply()
        }

        val answer = reply.reviewedRead ?: return
        val editor = uiState.value
        fun currentRead(): AssistantThread? {
            if (!isCurrent() || sendingSession == null || startedReadVisit !== readVisit ||
                !currentEditor(editor) || reply.conversationId.isNullOrBlank()) return null
            val now = uiState.value
            return now.activeThread?.takeIf { thread ->
                now.noticePage == null && !now.isSending && thread.id == threadId &&
                    thread.conversationId == reply.conversationId && thread.turns.lastOrNull()?.id == assistantTurn.id
            }
        }
        waitingForRead = answer
        try {
            if (currentRead() == null) return
            val text = kotlinx.coroutines.withTimeoutOrNull(15 * 60_000L) { answer.await() }
                ?.takeIf { it.isNotBlank() } ?: return
            val thread = currentRead() ?: return
            val followUp = AssistantTurn(
                id = "a-${UUID.randomUUID()}", author = TurnAuthor.ASSISTANT, text = text, timestampLabel = "Now",
            )
            persistence.appendTurn(threadId, followUp, thread.turns.size)
            if (currentRead() == null) return
            replyTail = followUp.id
            _uiState.update { state ->
                state.copy(threads = state.threads.map { if (it === thread) it.copy(turns = it.turns + followUp) else it })
            }
        } finally {
            if (waitingForRead === answer) waitingForRead = null
            answer.complete(null)
        }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    internal suspend fun receiveCalendar(
        session: ResidentSession,
        current: () -> Boolean,
        pull: suspend (CalendarOrigin, () -> Boolean, suspend (CalendarCompletion) -> Boolean) -> Unit,
    ) {
        val saved = persistence as? SqliteAssistantPersistence ?: return
        val initial = currentScreenState()?.activeThread ?: return
        fun live(): Boolean {
            val state = currentScreenState() ?: return false
            return noticeRead.value == null && current() && activeSession === session && persistence === saved && state.canReceiveCalendar &&
                state.activeThreadId == initial.id && state.activeThread?.conversationId == initial.conversationId && incomingShare == null
        }
        if (!live()) return
        val origins = initial.turns.indices.reversed().asSequence().mapNotNull { i ->
            val answer = initial.turns[i]
            val user = initial.turns.getOrNull(i - 1)
            answer.calendarOrigin?.takeIf {
                it.matches(session) && it.conversationId == initial.conversationId &&
                    answer.author == TurnAuthor.ASSISTANT && answer.serverMessageId != null &&
                    user?.author == TurnAuthor.USER && user.clientMessageId == it.requestId
            }
        }.take(12)
        for (origin in origins) {
            if (!live()) return
            pull(origin, ::live) save@{ result ->
                if (!live() || result.origin != origin) return@save false
                val state = uiState.value
                val thread = state.activeThread ?: return@save false
                val index = thread.turns.indexOfFirst { it.calendarOrigin == origin }
                if (index < 1 || thread.turns[index].serverMessageId == result.messageId) return@save false
                val turn = AssistantTurn(
                    id = "calendar-${result.messageId}", author = TurnAuthor.ASSISTANT, text = result.text,
                    timestampLabel = "Now", serverMessageId = result.messageId,
                )
                fun unchanged() = live() && uiState.value.activeThread === thread
                if (!saved.commitCalendar(session, thread, index, turn, ::unchanged) || !unchanged()) return@save false
                if (thread.turns.getOrNull(index + 1)?.id != turn.id) {
                    val turns = thread.turns.toMutableList().apply { add(index + 1, turn) }
                    _uiState.update { it.copy(threads = it.threads.map { old -> if (old === thread) old.copy(turns = turns) else old }) }
                }
                true
            }
        }
    }

    private fun earlierTurns(turns: List<AssistantTurn>): String {
        val lines = ArrayDeque<String>()
        var remaining = 12_000
        for (turn in turns.asReversed()) {
            val author = if (turn.author == TurnAuthor.USER) "User" else "Alpha"
            val text = if (turn.author == TurnAuthor.USER) turn.text else AssistantRichTextParser.toPlainText(turn.text)
            if (text.isBlank()) continue
            val line = author + ": " + text.trim().takeWholeCharacters(2_000)
            if (line.length > remaining) break
            lines.addFirst(line)
            remaining -= line.length + 1
        }
        return lines.joinToString("\n")
    }

    private fun startVoiceListeningInternal(visit: Long, onAutoSubmitFinal: ((Long, String) -> Unit)?) {
        if (!voiceAllowed() || playback !== Playback.Idle) {
            retireVoice()
            return
        }
        val attempt = ++captureAttempt
        fun admitted(): Boolean {
            if (attempt != captureAttempt) return false
            if (voiceAllowed()) return true
            retireVoice()
            return false
        }
        var audioEnded = false
        fun markListening(partial: String? = null) {
            if (audioEnded || !admitted()) return
            changeRecognizingInput(
                visit,
                { it.copy(mode = VoiceCaptureMode.LISTENING_SPEECH_API, transcript = partial ?: it.transcript) },
                { it.copy(voicePhase = VoiceUiPhase.LISTENING) },
            )
        }
        val mode = voiceBridge.beginCaptureWithLevel(
            onReady = { markListening() },
            onAudioEnded = ended@{
                if (audioEnded || !admitted()) return@ended
                audioEnded = true
                changeRecognizingInput(
                    visit,
                    { it.copy(mode = VoiceCaptureMode.LISTENING_SPEECH_API) },
                    { it.copy(voicePhase = VoiceUiPhase.TRANSCRIBING, voiceRmsLevel = 0f) },
                )
            },
            onPartial = { markListening(it) },
            onFinal = received@{ finalText ->
                if (!admitted()) return@received
                if (!voiceBridge.hasMicPermission()) {
                    retireVoice()
                    return@received
                }
                val accepted = changeRecognizingInput(
                    visit,
                    { it.copy(mode = VoiceCaptureMode.IDLE, transcript = finalText) },
                    { state ->
                        state.copy(
                            voicePhase = if (state.isVoiceSheetOpen) VoiceUiPhase.TRANSCRIBING else VoiceUiPhase.IDLE,
                            voiceRmsLevel = 0f,
                        )
                    },
                )
                if (accepted) {
                    onAutoSubmitFinal?.invoke(visit, finalText)
                }
            },
            onEnded = ended@{
                if (!admitted()) return@ended
                changeRecognizingInput(
                    visit,
                    { it.copy(mode = VoiceCaptureMode.MANUAL_FALLBACK) },
                    { state ->
                        state.copy(
                            voicePhase = if (state.isSending) VoiceUiPhase.THINKING else VoiceUiPhase.MUTED,
                            isVoiceMicMuted = !state.isSending,
                            voiceRmsLevel = 0f,
                        )
                    },
                )
            },
            onRmsLevel = { level ->
                _uiState.update { state ->
                    if (attempt != captureAttempt || state.voiceVisit != visit || state.isVoiceMicMuted || state.isSending ||
                        state.voiceMode != VoiceCaptureMode.LISTENING_SPEECH_API || audioEnded
                    ) {
                        state
                    } else {
                        state.copy(voiceRmsLevel = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f)
                    }
                }
            },
        )
        if (attempt != captureAttempt || mode == VoiceCaptureMode.PREPARING) return
        val listening = mode == VoiceCaptureMode.LISTENING_SPEECH_API
        _uiState.update { state ->
            val input = state.voiceInput
            if (state.voiceVisit == visit && input?.mode == VoiceCaptureMode.PREPARING) {
                state.copy(
                    voiceInput = input.copy(mode = mode),
                    voicePhase = if (listening) VoiceUiPhase.LISTENING else VoiceUiPhase.MUTED,
                    isVoiceMicMuted = !listening,
                )
            } else {
                state
            }
        }
    }

    private fun resumeVoiceListeningIfActive() {
        val state = currentScreenState() ?: return
        if (!state.isVoiceSheetOpen || state.isSending || playback !== Playback.Idle) return
        if (state.isVoiceMicMuted) {
            _uiState.update { it.copy(voicePhase = VoiceUiPhase.MUTED) }
            return
        }
        val visit = state.voiceVisit
        _uiState.update { current ->
            if (current.voiceVisit == visit && current.voiceInput != null) {
                current.copy(
                    voiceInput = AssistantVoiceInput(VoiceCaptureMode.PREPARING),
                    voicePhase = VoiceUiPhase.STARTING,
                    voiceRmsLevel = 0f,
                )
            } else {
                current
            }
        }
        startVoiceListeningInternal(visit, voiceAutoSubmitCallback)
    }

    fun release() {
        transport.retireChatTurn()
        released = true
        activeSend = null
        retireWaitingDraft()
        _uiState.update { AssistantUiState(editorVisit = it.editorVisit + 1, voiceVisit = it.voiceVisit + 1) }
        voiceAutoSubmitCallback = null
        handedOffReply = null
        playback = Playback.Idle
        voiceBridge.release()
        speechOutput.release()
    }

    fun currentModelLabel(): String {
        return transport.connectionState.value.modelLabel.ifBlank { AlphaBinderContract.DEFAULT_LOCAL_MODEL }
    }
}

object AssistantContextBuilder {
    fun fromState(state: AssistantUiState): ForegroundContextSnapshot {
        val thread = state.activeThread
        val shown = state.visibleTurns.size
        val screen = if (state.isVoiceSheetOpen) "voice" else if (thread != null) "chat" else "home"
        return if (thread != null) {
            ForegroundContextSnapshot(
                view = "assistant",
                route = "/assistant/thread/${thread.id}",
                screen = screen,
                focusedEntityId = thread.id,
                summary = "Active conversation ($shown turns)",
                sensitive = false,
                metadata = mapOf(
                    "turnCount" to shown.toString(),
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
    private const val ID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    private val notice = Regex("alpha://assistant/thread/($ID)(?:[?]messageId=($ID))?")

    // spec/app/assistant/chats.md, "A hit opens its conversation around its message, and another conversation only while the turn and the composer are free"
    internal suspend fun awaitNoticeComposer(store: AssistantStore, verified: VerifiedAgentOpen) {
        if (verified.claimId != null || verified.ticket != 0 || verified.nonce != null || verified.payload != null) return
        val conversation = notice.matchEntire(verified.uri)?.groupValues?.get(1) ?: return
        store.uiState.first { it.canOpenNotice(conversation) }
    }

    // spec/app/assistant/chats.md, "A hit opens its conversation around its message, and another conversation only while the turn and the composer are free"
    internal suspend fun open(
        store: AssistantStore,
        verified: VerifiedAgentOpen,
        broker: BinderBrokerProbe,
        session: ResidentSession,
        current: () -> Boolean,
    ): Boolean {
        fun live() = broker.ownerSession.value === session && current()
        if (!live()) return false
        val match = notice.matchEntire(verified.uri) ?: return apply(store, verified)
        val (conversation, message) = match.destructured
        if (verified.payload != null || !load(store, conversation, message, broker, session, current)) return false
        verified.reply(true, """{"view":"assistant"}""", null)
        return true
    }

    // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
    internal suspend fun page(
        store: AssistantStore,
        edge: String,
        broker: BinderBrokerProbe,
        session: ResidentSession,
        current: () -> Boolean,
    ): Boolean {
        val state = store.currentScreenState() ?: return false
        val window = state.noticePage ?: return false
        if (edge != window.earlier && edge != window.later) return false
        val conversation = state.activeThread?.conversationId ?: return false
        return load(store, conversation, edge, broker, session, current)
    }

    private suspend fun load(
        store: AssistantStore,
        conversation: String,
        message: String,
        broker: BinderBrokerProbe,
        session: ResidentSession,
        current: () -> Boolean,
    ): Boolean {
        val expected = store.currentScreenState() ?: return false
        fun same() = broker.ownerSession.value === session && store.uiState.value === expected
        if (!same() || !current() || !expected.canOpenNotice(conversation)) return false
        val ticket = Any()
        store.noticeRead.value = ticket
        fun live() = store.noticeRead.value === ticket && same()
        return try {
            val loaded = withContext(Dispatchers.Default) {
                readPage(broker.forSession(session), conversation, message, expected, ::live)
            } ?: return false
            live() && current() && store.showNotice(expected, loaded.thread, loaded.window)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            store.noticeRead.compareAndSet(ticket, null)
        }
    }

    // spec/app/assistant/reply.md, "Read again from history, a reply the owner stopped here before any text settled keeps no bubble, any other stopped or dropped one only says it did not finish, and text that settled before a Stop stays"
    private fun historyReply(item: JSONObject, text: String): String? {
        val kind = if (item.isNull("failureKind")) null else item.opt("failureKind") as? String ?: return null
        val cause = if (item.isNull("abortCause")) null else item.opt("abortCause") as? String ?: return null
        if (kind == "aborted") {
            val notice = "Reply stopped before finishing."
            return if ((cause == "runtime" || cause == "restart") && text.isNotBlank()) "$text\n\n$notice" else notice
        }
        if (!cause.isNullOrBlank()) return null
        val problem = AssistantReplyEnvelope(item).problem
        if (problem == AssistantSendProblem.ACCOUNT || problem == AssistantSendProblem.APPLIED) return problem.explanation
        if (kind.isNullOrBlank()) return problem?.explanation ?: text
        return when (kind) {
            "limit_reached", "rate_limited" -> "Too many requests right now. Wait a moment and try again."
            "insufficient_credits" -> "Cloud access is unavailable. Check your account in Alpha Settings."
            "credential_invalid" -> "Sign in to Alpha again."
            "no_provider" -> "Choose an AI provider in Alpha Settings."
            "timeout" -> "Alpha timed out waiting for a reply."
            "missing_capability" -> "The current AI engine does not support this request."
            "provider_issue" -> "The AI provider could not reply."
            else -> "Alpha could not finish this reply."
        }
    }

    private class Loaded(val thread: AssistantThread, val window: AssistantNoticePage)
    private val cursor = Regex("[A-Za-z0-9_-]{1,128}")
    private const val RADIUS = 100

    private fun decodeTurns(rows: org.json.JSONArray, thread: String): List<AssistantTurn>? {
        if (rows.length() > 2 * RADIUS + 1) return null
        val seen = HashSet<String>()
        return (0 until rows.length()).map { index ->
            val item = rows.getJSONObject(index)
            val id = item.opt("id") as? String ?: return null
            if (id.isBlank() || !seen.add(id)) return null
            val author = when (item.opt("role")) {
                "user" -> TurnAuthor.USER
                "assistant" -> TurnAuthor.ASSISTANT
                else -> return null
            }
            val text = item.opt("text") as? String ?: return null
            val shown = if (author == TurnAuthor.USER) text else historyReply(item, text) ?: return null
            AssistantTurn("resident-$thread-$id", author, shown, "")
        }
    }

    private suspend fun readPage(
        broker: BinderBrokerProbe,
        conversation: String,
        message: String,
        expected: AssistantUiState,
        current: () -> Boolean,
    ): Loaded? {
        suspend fun get(path: String): JSONObject? {
            if (!current()) return null
            val frame = BrokerRequestFrame(UUID.randomUUID().toString(), "GET", path)
            val result = broker.request(frame)?.takeIf { it.isSuccess } ?: return null
            return JSONObject(result.bodyJson)
        }
        val path = AlphaBinderContract.PATH_CONVERSATIONS
        val list = get(path)?.getJSONArray("conversations") ?: return null
        val chat = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.singleOrNull {
            it.opt("id") == conversation
        } ?: return null
        val address = "$path/$conversation/messages"
        val body = get(if (message.isEmpty()) address else "$address?around=$message") ?: return null
        val rows = body.getJSONArray("messages")
        val thread = "thread-${UUID.randomUUID()}"
        val turns = decodeTurns(rows, thread) ?: return null
        val anchor = if (message.isEmpty()) turns.lastIndex else turns.indexOfFirst { it.id == "resident-$thread-$message" }
        if (message.isNotEmpty() && anchor < 0) return null

        suspend fun probe(query: String) = try {
            get("$address?$query")?.optJSONArray("messages")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        fun outside(id: String?) = !id.isNullOrBlank() && turns.none { it.id == "resident-$thread-$id" }
        val first = rows.optJSONObject(0)
        val earlier = (first?.opt("id") as? String)?.takeIf { id ->
            if (!cursor.matches(id) || id == message) return@takeIf false
            val confirmed = body.opt("hasEarlier") as? Boolean
            if (confirmed != null) return@takeIf confirmed
            if (message.isEmpty()) return@takeIf body.opt("hasMore") == true
            val at = first.opt("timestamp")
            if (anchor < RADIUS || (at !is Int && at !is Long) || (at as Number).toLong() !in 0..9_999_999_999_999_999L) return@takeIf false
            val edge = probe("before=$at&beforeId=$id&limit=1")
            val prior = edge?.optJSONObject(0)?.opt("id") as? String
            edge?.length() == 1 && outside(prior)
        }
        var latestKnown = message.isEmpty() || turns.lastIndex - anchor < RADIUS
        val later = (rows.optJSONObject(turns.lastIndex)?.opt("id") as? String)?.takeIf { id ->
            if (!cursor.matches(id) || id == message) return@takeIf false
            val confirmed = body.opt("hasLater") as? Boolean
            if (confirmed != null) {
                latestKnown = !confirmed
                return@takeIf confirmed
            }
            if (latestKnown) return@takeIf false
            val edge = probe("around=$id") ?: return@takeIf false
            val pivot = (0 until edge.length()).singleOrNull { edge.optJSONObject(it)?.opt("id") == id }
            latestKnown = pivot == edge.length() - 1
            pivot != null && outside(edge.optJSONObject(pivot + 1)?.opt("id") as? String)
        }
        val known = expected.threads.singleOrNull { it.conversationId == conversation }
        val saved = if (known == null && !latestKnown) {
            decodeTurns(get(address)?.getJSONArray("messages") ?: return null, thread) ?: return null
        } else turns
        val title = (chat.opt("title") as? String)?.trim().orEmpty().ifBlank { "Ask Alpha" }
        val header = known ?: AssistantThread(thread, title.takeWholeCharacters(80), "", saved, conversation)
        val prior = expected.noticePage?.takeIf { later != null && known?.id == expected.activeThreadId }
        return Loaded(header, AssistantNoticePage(turns, anchor, prior?.localSize ?: header.turns.size, earlier, later))
    }

    fun apply(store: AssistantStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "assistant") ||
            "messageId" in target.queryParams || target.payloadString("messageId") != null
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val first = target.firstSegment()?.lowercase(Locale.ROOT)
        val wantsChats = first == "chats" || first == "history" ||
            target.queryOrPayload("chats")?.equals("true", ignoreCase = true) == true
        val explicitThreadId = when {
            first == "thread" -> target.secondSegment()
            else -> target.queryOrPayload("threadId", "id")
        }
        val prompt = target.queryOrPayload("prompt", "draft", "text")
        if ((wantsChats || first == "new" || !explicitThreadId.isNullOrBlank() || !prompt.isNullOrBlank()) &&
            !store.uiState.value.canChangeThread
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        when {
            wantsChats -> store.requestOpenThreads()
            first == "new" -> store.startNewThread()
            !explicitThreadId.isNullOrBlank() -> {
                val thread = store.uiState.value.threads.singleOrNull {
                    it.id == explicitThreadId || it.conversationId == explicitThreadId
                }
                if (thread == null) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                store.selectThread(thread.id)
            }
        }
        if (!prompt.isNullOrBlank()) {
            store.applySharedDraft(prompt)
        }
        val receipt = if (wantsChats) """{"view":"assistant","chats":true}""" else """{"view":"assistant"}"""
        verified.reply(true, receipt, null)
        return true
    }
}
