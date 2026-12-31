package ai.alphacompute.os.overlay

import ai.alphacompute.ipc.AlphaAppAsk
import ai.alphacompute.ipc.AlphaClipboard
import ai.alphacompute.ipc.AlphaVoiceContinuation
import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.ReviewedEmailTurn
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.NativeVoiceAccess
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import android.os.SystemClock
import android.Manifest
import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import androidx.lifecycle.lifecycleScope
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import ai.alphacompute.os.overlay.ipc.AlphaOverlayAgentClient
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetReducer.Submission
import ai.alphacompute.os.overlay.model.AssistSheetReducer.SubmissionOrigin
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.OverlayRichTextParser
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.model.OwnerComposerVisit
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import ai.alphacompute.os.overlay.model.SeeScreenPreferenceSync
import ai.alphacompute.os.overlay.model.pullVisibleCalendar
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.ui.assist.AssistSheetScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import ai.alphacompute.os.overlay.voice.OverlayVoiceController
import ai.alphacompute.os.overlay.voice.VoiceCapturePhase
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"
internal fun View.syncVoiceCaptureHold(phase: VoiceCapturePhase, ownerInFront: Boolean) {
    val hold = ownerInFront && when (phase) {
        VoiceCapturePhase.LISTENING_SYSTEM, VoiceCapturePhase.PROCESSING, VoiceCapturePhase.PAUSED -> true
        VoiceCapturePhase.IDLE, VoiceCapturePhase.UNAVAILABLE -> false
    }
    if (keepScreenOn != hold) keepScreenOn = hold
}

// spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
internal class SheetVoiceFallback(
    private val session: ResidentSession,
    val conversation: String?,
    private val heard: String,
) {
    var editor: AssistSheetState? = null

    fun take(
        state: AssistSheetState,
        owner: ResidentSession?,
        chat: String?,
        allowed: Boolean,
        recognized: String?,
    ): String? {
        val waiting = editor
        editor = null
        if (state !== waiting || session !== owner || chat != conversation || !allowed) return null
        return recognized?.takeIf { it.isNotBlank() } ?: heard
    }
}

// spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
internal class SheetVoiceVisit(
    private val session: ResidentSession?,
    state: AssistSheetState,
    private val source: Any?,
) {
    private val conversation = state.conversationVisit
    private val phase = state.voicePhase

    fun current(owner: ResidentSession?, state: AssistSheetState, active: Any?): Boolean =
        session === owner && conversation == state.conversationVisit && source === active &&
            (source != null || phase == state.voicePhase)
}

// spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
internal enum class SheetVoiceExit { HANDOFF, KEEP, STOP, RELEASE }

private val sheetQuestions = SheetQuestions()

internal class ReadAloudPlayback {
    data class Request(val turn: Int, val text: String, val id: String)

    private var sequence = 0L
    var latched = false
        private set
    var current: Request? = null
        private set

    fun begin(turn: Int, text: String): Request {
        check(!latched && current == null)
        return Request(turn, text, "read-${++sequence}").also { current = it }
    }

    fun retire() {
        current = null
    }

    fun interruptAudio(stop: () -> Boolean): Boolean {
        if (current == null) return !latched
        retire()
        latched = true
        if (runCatching(stop).getOrDefault(false)) latched = false
        return !latched
    }

    // spec/app/voice/output.md, "Only the current reading's audio plays, and it ends once, as its own answer says"
    /** Null means stale. A matching callback must still confirm that its audio has stopped. */
    fun finish(id: String?, stop: () -> Boolean): Boolean? {
        if (id == null || current?.id != id) return null
        return interruptAudio(stop)
    }
}

/**
 * Pure native Android 16 system assistant translucent bottom sheet activity.
 * Handles `android.intent.action.ASSIST`, `ai.alphacompute.alphaphone.TEXT_ASK`,
 * [AlphaQuickSettingsTileService] launches, and direct launcher invocation ("Ask Alpha").
 */
class AlphaAssistSheetActivity : ComponentActivity() {

    private var choiceForeground by mutableStateOf<Any?>(null)
    private var sheetState by mutableStateOf(AssistSheetState.defaultState())
    private val ownerComposer = OwnerComposerVisit()
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private var topResumed = false
    private var owner by mutableStateOf<ResidentSession?>(null)
    private var resumed = false
    private var requestingMic by mutableStateOf(false)
    private var screenOff: AutoCloseable? = null
    private lateinit var voiceAccess: NativeVoiceAccess
    private var receiptStore: OverlayReceiptStore? = null
    private lateinit var agentClient: AlphaOverlayAgentClient
    private lateinit var voiceController: OverlayVoiceController
    private var seeScreenObserver: ContentObserver? = null
    private val promptEntry = AlphaCrossAppIntents.VoiceEntry()
    private var activeChatJob: Job? = null
    private var calendarEvents: Job? = null
    private var calendarPull: Job? = null
    private val attachmentDecodeJobs = mutableSetOf<Job>()
    private var historyForFreshConversation: List<AssistTurn>? = null
    private var originalChat: OverlayReceiptStore.SavedConversation? = null
    private var pendingInitialPrompt: String? = null
    @Volatile private var pendingEmail: Intent? = null
    private var emailHandoff: Job? = null
    private var ttsEngine: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private val playback = ReadAloudPlayback()
    private val picker = AlphaIntentUriGrants.PendingPicker()
    private val camera = AlphaIntentUriGrants.CameraCapture(this, "overlay-camera")
    private val mainHandler = Handler(Looper.getMainLooper())

    private val voiceEntry = AlphaCrossAppIntents.VoiceEntry()

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!requestingMic || !isCurrentOwner()) return@registerForActivityResult
        requestingMic = false
        if (granted && voiceAccess.allowed()) {
            voiceEntry.request(SystemClock.elapsedRealtime(), true)
            takeVoiceEntry()
        } else {
            voiceController.stop()
        }
    }

    private val photoLibraryLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(ScreenshotAttachmentCodec.MAX_ATTACHMENTS),
    ) { uris ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (uris.isNotEmpty()) {
                decodeAndAttachFiles(uris.map { it.toString() })
            }
        }
    }

    private val takeFullPhotoLauncher = registerForActivityResult(
        AlphaIntentUriGrants.ExplicitGrantTakePicture(),
    ) { saved ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            val (capturedUri, capturedFile) = camera.finish(saved) ?: return@deliver
            decodeCapturedCameraFile(capturedUri, capturedFile)
        }
    }

    private val takePhotoPreviewLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicturePreview(),
    ) { bitmap: Bitmap? ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (bitmap != null) {
                encodeCapturedBitmap(bitmap)
            }
        }
    }

    private val openFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (uris.isNotEmpty()) {
                decodeAndAttachFiles(uris.map { it.toString() })
            }
        }
    }

    private val screenshotPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (result.resultCode != RESULT_OK) return@deliver
            val data = result.data ?: return@deliver
            val collected = LinkedHashSet<String>()
            data.data?.let { collected += it.toString() }
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { collected += it.toString() }
                }
            }
            if (collected.isNotEmpty()) {
                decodeAndAttachFiles(collected.toList(), suggestedDisplayName = "Screenshot")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        picker.restore(savedInstanceState)
        camera.restore(savedInstanceState)

        agentClient = AlphaOverlayAgentClient(this)
        voiceController = OverlayVoiceController(
            context = this,
            onStateChanged = { voiceState ->
                var updated = AssistSheetReducer.setVoicePhase(
                    sheetState,
                    voiceState.toUiPhase(),
                    voiceState.partialTranscript,
                )
                updated = AssistSheetReducer.setVoiceLevel(updated, voiceState.voiceLevel)
                sheetState = updated
                syncVoiceScreen()
            },
            onFinalTranscript = { words ->
                if (voiceAccess.allowed() && voiceController.hasRecordAudioPermission()) {
                    when (val submission = ownerComposer.submitVoice(sheetState, words, ::isLocalComposerForeground)) {
                        OwnerComposerVisit.Submission.Send -> submitAndPersist(words, ownerInput = true)
                        is OwnerComposerVisit.Submission.KeepDraft -> sheetState = submission.state
                    }
                }
            },
        )

        sheetState = AssistSheetReducer.setSeeScreenEnabled(
            sheetState,
            SeeScreenPreferenceSync.readSeeScreenEnabled(this),
        )

        lifecycleScope.launch { agentClient.ownerSession.collect(::switchOwner) }
        voiceAccess = NativeVoiceAccess(this, { !isDestroyed && !isFinishing && isCurrentOwner() }) {
            voiceEntry.retire()
            requestingMic = false
            voiceController.stop()
            stopReadAloud()
        }
        screenOff = AlphaCrossAppIntents.onScreenOff(this) {
            choiceForeground = null
            cancelSavedScreenshots()
            calendarPull?.cancel()
            sheetState = AssistSheetReducer.leaveForeground(sheetState)
            retireEmail()
            keepLaunchDraft()
            ownerComposer.leaveForeground(connected = false)
        }
        if (shouldConsumeLaunch(intent?.flags ?: 0, restored = savedInstanceState != null)) applyIncomingIntent(intent, coldStart = true)

        setContent {
            AlphaOverlayTheme {
                val usesLightSurface = LocalAlphaDarkTheme.current == false
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView)
                        .isAppearanceLightNavigationBars = usesLightSurface
                }
                val canReconnect by agentClient.canReconnect.collectAsState()
                val editorOwner = owner
                val selectedMessage = sheetState.selectedActionMessageKey
                val shownTurns = sheetState.turns
                val voiceVisit = SheetVoiceVisit(editorOwner, sheetState, voiceController.captureVisit ?: playback.current)
                fun currentVoice() = resumed && topResumed && !isFinishing && !isDestroyed &&
                    owner === agentClient.ownerSession.value &&
                    voiceVisit.current(owner, sheetState, voiceController.captureVisit ?: playback.current)
                val questions = sheetQuestions.offer(editorOwner, agentClient.conversationId, choiceWindow(), sheetState)
                val lastTurn = sheetState.turns.lastOrNull()
                val pendingTurn = lastTurn?.takeIf { it.isPending }
                val loading = sheetState.screenshotRead
                AssistSheetScreen(
                    state = sheetState,
                    editorVisit = editorOwner,
                    onReconnect = if (canReconnect) ::reconnect else null,
                    onComposerChanged = { text ->
                        if (owner === editorOwner && editorOwner === agentClient.ownerSession.value) {
                            sheetState = ownerComposer.edit(sheetState, text, editorOwner, agentClient.conversationId)
                        }
                    },
                    onSubmitPrompt = {
                        if (owner === editorOwner && editorOwner === agentClient.ownerSession.value) submitOwnerComposer()
                    },
                    onToggleVoice = { if (currentVoice()) handleVoiceToggle() },
                    onPauseVoice = { if (currentVoice()) voiceController.pause() },
                    onResumeVoice = {
                        if (currentVoice() && canResumeVoice(sheetState, editorOwner, owner, voiceAccess.allowed())) {
                            if (voiceController.isSystemSpeechAvailable() && !voiceController.hasRecordAudioPermission()) {
                                voiceController.stop()
                                requestMic()
                            } else {
                                voiceController.resume()
                            }
                        }
                    },
                    onStopVoice = {
                        if (currentVoice()) {
                            if (sheetState.readingAloudTurnId != null) stopReadAloud() else voiceController.stop()
                        }
                    },
                    onInterruptSpeaking = { if (currentVoice()) handleInterruptSpeakingAndListen() },
                    onToggleSpeakerMuted = {
                        if (currentVoice()) {
                            sheetState = AssistSheetReducer.toggleSpeakerMuted(sheetState)
                            if (sheetState.isSpeakerMuted) stopReadAloud()
                        }
                    },
                    onStopSending = {
                        if (loading != null) {
                            if (sheetState.screenshotRead === loading) cancelSavedScreenshots()
                        } else if (owner === editorOwner && isCurrentOwner()) cancelInFlightTurn(pendingTurn)
                    },
                    onApproveInline = {
                        sheetState = AssistSheetReducer.resolvePendingApproval(sheetState)
                    },
                    onDeclineInline = {
                        sheetState = AssistSheetReducer.resolvePendingApproval(sheetState)
                    },
                    onCycleContext = {
                        sheetState = AssistSheetReducer.cycleContext(sheetState)
                    },
                    onOpenPhoneUseHud = {
                        startActivity(
                            Intent(this, AlphaPhoneUseHudActivity::class.java)
                                .setAction(AlphaPhoneUseHudActivity.ACTION_PHONE_USE_HUD),
                        )
                    },
                    onDismiss = { finish() },
                    onMinimizeCapture = {
                        if (currentVoice() && hasWindowFocus()) {
                            val heard = voiceController.handoffTranscript()
                            if (heard == null || !voiceAccess.allowed()) {
                                voiceController.stop()
                                finish()
                            } else {
                                val source = voiceHandoffSource(sheetState, attachmentDecodeJobs.any { it.isActive })
                                if (handoffVoiceToPersistentOverlay(source, heard)) finish()
                            }
                        }
                    },
                    onClearPageContext = {
                        sheetState = AssistSheetReducer.clearActiveWebContext(sheetState)
                    },
                    onRemoveScreenshot = { attachmentId ->
                        sheetState = AssistSheetReducer.removeScreenshot(sheetState, attachmentId)
                    },
                    onAttachSheetOpenChange = { open ->
                        sheetState = AssistSheetReducer.setAttachSheetOpen(sheetState, open)
                    },
                    onPickPhotoLibrary = { launchPhotoLibraryPicker() },
                    onTakePhoto = { launchTakePhotoPicker() },
                    onPickFiles = { launchFilesPicker() },
                    onCaptureScreenshot = { launchScreenshotPicker() },
                    onToggleMessageActions = { key ->
                        sheetState = AssistSheetReducer.toggleMessageActions(sheetState, key)
                    },
                    onDismissMessageActions = {
                        if (owner === editorOwner && sheetState.selectedActionMessageKey == selectedMessage) {
                            sheetState = AssistSheetReducer.dismissMessageActions(sheetState)
                        }
                    },
                    onQuoteMessage = { text ->
                        sheetState = AssistSheetReducer.quoteMessage(sheetState, text)
                    },
                    onClearReplyQuote = {
                        sheetState = AssistSheetReducer.clearReplyQuote(sheetState)
                    },
                    onCopyMessage = { text ->
                        owner === editorOwner && editorOwner === agentClient.ownerSession.value && !isFinishing && !isDestroyed &&
                            sheetState.selectedActionMessageKey == selectedMessage && sheetState.turns === shownTurns &&
                            AlphaClipboard.copy(this@AlphaAssistSheetActivity, text)
                    },
                    onEditMessage = { turnId ->
                        sheetState = AssistSheetReducer.startEditingTurn(sheetState, turnId)
                    },
                    onCancelEditing = {
                        sheetState = AssistSheetReducer.cancelEditing(sheetState)
                    },
                    onReadAloudTurn = if (requestingMic || playback.latched) null else ({ turn: Int ->
                        if (currentVoice() && selectedMessage == "a:$turn" &&
                            sheetState.selectedActionMessageKey == selectedMessage && sheetState.turns === shownTurns
                        ) handleReadAloudToggle(turn)
                    }),
                    onReturnToOriginal = ::returnToOriginal,
                    onForkFromTurn = { turnId, includeAssistantReply ->
                        handleForkConversation(turnId, includeAssistantReply)
                    },
                    onOpenCard = { card ->
                        if (OverlayRichTextParser.launchCardAction(this@AlphaAssistSheetActivity, card)) {
                            finish()
                        }
                    },
                    questionAvailable = { name -> questions?.available(name) == true },
                    onSelectChoice = select@{ turn, name, option ->
                        if (!isLocalComposerForeground()) return@select
                        val answer = questions?.take(
                            owner, agentClient.conversationId, choiceWindow(), sheetState, turn, name, option,
                        ) ?: return@select
                        renewChoiceWindow()
                        submitAndPersist(answer.value, choice = answer)
                    },
                    onRetryTurn = { turnId ->
                        if (owner === editorOwner && isCurrentOwner() && lastTurn === sheetState.turns.lastOrNull()) {
                            retryFailedTurn(turnId)
                        }
                    },
                    onOpenSettings = { action ->
                        openAlphaSettings(action)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        sheetState = AssistSheetReducer.setSeeScreenEnabled(
            sheetState,
            SeeScreenPreferenceSync.readSeeScreenEnabled(this),
        )
        seeScreenObserver = SeeScreenPreferenceSync.registerObserver(this) { enabled ->
            sheetState = AssistSheetReducer.setSeeScreenEnabled(sheetState, enabled)
        }
        if (!agentClient.bind()) keepLaunchDraft()
    }

    private fun isCurrentOwner() = owner != null && owner === agentClient.ownerSession.value

    private fun switchOwner(next: ResidentSession?) {
        if (owner === next) return
        calendarEvents?.cancel()
        calendarPull?.cancel()
        if (owner != null) {
            ownerComposer.disconnect(
                sheetState,
                idle = isLocalComposerForeground() && pendingEmail == null && !requestingMic &&
                    activeChatJob?.isActive != true,
            )
            picker.ownerChanged(null)
            cancelSavedScreenshots()
            retireEmail()
            activeChatJob?.cancel()
            attachmentDecodeJobs.toList().forEach { it.cancel() }
            camera.finish(false)
            historyForFreshConversation = null
            pendingInitialPrompt = null
            voiceEntry.retire()
            requestingMic = false
            voiceController.stop()
            stopReadAloud()
            sheetState = AssistSheetState(seeScreenEnabled = sheetState.seeScreenEnabled)
        }
        owner = next
        receiptStore = next?.let { OverlayReceiptStore.create(this, it) }
        val saved = receiptStore?.loadConversation()
        originalChat = saved?.original
        val fresh = saved != null && saved.id == null
        agentClient.restoreConversation(next, saved?.id, fresh)
        if (saved != null) {
            if (fresh) historyForFreshConversation = saved.turns
            sheetState = AssistSheetReducer.withLoadedTurns(sheetState, saved.turns).copy(hasOriginal = originalChat != null)
        }
        if (next != null) {
            val id = saved?.id?.takeIf { isCurrentOwner() && isLocalComposerForeground() && it == agentClient.conversationId }
            sheetState = ownerComposer.reconnect(sheetState, next, id)
            calendarEvents = lifecycleScope.launch {
                next.calendarCompletionRevision.collect { refreshCalendar() }
            }
        }
        sheetState = AssistSheetReducer.setBrokerConnected(sheetState, next != null)
        if (!picker.ownerChanged(next)) camera.finish(false)
        if (next != null) sheetState.screenshotRead?.let(::importSavedScreenshots)
        takeReviewedEmail()
        takeLaunchPrompt()
        takeVoiceEntry()
    }

    private fun refreshCalendar() {
        calendarPull?.cancel()
        val session = owner ?: return
        val conversation = agentClient.conversationId ?: return
        val store = receiptStore ?: return
        fun current() = session === owner && isCurrentOwner() && conversation == agentClient.conversationId &&
            historyForFreshConversation == null && resumed && topResumed && hasWindowFocus() &&
            !isFinishing && !isDestroyed && AlphaCrossAppIntents.isUnlocked(this)
        if (!current()) return
        calendarPull = lifecycleScope.launch {
            pullVisibleCalendar(
                session, conversation, store, current = { isActive && current() },
                state = { sheetState }, publish = { sheetState = it }, pull = agentClient::pullCalendar,
            )
        }
    }

    private fun choiceWindow(): Any? = choiceForeground?.takeIf {
        isCurrentOwner() && !requestingMic && !playback.latched && playback.current == null &&
            voiceController.captureVisit == null && !voiceController.hasHandoff && pendingEmail == null &&
            pendingInitialPrompt == null && !picker.pending && attachmentDecodeJobs.none { it.isActive } &&
            historyForFreshConversation == null
    }

    private fun renewChoiceWindow(focused: Boolean = hasWindowFocus()) {
        choiceForeground = if (focused && resumed && topResumed && !isFinishing && !isDestroyed &&
            AlphaCrossAppIntents.isUnlocked(this)
        ) Any() else null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        renewChoiceWindow(hasFocus)
        if (hasFocus) refreshCalendar() else calendarPull?.cancel()
    }

    private fun keepLaunchDraft() {
        val prompt = pendingInitialPrompt ?: return
        pendingInitialPrompt = null
        promptEntry.retire()
        if (sheetState.composerText.isEmpty()) sheetState = AssistSheetReducer.updateComposer(sheetState, prompt)
    }

    private fun takeLaunchPrompt() {
        val prompt = pendingInitialPrompt ?: return
        if (!resumed || !isCurrentOwner()) return
        if (!promptEntry.take(SystemClock.elapsedRealtime(), AlphaCrossAppIntents.isUnlocked(this)) ||
            sheetState.composerText.isNotEmpty() || sheetState.attachedScreenshots.isNotEmpty() ||
            sheetState.sharedAttachments.isNotEmpty() || sheetState.isSending ||
            sheetState.editingTurnId != null || sheetState.replyQuoteText != null || attachmentDecodeJobs.isNotEmpty()
        ) {
            keepLaunchDraft()
            return
        }
        pendingInitialPrompt = null
        submitAndPersist(prompt, SubmissionOrigin.Launch)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        renewChoiceWindow()
        ownerComposer.retire()
        sheetState = AssistSheetReducer.leaveForeground(sheetState)
        retireEmail()
        keepLaunchDraft()
        requestingMic = false
        voiceEntry.retire()
    }

    private fun syncVoiceScreen() {
        window.decorView.syncVoiceCaptureHold(
            voiceController.capturePhase, resumed && topResumed && !isFinishing && !isDestroyed && isCurrentOwner(),
        )
    }

    override fun onPause() {
        calendarPull?.cancel()
        agentClient.retireChatTurn()
        ownerComposer.leaveForeground(isCurrentOwner())
        sheetState = AssistSheetReducer.leaveForeground(sheetState)
        retireEmail()
        resumed = false
        renewChoiceWindow()
        syncVoiceScreen()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        renewChoiceWindow()
        syncVoiceScreen()
        sheetState = AssistSheetReducer.setSeeScreenEnabled(
            sheetState,
            SeeScreenPreferenceSync.readSeeScreenEnabled(this),
        )
        takeReviewedEmail()
        takeLaunchPrompt()
        takeVoiceEntry()
        refreshCalendar()
    }

    override fun onStop() {
        agentClient.pauseRecovery()
        voiceEntry.retire()
        topResumed = false
        foregroundAppBar.setTopResumed(false)
        ownerComposer.leaveForeground(isCurrentOwner())
        SeeScreenPreferenceSync.unregisterObserver(this, seeScreenObserver)
        seeScreenObserver = null
        keepLaunchDraft()
        stopReadAloud()
        val source = voiceHandoffSource(sheetState, attachmentDecodeJobs.any { it.isActive })
        attachmentDecodeJobs.toList().forEach { it.cancel() }
        attachmentDecodeJobs.clear()
        cancelSavedScreenshots()
        val heard = voiceController.handoffTranscript()
        val exit = voiceExit(
            heard, voiceController.hasHandoff, voiceAccess.allowed() && voiceController.hasRecordAudioPermission(),
            isFinishing, isChangingConfigurations,
        )
        when (exit) {
            SheetVoiceExit.HANDOFF -> handoffVoiceToPersistentOverlay(source, requireNotNull(heard))
            SheetVoiceExit.KEEP -> Unit
            SheetVoiceExit.STOP -> voiceController.stop()
            SheetVoiceExit.RELEASE -> voiceController.release()
        }
        super.onStop()
    }

    private fun cancelSavedScreenshots() {
        val loading = sheetState.screenshotRead ?: return
        loading.clear()
        sheetState = sheetState.copy(screenshotRead = null)
    }

    private fun cancelInFlightTurn(pendingTurn: AssistTurn?) {
        val stopped = AssistSheetReducer.stopSubmission(sheetState, pendingTurn)
        if (stopped === sheetState) return
        agentClient.retireChatTurn()
        activeChatJob?.cancel()
        activeChatJob = null
        sheetState = stopped
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        foregroundAppBar.setTopResumed(topResumed)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        foregroundAppBar.setTopResumed(topResumed)
        renewChoiceWindow()
        syncVoiceScreen()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(isTopResumedActivity)
        if (topResumed) {
            refreshCalendar()
        } else {
            calendarPull?.cancel()
            agentClient.retireChatTurn()
            ownerComposer.leaveForeground(isCurrentOwner())
        }
    }

    private fun handoffVoiceToPersistentOverlay(source: String, heard: String): Boolean {
        val session = owner
        if (session == null || !voiceAccess.allowed() || !voiceController.hasRecordAudioPermission()) {
            voiceController.stop()
            return false
        }
        val fallback = SheetVoiceFallback(session, agentClient.conversationId, heard)
        fun keepUnclaimed(words: String?) {
            val text = fallback.take(
                sheetState, owner, agentClient.conversationId,
                voiceAccess.allowed() && voiceController.hasRecordAudioPermission(), words,
            ) ?: return
            val draft = ownerComposer.submitVoice(sheetState, text) { false }
            if (draft is OwnerComposerVisit.Submission.KeepDraft) sheetState = draft.state
        }
        val finalWords = if (AlphaCrossAppIntents.hasTrustedCore(this)) {
            voiceController.finishForHandoff(::keepUnclaimed)
        } else null
        if (finalWords == null) voiceController.stop()
        fallback.editor = sheetState
        if (finalWords == null) {
            keepUnclaimed(heard)
            return false
        }
        val handoff = buildVoiceHandoffIntent(source, fallback.conversation, heard)
            .putExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED, sheetState.isSpeakerMuted)
            .putExtra("handoff_owner_scope", session.ownerScope)
            .putExtra("handoff_epoch", session.epoch)
            .putExtra("handoff_new_conversation", historyForFreshConversation != null && fallback.conversation == null)
            .putExtra("requested_elapsed_ms", SystemClock.elapsedRealtime())
        finalWords.attach(handoff)
        return runCatching { checkNotNull(startForegroundService(handoff)) }
            .recoverCatching { checkNotNull(startService(handoff)) }
            .onSuccess { finalWords.onDispatched() }
            .onFailure {
                finalWords.close()
                android.util.Log.w("AlphaAssist", "Core could not continue voice")
            }.isSuccess
    }

    override fun onSaveInstanceState(outState: Bundle) {
        picker.save(outState)
        camera.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        window.decorView.keepScreenOn = false
        if (::voiceAccess.isInitialized) voiceAccess.close()
        screenOff?.close()
        if (isFinishing) camera.finish(false)
        activeChatJob?.cancel()
        if (::voiceController.isInitialized) {
            voiceController.release()
        }
        agentClient.unbind()
        mainHandler.removeCallbacksAndMessages(null)
        playback.retire()
        ttsEngine?.let { engine ->
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
        ttsEngine = null
        ttsReady = false
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        renewChoiceWindow()
        if (!shouldConsumeLaunch(intent.flags)) return
        retireEmail()
        voiceEntry.retire()
        requestingMic = false
        keepLaunchDraft()
        setIntent(intent)
        applyIncomingIntent(intent)
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        outContent.intent = Intent()
        outContent.clipData = null
        outContent.webUri = null
        outContent.structuredData = null
    }

    private fun launchPhotoLibraryPicker() {
        if (!requireOwner()) return
        if (!sheetState.canAttachMore) return
        picker.begin(owner)
        val launched = runCatching {
            photoLibraryLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching { openFilesLauncher.launch(arrayOf("image/*")) }.onFailure { picker.begin(null) }
        }
    }

    private fun launchTakePhotoPicker() {
        if (!requireOwner()) return
        if (!sheetState.canAttachMore) return
        picker.begin(owner)
        if (!camera.launch { takeFullPhotoLauncher.launch(it) }) {
            runCatching { takePhotoPreviewLauncher.launch(null) }.onFailure { picker.begin(null) }
        }
    }

    private fun decodeCapturedCameraFile(uri: Uri, file: File) {
        val nextIndex = sheetState.attachedScreenshots.size + 1
        trackDecodeJob {
            val encoded = withContext(Dispatchers.IO) {
                try {
                    ScreenshotAttachmentCodec.decodeFromContentUri(
                        context = applicationContext,
                        uri = uri,
                        fallbackIndex = nextIndex,
                        suggestedDisplayName = "Photo_$nextIndex.jpg",
                    )
                } finally {
                    runCatching { file.delete() }
                }
            }
            if (encoded != null) {
                sheetState = AssistSheetReducer.attachScreenshots(sheetState, listOf(encoded))
            }
        }
    }

    private fun launchFilesPicker() {
        if (!requireOwner()) return
        if (!sheetState.canAttachMore) return
        picker.begin(owner)
        runCatching {
            openFilesLauncher.launch(
                arrayOf(
                    "application/pdf",
                    "text/plain",
                    "text/csv",
                    "text/markdown",
                    "application/json",
                    "image/*",
                ),
            )
        }.onFailure { picker.begin(null) }
    }

    private fun launchScreenshotPicker() {
        if (!requireOwner()) return
        if (!sheetState.canAttachMore) return
        if (!sheetState.seeScreenEnabled || sheetState.activeContext?.isSensitive == true) return
        picker.begin(owner)
        val pickerIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                "content://com.android.externalstorage.documents/document/primary%3APictures%2FScreenshots".toUri(),
            )
        }
        val launched = runCatching {
            screenshotPickerLauncher.launch(pickerIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            launchPhotoLibraryPicker()
        }
    }

    private fun encodeCapturedBitmap(bitmap: Bitmap) {
        val nextIndex = sheetState.attachedScreenshots.size + 1
        trackDecodeJob {
            val encoded = withContext(Dispatchers.IO) {
                try {
                    ScreenshotAttachmentCodec.encodeBitmapAsAttachment(
                        bitmap = bitmap,
                        displayName = "Photo_$nextIndex.jpg",
                        fallbackIndex = nextIndex,
                    )
                } finally {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
            }
            if (encoded != null) {
                sheetState = AssistSheetReducer.attachScreenshots(sheetState, listOf(encoded))
            }
        }
    }

    private fun canChangeChat() = isCurrentOwner() && sheetState.canSwitchChat &&
        pendingInitialPrompt == null && attachmentDecodeJobs.none { it.isActive }

    private fun returnToOriginal() {
        val original = originalChat ?: return
        if (!canChangeChat()) return
        stopReadAloud()
        ownerComposer.retire()
        originalChat = null
        historyForFreshConversation = original.turns.takeIf { original.id == null }
        agentClient.restoreConversation(owner, original.id, original.id == null)
        sheetState = AssistSheetReducer.withLoadedTurns(
            sheetState.copy(hasOriginal = false, statusMessage = null, selectedActionMessageKey = null),
            original.turns,
        )
        receiptStore?.saveTurns(original.turns, original.id)
        refreshCalendar()
    }

    private fun handleForkConversation(turnId: Int, includeAssistantReply: Boolean) {
        if (!canChangeChat()) return
        val previous = sheetState.turns.filter { !it.isPending && !it.isError && !it.isLocal }
        if (previous.none { it.id == turnId }) return
        stopReadAloud()
        ownerComposer.retire()
        calendarPull?.cancel()
        originalChat = OverlayReceiptStore.SavedConversation(agentClient.conversationId, previous)
        agentClient.resetConversation()
        val forked = AssistSheetReducer.forkConversationFromTurn(
            state = sheetState,
            turnId = turnId,
            includeAssistantReply = includeAssistantReply,
        )
        sheetState = forked.copy(hasOriginal = true)
        val persistable = forked.turns.filter { !it.isPending && !it.isError && !it.isLocal }
        historyForFreshConversation = persistable
        receiptStore?.saveFresh(persistable, originalChat)
    }

    private fun handleReadAloudToggle(turnId: Int) {
        if (sheetState.readingAloudTurnId == turnId) {
            stopReadAloud()
            return
        }
        if (isDestroyed || isFinishing || requestingMic || !sheetState.canReadAloud ||
            !voiceAccess.allowed()
        ) return
        val turn = sheetState.turns.firstOrNull { it.id == turnId } ?: return
        val parsed = OverlayRichTextParser.parse(turn.answer, streaming = false)
        val answer = parsed.spokenText
        if (answer.isEmpty()) {
            sheetState = AssistSheetReducer.dismissMessageActions(sheetState)
            return
        }
        if (!stopReadAloud()) return
        sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, turnId)
        playback.begin(turnId, answer)
        val existing = ttsEngine
        if (existing != null && ttsReady) {
            speakWithEngine(existing)
            return
        }
        if (existing == null) {
            var createdEngine: TextToSpeech? = null
            createdEngine = TextToSpeech(applicationContext) { status ->
                mainHandler.post {
                    val activeEngine = ttsEngine
                    if (isDestroyed || isFinishing || activeEngine == null || activeEngine !== createdEngine) {
                        createdEngine?.let { engine ->
                            runCatching { engine.stop() }
                            runCatching { engine.shutdown() }
                        }
                        return@post
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        runCatching { activeEngine.language = Locale.getDefault() }
                        activeEngine.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit

                                override fun onDone(utteranceId: String?) = ended(utteranceId, false)

                                override fun onStop(utteranceId: String?, interrupted: Boolean) = ended(utteranceId, false)

                                @Suppress("OVERRIDE_DEPRECATION")
                                override fun onError(utteranceId: String?) = ended(utteranceId, true)

                                override fun onError(utteranceId: String?, errorCode: Int) = ended(utteranceId, true)

                                private fun ended(id: String?, failed: Boolean) {
                                    mainHandler.post {
                                        if (!isDestroyed && !isFinishing && ttsEngine === activeEngine) finishReading(id, failed)
                                    }
                                }
                            },
                        )
                        speakWithEngine(activeEngine)
                    } else {
                        ttsReady = false
                        ttsEngine = null
                        runCatching { activeEngine.shutdown() }
                        stopReadAloud()
                    }
                }
            }
            ttsEngine = createdEngine
        }
    }

    private fun speakWithEngine(engine: TextToSpeech) {
        val request = playback.current ?: return
        if (isDestroyed || isFinishing || ttsEngine !== engine || !voiceAccess.allowed() ||
            !sheetState.canReadAloud || sheetState.readingAloudTurnId != request.turn
        ) {
            stopReadAloud()
            return
        }
        val result = runCatching {
            engine.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, request.id)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) finishReading(request.id, failed = true)
    }

    private fun stopReader(): Boolean = !ttsReady || ttsEngine?.stop() == TextToSpeech.SUCCESS

    private fun finishReading(id: String?, failed: Boolean) {
        val confirmed = playback.finish(id, ::stopReader) ?: return
        reportReadingEnd(confirmed, failed)
    }

    private fun stopReadAloud(): Boolean {
        val confirmed = playback.interruptAudio(::stopReader)
        reportReadingEnd(confirmed, failed = false)
        return confirmed
    }

    private fun reportReadingEnd(confirmed: Boolean, failed: Boolean) {
        sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
        val issue = when {
            !confirmed -> "Speech could not be stopped. Restart Alpha."
            failed -> "Alpha couldn’t read the reply aloud."
            else -> return
        }
        sheetState = sheetState.copy(statusMessage = issue)
    }

    private fun handleInterruptSpeakingAndListen() {
        if (sheetState.readingAloudTurnId == null || !voiceAccess.allowed()) return
        if (!stopReadAloud()) return
        val outcome = resolveBargeInOutcome(
            state = sheetState,
            speechAvailable = voiceController.isSystemSpeechAvailable(),
            hasAudioPermission = voiceController.hasRecordAudioPermission(),
        )
        sheetState = outcome.nextState
        when (outcome.action) {
            BargeInVoiceAction.REQUEST_AUDIO_PERMISSION ->
                requestMic()
            BargeInVoiceAction.START_LISTENING ->
                voiceController.startIfPermitted()
        }
    }

    private fun takeVoiceEntry() {
        if (resumed && isCurrentOwner() &&
            voiceEntry.take(SystemClock.elapsedRealtime(), voiceAccess.allowed()) &&
            !sheetState.isVoiceSessionActive && !sheetState.isSending
        ) handleVoiceToggle()
    }

    override fun onPostResume() {
        super.onPostResume()
        takeVoiceEntry()
    }

    private fun requestMic() {
        if (!isCurrentOwner() || requestingMic) return
        requestingMic = true
        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    private fun reconnect() {
        if (!resumed || !topResumed || !hasWindowFocus() || isFinishing || isDestroyed ||
            owner != null || agentClient.ownerSession.value != null || !agentClient.canReconnect.value ||
            !AlphaCrossAppIntents.isUnlocked(this)
        ) return
        voiceEntry.retire()
        requestingMic = false
        keepLaunchDraft()
        retireEmail()
        agentClient.reconnect()
    }

    private fun requireOwner(): Boolean {
        if (isCurrentOwner()) return true
        sheetState = sheetState.copy(statusMessage = "Reconnect to Alpha before continuing.")
        return false
    }

    private fun handleVoiceToggle() {
        if (!requireOwner() || !voiceAccess.allowed()) return
        ownerComposer.retire()
        if (!stopReadAloud()) return
        if (sheetState.isVoiceListening) {
            voiceController.stop()
            return
        }
        if (voiceController.isSystemSpeechAvailable() && !voiceController.hasRecordAudioPermission()) {
            requestMic()
        } else {
            voiceController.toggle()
        }
    }

    private fun submitOwnerComposer() {
        if (sheetState.screenshotRead != null) return
        val typed = ownerComposer.ownsPlainInput(sheetState)
        when (val submission = ownerComposer.submit(sheetState, ::isLocalComposerForeground)) {
            OwnerComposerVisit.Submission.Send -> submitAndPersist(sheetState.composerText, ownerInput = typed)
            is OwnerComposerVisit.Submission.KeepDraft -> sheetState = submission.state
        }
    }

    private fun isLocalComposerForeground(): Boolean {
        if (!resumed || !topResumed || !hasWindowFocus() || isFinishing || isDestroyed ||
            pendingInitialPrompt != null || attachmentDecodeJobs.any { it.isActive }
        ) return false
        return AlphaCrossAppIntents.isUnlocked(this)
    }

    private fun hideSoftKeyboard() {
        currentFocus?.clearFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        WindowCompat.getInsetsController(window, window.decorView)
            .hide(WindowInsetsCompat.Type.ime())
    }

    private fun submitAndPersist(
        prompt: String,
        origin: SubmissionOrigin = SubmissionOrigin.Owner,
        reviewed: ReviewedEmailTurn? = null,
        ownerInput: Boolean = false,
        choice: SheetQuestions.Answer? = null,
    ) {
        val source = if (choice != null) SubmissionOrigin.Choice else origin
        val calendarOwner = ownerInput && source == SubmissionOrigin.Owner && sheetState.plainDraft &&
            sheetState.activeContext?.isSensitive != true && historyForFreshConversation.isNullOrEmpty() &&
            isCurrentOwner() && isLocalComposerForeground()
        hideSoftKeyboard()
        ownerComposer.retire()
        stopReadAloud()
        val before = sheetState
        val started = when (val submission = AssistSheetReducer.beginSubmission(before, prompt, source)) {
            null -> return
            is Submission.Local -> {
                if (submission.state.composerText.isEmpty()) ownerComposer.discardDraft()
                sheetState = submission.state
                return
            }
            is Submission.Broker -> submission
        }
        if (!requireOwner()) return
        val session = owner ?: return
        val images = before.attachedScreenshots.map { it.toWireImage() }
        val attachments = before.sharedAttachments.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val activeContext = before.effectiveActiveContext
        val pendingQuote = before.replyQuoteText
        val wasEditing = before.editingTurnId != null
        val (pendingState, turnId) = started
        val pendingTurn = pendingState.turns.lastOrNull { it.id == turnId }
        val basePrompt = pendingTurn?.userPrompt ?: prompt.trim()
        val quotedPrompt = AssistSheetReducer.formatPromptWithQuote(basePrompt, pendingTurn?.quotedText ?: pendingQuote)
        if (wasEditing) {
            calendarPull?.cancel()
            agentClient.resetConversation()
            val rewoundPersistable = pendingState.turns.filter { !it.isPending && !it.isError && !it.isLocal }
            historyForFreshConversation = rewoundPersistable
            receiptStore?.saveFresh(rewoundPersistable, originalChat)
        }
        val seededHistory = historyForFreshConversation
        val resolvedPrompt = seededHistory
            ?.let { AssistSheetReducer.formatPromptWithHistory(it, quotedPrompt) }
            ?: quotedPrompt
        ownerComposer.discardDraft()
        sheetState = pendingState
        activeChatJob?.cancel()
        val reviewRequest = pendingEmail
        activeChatJob = lifecycleScope.launch {
            val outcome = if (reviewed != null) {
                agentClient.sendReviewedEmail(session, reviewed, sheetState.nextSnapId) {
                    reviewRequest != null && emailCurrent(reviewRequest, session)
                }
            } else agentClient.sendChatFor(
                session = session,
                origin = started.origin,
                prompt = resolvedPrompt,
                activeContext = activeContext,
                calendarDelivery = receiptStore != null,
                calendarOwner = calendarOwner,
                contextCurrent = { sheetState.effectiveActiveContext === activeContext },
                sharedAttachments = attachments,
                images = images,
                nextSnapId = sheetState.nextSnapId,
            )
            if (!isActive || session !== owner || !isCurrentOwner()) return@launch
            if (outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success && historyForFreshConversation === seededHistory) {
                historyForFreshConversation = null
            }
            if (choice != null && pendingTurn != null && sheetState.turns.lastOrNull() === pendingTurn &&
                choice.returnIfUnsent(outcome)
            ) {
                sheetState = sheetState.copy(
                    turns = sheetState.turns.dropLast(1),
                    isSending = false,
                    voicePhase = OverlayVoiceUiPhase.IDLE,
                    statusMessage = "Answer not sent. You can choose again.",
                )
                return@launch
            }
            val settled = when (outcome) {
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success ->
                    AssistSheetReducer.completeSubmission(sheetState, turnId, outcome.reply)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.reason)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.message, outcome.action, outcome.canRetry, outcome.receipts)
            }
            sheetState = settled
            val persistable = settled.turns.filter { !it.isPending && !it.isError && !it.isLocal }
            if (persistable.isNotEmpty()) {
                receiptStore?.saveTurns(
                    persistable,
                    agentClient.conversationId.takeIf { historyForFreshConversation == null },
                    originalChat,
                )
                if (outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success) refreshCalendar()
            }
        }
    }

    private fun retryFailedTurn(turnId: Int) {
        if (attachmentDecodeJobs.isNotEmpty() || !isLocalComposerForeground()) return
        val restored = AssistSheetReducer.prepareRetryTurn(sheetState, turnId) ?: return
        ownerComposer.discardDraft()
        sheetState = restored
    }

    private fun openAlphaSettings(action: AlphaOverlayBrokerProtocol.ChatFailureAction) {
        val intent = buildSettingsIntent(this, action)
        val launched = runCatching {
            startActivity(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        finish()
    }

    private fun retireEmail() {
        pendingEmail = null
        emailHandoff?.cancel()
        emailHandoff = null
    }

    private fun emailCurrent(request: Intent, session: ResidentSession): Boolean =
        pendingEmail === request && session === owner && isCurrentOwner() && resumed && !isFinishing &&
            AlphaCrossAppIntents.isUnlocked(this) &&
            AlphaAppAsk.matchesOwner(request, session.ownerScope, session.epoch, SystemClock.elapsedRealtime())

    private fun takeReviewedEmail() {
        val request = pendingEmail ?: return
        val session = owner ?: return
        if (!resumed || emailHandoff?.isActive == true) return
        emailHandoff = lifecycleScope.launch {
            val turn = if (emailCurrent(request, session)) ReviewedEmailTurn.consume(request, session) else null
            if (pendingEmail !== request) return@launch
            if (turn == null || !emailCurrent(request, session) || !canChangeChat() || sheetState.attachSheetOpen) {
                pendingEmail = null
                sheetState = sheetState.copy(statusMessage = "Email not sent. Review the message again in Inbox.")
                return@launch
            }
            sheetState = AssistSheetReducer.incomingContext(sheetState, null, true)
            submitAndPersist(turn.question, SubmissionOrigin.ReviewedEmail, turn)
        }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    private fun addSavedScreenshot(request: Intent, coldStart: Boolean) {
        setIntent(Intent())
        val pending = sheetState.screenshotRead
        val batch = pending ?: AlphaIntentUriGrants.SavedScreenshots(ScreenshotAttachmentCodec.MAX_ATTACHMENTS)
        if (owner !== agentClient.ownerSession.value || !sheetState.canAddSavedScreenshot || picker.pending ||
            pending == null && attachmentDecodeJobs.any { it.isActive } ||
            !batch.offer(
                this, request, owner, if (coldStart) agentClient.firstOwner else null,
                sheetState.attachedScreenshots.map { it.sourceUri },
                SystemClock.elapsedRealtime(),
            )
        ) {
            sheetState = sheetState.copy(statusMessage = "Could not add the screenshot to this draft.")
            return
        }
        if (pending != null || !batch.pending) return
        ownerComposer.retire()
        sheetState = AssistSheetReducer.incomingContext(sheetState, null, true).copy(
            screenshotRead = batch, attachSheetOpen = false, selectedActionMessageKey = null, statusMessage = null,
        )
        if (owner == null) {
            lifecycleScope.launch {
                if (batch.awaitExpiry() && sheetState.screenshotRead === batch) {
                    sheetState = sheetState.copy(screenshotRead = null, statusMessage = "Reconnect to Alpha, then share again.")
                }
            }
        } else importSavedScreenshots(batch)
    }

    private fun importSavedScreenshots(batch: AlphaIntentUriGrants.SavedScreenshots) {
        val session = owner ?: return
        val conversation = sheetState.conversationVisit
        fun current() = session === owner && isCurrentOwner() && sheetState.screenshotRead === batch &&
            sheetState.conversationVisit == conversation && !isFinishing && !isDestroyed &&
            AlphaCrossAppIntents.isUnlocked(this)
        trackDecodeJob {
            try {
                while (current() && batch.pending) {
                    val image = batch.next(this@AlphaAssistSheetActivity, session, SystemClock.elapsedRealtime())
                    if (image == null) {
                        sheetState = sheetState.copy(statusMessage = "Could not add the screenshot to this draft.")
                        break
                    }
                    val existing = sheetState.attachedScreenshots
                    val budget = ScreenshotAttachmentCodec.MAX_BATCH_BASE64_CHARS - existing.sumOf { it.base64Data.length }
                    val decoded = withContext(Dispatchers.IO) {
                        runCatching {
                            ScreenshotAttachmentCodec.decodeFromContentUri(
                                applicationContext, image, fallbackIndex = existing.size + 1,
                                maxRawBytes = minOf(ScreenshotAttachmentCodec.MAX_ENCODED_RAW_BYTES, budget / 4 * 3),
                            )
                        }.getOrNull()
                    }
                    if (!current() || !batch.finish(image, session)) return@trackDecodeJob
                    sheetState = if (decoded == null) sheetState.copy(statusMessage = "Could not attach the screenshot.")
                    else AssistSheetReducer.attachScreenshots(sheetState, listOf(decoded))
                }
            } finally {
                if (sheetState.screenshotRead === batch) sheetState = sheetState.copy(screenshotRead = null)
            }
        }
    }

    private fun applyIncomingIntent(intent: Intent?, coldStart: Boolean = false) {
        if (intent == null) return
        if (!AlphaCrossAppIntents.isUnlocked(this)) return
        if (AlphaIntentUriGrants.isSavedScreenshot(packageName, intent)) {
            addSavedScreenshot(intent, coldStart)
            return
        }
        if (sheetState.screenshotRead != null) return
        val trusted = AlphaCrossAppIntents.isTrustedAsk(this, intent)
        if (intent.action == ReviewedEmailTurn.ACTION || (trusted && AlphaAppAsk.requiresOwner(intent))) {
            setIntent(Intent())
            if (!trusted || intent.action != ReviewedEmailTurn.ACTION) return
            if (sheetState.canSwitchChat) ownerComposer.discardDraft()
            pendingEmail = intent
            mainHandler.postDelayed({
                if (pendingEmail === intent) {
                    val wasWaiting = emailHandoff == null
                    retireEmail()
                    if (wasWaiting) sheetState = sheetState.copy(statusMessage = "Email request expired. Try again in Inbox.")
                }
            }, AlphaAppAsk.MAX_AGE_MS)
            takeReviewedEmail()
            return
        }
        val streamUris = extractStreamUris(intent)
        val launchRequest = parseLaunchRequest(
            promptExtra = intent.getStringExtra(EXTRA_INITIAL_PROMPT),
            shortPromptExtra = intent.getStringExtra(EXTRA_SHORT_PROMPT),
            overlayQueryExtra = intent.getStringExtra(EXTRA_OVERLAY_INITIAL_QUERY),
            startVoiceExtra = intent.getBooleanExtra(EXTRA_START_VOICE, false),
            overlayStartVoiceExtra = intent.getBooleanExtra(EXTRA_OVERLAY_START_VOICE, false),
        )
        val initialQuery = launchRequest.initialPrompt
        val isShare = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE ||
            intent.action == ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT || streamUris.isNotEmpty()
        val newLaunch = isNewAssistLaunch(intent.action) || initialQuery != null || launchRequest.startVoice
        val replacesDraft = isShare || newLaunch || trusted
        if (replacesDraft && (!sheetState.canSwitchChat || attachmentDecodeJobs.any { it.isActive })) {
            if (isShare || initialQuery != null || launchRequest.startVoice) {
                sheetState = sheetState.copy(statusMessage = "Finish the current message before starting another.")
            }
            return
        }
        val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val sourcePackage = intent.getStringExtra(ScreenshotAttachmentCodec.EXTRA_SCREENSHOT_SOURCE_PACKAGE)
        val alternateSourcePackage = intent.getStringExtra(ScreenshotAttachmentCodec.EXTRA_ALTERNATE_SOURCE_PACKAGE)
        val assistPackage = intent.getStringExtra(EXTRA_ASSIST_PACKAGE)
        val screenshotIntent = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = sharedText,
            streamUris = streamUris,
            sourcePackage = sourcePackage,
            trustedPrompt = initialQuery.takeIf { trusted },
            alternateSourcePackage = alternateSourcePackage,
            assistPackage = assistPackage,
        )
        if (isShare) {
            if (screenshotIntent == null || !AlphaIntentUriGrants.canReadSharedMedia(this, intent, screenshotIntent.allAttachmentUris) ||
                !ownerComposer.beginShare(screenshotIntent, hasStreams = streamUris.isNotEmpty())
            ) {
                sheetState = sheetState.copy(statusMessage = "This attachment could not be opened.")
                return
            }
            sheetState = AssistSheetReducer.incomingContext(sheetState, null, true)
        } else if (replacesDraft) {
            ownerComposer.discardDraft()
        }
        if (screenshotIntent != null && (screenshotIntent.isScreenshotAction || streamUris.isNotEmpty())) {
            if (screenshotIntent.allAttachmentUris.isNotEmpty()) {
                if (screenshotIntent.draftText.isNotEmpty()) {
                    sheetState = AssistSheetReducer.updateComposer(sheetState, screenshotIntent.draftText)
                }
                decodeAndAttachFiles(
                    rawUris = screenshotIntent.allAttachmentUris,
                    suggestedDisplayName = screenshotIntent.suggestedDisplayName,
                )
            } else if (screenshotIntent.draftText.isNotEmpty()) {
                sheetState = AssistSheetReducer.updateComposer(sheetState, screenshotIntent.draftText)
            }
            if (!trusted) return
            val explicitPkg = assistPackage ?: sourcePackage ?: alternateSourcePackage
            val resolvedLabel = explicitPkg?.let { agentClient.resolveInstalledAppLabel(it) }
            AlphaOverlayBrokerProtocol.extractAssistContext(
                webUri = intent.getStringExtra(EXTRA_ASSIST_WEB_URI),
                packageName = explicitPkg,
                appLabel = resolvedLabel,
                webTitle = intent.getStringExtra(EXTRA_ASSIST_WEB_TITLE),
            )?.let { extracted ->
                sheetState = AssistSheetReducer.withForegroundContext(sheetState, extracted)
            }
            return
        }

        val sharedPayload = AlphaOverlayBrokerProtocol.extractSharedPrompt(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = sharedText,
            streamUris = streamUris,
        )
        if (sharedPayload != null) {
            sheetState = AssistSheetReducer.applySharedPayload(sheetState, sharedPayload)
            return
        }

        val webUri = if (trusted) intent.getStringExtra(EXTRA_ASSIST_WEB_URI) else null
        val webTitle = if (trusted) intent.getStringExtra(EXTRA_ASSIST_WEB_TITLE) else null
        val explicitPackage = if (trusted) intent.getStringExtra(EXTRA_ASSIST_PACKAGE) else null
        val resolvedLabel = explicitPackage?.let { agentClient.resolveInstalledAppLabel(it) }

        val incomingContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = webUri,
            packageName = explicitPackage,
            appLabel = resolvedLabel,
            webTitle = webTitle,
        )

        sheetState = AssistSheetReducer.incomingContext(sheetState, incomingContext, newLaunch)
        if (!initialQuery.isNullOrEmpty()) {
            if (!trusted || isShare) {
                sheetState = AssistSheetReducer.updateComposer(sheetState, initialQuery)
                return
            }
            if (AssistSheetReducer.answersScreenReadLocally(sheetState, initialQuery, SubmissionOrigin.Launch)) {
                submitAndPersist(initialQuery, SubmissionOrigin.Launch)
            } else {
                pendingInitialPrompt = initialQuery
                promptEntry.request(SystemClock.elapsedRealtime(), true)
                takeLaunchPrompt()
                if (pendingInitialPrompt != null) {
                    mainHandler.postDelayed({ if (pendingInitialPrompt === initialQuery) keepLaunchDraft() }, 5_000L)
                }
            }
        } else if (trusted && !isShare && launchRequest.startVoice) {
            voiceEntry.request(SystemClock.elapsedRealtime(), AlphaCrossAppIntents.isUnlocked(this))
            takeVoiceEntry()
        }
    }

    private fun decodeAndAttachFiles(
        rawUris: List<String>,
        suggestedDisplayName: String? = null,
    ) {
        if (rawUris.isEmpty()) return
        val remainingSlots = (ScreenshotAttachmentCodec.MAX_ATTACHMENTS - sheetState.attachedScreenshots.size)
            .coerceAtLeast(0)
        if (remainingSlots <= 0) return
        val parsedUris = rawUris
            .take(remainingSlots)
            .mapNotNull { runCatching { it.toUri() }.getOrNull() }
        if (parsedUris.isEmpty()) return
        val startIndex = sheetState.attachedScreenshots.size + 1
        trackDecodeJob {
            val decoded = withContext(Dispatchers.IO) {
                parsedUris.mapIndexedNotNull { index, uri ->
                    ScreenshotAttachmentCodec.decodeAttachmentFromContentUri(
                        context = applicationContext,
                        uri = uri,
                        fallbackIndex = startIndex + index,
                        suggestedDisplayName = suggestedDisplayName,
                    )
                }
            }
            sheetState = AssistSheetReducer.attachScreenshots(sheetState, decoded)
            if (decoded.size < parsedUris.size) {
                sheetState = sheetState.copy(statusMessage = "Some attachments could not be opened.")
            }
        }
    }

    private fun trackDecodeJob(block: suspend CoroutineScope.() -> Unit) {
        val job = lifecycleScope.launch(block = block)
        attachmentDecodeJobs += job
        job.invokeOnCompletion { attachmentDecodeJobs -= job }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUris(intent: Intent): List<String> {
        val collected = LinkedHashSet<String>()
        when (intent.action) {
            Intent.ACTION_SEND,
            ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT,
            ACTION_OPEN_ASK_ALPHA,
            ACTION_TEXT_ASK,
            Intent.ACTION_ASSIST,
            -> {
                val singleUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (singleUri != null) collected += singleUri.toString()
                val multipleUris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                multipleUris?.forEach { collected += it.toString() }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                uris?.forEach { collected += it.toString() }
            }
        }
        val clip = intent.clipData
        if (clip != null) {
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index)?.uri?.let { collected += it.toString() }
            }
        }
        val dataUri = intent.data
        if (dataUri != null && "content".equals(dataUri.scheme, ignoreCase = true)) {
            collected += dataUri.toString()
        }
        return collected.toList()
    }

    data class AssistLaunchRequest(
        val initialPrompt: String?,
        val startVoice: Boolean,
    )

    enum class BargeInVoiceAction {
        START_LISTENING,
        REQUEST_AUDIO_PERMISSION,
    }

    data class BargeInOutcome(
        val nextState: AssistSheetState,
        val action: BargeInVoiceAction,
    )

    companion object {
        internal fun resolveBargeInOutcome(
            state: AssistSheetState,
            speechAvailable: Boolean,
            hasAudioPermission: Boolean,
        ): BargeInOutcome {
            if (speechAvailable && !hasAudioPermission) {
                return BargeInOutcome(
                    nextState = AssistSheetReducer.stopVoice(state),
                    action = BargeInVoiceAction.REQUEST_AUDIO_PERMISSION,
                )
            }
            return BargeInOutcome(
                nextState = AssistSheetReducer.interruptSpeakingAndListen(state),
                action = BargeInVoiceAction.START_LISTENING,
            )
        }

        const val ACTION_ASK_ALPHA: String = "ai.alphacompute.os.overlay.ASK_ALPHA"
        const val ACTION_HANDOFF_VOICE: String = "ai.alphacompute.alphaphone.action.HANDOFF_VOICE"
        const val EXTRA_HANDOFF_SOURCE: String = "handoff_source"
        const val CORE_PACKAGE: String = "ai.alphacompute.alphaphone"
        const val SETTINGS_PACKAGE: String = "ai.alphacompute.os.settings"
        const val ACTION_OPEN_ALPHA_SETTINGS: String = "ai.alphacompute.os.settings.OPEN"
        const val EXTRA_SETTINGS_ROUTE: String = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val CORE_OVERLAY_SERVICE: String = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService"

        internal fun resolveSettingsRoute(action: AlphaOverlayBrokerProtocol.ChatFailureAction): String =
            when (action) {
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT -> "account"
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_AI -> "provider-keys"
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE -> "hub"
            }

        internal fun buildSettingsIntent(
            context: Context?,
            action: AlphaOverlayBrokerProtocol.ChatFailureAction,
        ): Intent {
            val route = resolveSettingsRoute(action)
            val pm = context?.packageManager
            if (pm != null) {
                val targeted = Intent(ACTION_OPEN_ALPHA_SETTINGS).apply {
                    setPackage(SETTINGS_PACKAGE)
                    putExtra(EXTRA_SETTINGS_ROUTE, route)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (pm.resolveActivity(targeted, 0) != null) {
                    return targeted
                }
                pm.getLaunchIntentForPackage(SETTINGS_PACKAGE)?.let { launcher ->
                    launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    return launcher
                }
            }
            return Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        // spec/app/voice/index.md, "On-device Talk audio stays in the current owner's native capture and resident recognizer"
        internal fun canResumeVoice(
            state: AssistSheetState, editor: ResidentSession?, owner: ResidentSession?, allowed: Boolean,
        ) = state.voicePhase == OverlayVoiceUiPhase.PAUSED && editor != null && editor === owner && allowed

        internal fun voiceHandoffSource(state: AssistSheetState, decoding: Boolean): String =
            if (state.canSendDictation && !decoding) AlphaVoiceContinuation.OVERLAY else AlphaVoiceContinuation.OVERLAY_DRAFT

        internal fun voiceExit(
            heard: String?, handedOff: Boolean, allowed: Boolean, finishing: Boolean, rotating: Boolean,
        ): SheetVoiceExit = when {
            finishing -> SheetVoiceExit.RELEASE
            !allowed -> SheetVoiceExit.STOP
            handedOff -> SheetVoiceExit.KEEP
            heard != null && !rotating -> SheetVoiceExit.HANDOFF
            else -> SheetVoiceExit.STOP
        }

        internal fun buildVoiceHandoffIntent(source: String, conversation: String?, heard: String): Intent =
            Intent(ACTION_HANDOFF_VOICE)
                .setClassName(CORE_PACKAGE, CORE_OVERLAY_SERVICE)
                .putExtra(EXTRA_HANDOFF_SOURCE, source)
                .putExtra("handoff_conversation", conversation.orEmpty())
                .putExtra("handoff_heard", heard)

        const val ACTION_TEXT_ASK: String = "ai.alphacompute.alphaphone.TEXT_ASK"
        private const val ACTION_OPEN_ASK_ALPHA: String = "ai.alphacompute.os.overlay.ASK_ALPHA"

        internal fun shouldConsumeLaunch(flags: Int, restored: Boolean = false): Boolean =
            !restored && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

        internal fun isNewAssistLaunch(action: String?): Boolean =
            action == null || action == Intent.ACTION_MAIN || action == Intent.ACTION_ASSIST ||
                action == ACTION_TEXT_ASK || action == ACTION_OPEN_ASK_ALPHA

        const val EXTRA_INITIAL_PROMPT: String = "prompt"
        const val EXTRA_SHORT_PROMPT: String = "alpha.prompt"
        const val EXTRA_OVERLAY_INITIAL_QUERY: String = "alpha.overlay.initialQuery"
        const val EXTRA_LAUNCH_SOURCE: String = "launch_source"
        const val EXTRA_START_VOICE: String = "start_voice"
        const val EXTRA_OVERLAY_START_VOICE: String = "alpha.overlay.startVoice"
        const val EXTRA_ASSIST_WEB_URI: String = "assist_web_uri"
        const val EXTRA_ASSIST_WEB_TITLE: String = "assist_web_title"
        const val EXTRA_ASSIST_PACKAGE: String = "assist_package"

        fun parseLaunchRequest(
            promptExtra: String?,
            shortPromptExtra: String?,
            overlayQueryExtra: String?,
            startVoiceExtra: Boolean,
            overlayStartVoiceExtra: Boolean,
        ): AssistLaunchRequest {
            val resolvedPrompt = listOf(promptExtra, shortPromptExtra, overlayQueryExtra)
                .firstNotNullOfOrNull { it?.trim()?.takeIf { text -> text.isNotEmpty() } }
            return AssistLaunchRequest(
                initialPrompt = resolvedPrompt,
                startVoice = resolvedPrompt == null && (startVoiceExtra || overlayStartVoiceExtra),
            )
        }
    }
}
