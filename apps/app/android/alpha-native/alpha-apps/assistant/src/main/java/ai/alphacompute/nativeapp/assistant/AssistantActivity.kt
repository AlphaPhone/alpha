package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AndroidTextToSpeechOutput
import ai.alphacompute.nativeapp.common.ipc.ReplyQuestions
import ai.alphacompute.ipc.AlphaClipboard
import ai.alphacompute.ipc.AlphaVoiceContinuation
import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.VoiceFinalizer
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.ConversationRoute
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.NativeVoiceAccess
import ai.alphacompute.nativeapp.common.ipc.awaitConnectionAttempt
import android.os.SystemClock
import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.Log
import android.view.PixelCopy
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A visible pane can stay resumed while another app takes focus. Each return starts a fresh visit. */
internal class AssistantScreenVisit(
    private val reportDock: (Boolean) -> Unit = {},
    private val leave: () -> Unit,
) {
    var resumed = false
        private set
    private var top = false
    var token by mutableStateOf<Any?>(null)
        private set

    fun resume() {
        resumed = true
        update()
    }

    fun foreground(topResumed: Boolean) {
        top = topResumed
        update()
    }

    fun pause() {
        resumed = false
        foreground(false)
    }

    fun current(expected: Any?) = expected != null && expected === token

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    fun currentVoice(expected: Any?, shown: AssistantUiState, now: AssistantUiState) =
        current(expected) && shown.voiceVisit == now.voiceVisit && shown.isVoiceSheetOpen == now.isVoiceSheetOpen

    private fun update() {
        val active = resumed && top
        reportDock(active)
        if (active == (token != null)) return
        token = if (active) Any() else null
        if (!active) leave()
    }
}

// spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
private val assistantQuestions = ReplyQuestions()

internal class AssistantTask(application: Application) : AndroidViewModel(application) {
    val broker = AndroidBinderBrokerProbe(application)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(
        probe = broker,
        askBeforeActingProvider = { AlphaShareChoices.readAskBeforeActing(application) },
    )
    var local = InMemoryAssistantPersistence()
    private var draft: AssistantStore.PlainDraft? = null

    fun retainDraft(store: AssistantStore, rotating: Boolean) {
        draft = if (rotating) store.rotationDraft() else null
    }

    fun restoreDraft(store: AssistantStore, unlocked: Boolean) {
        val pending = draft ?: return
        draft = null
        if (unlocked) store.restoreRotationDraft(pending)
    }

    override fun onCleared() {
        draft = null
        transport.disconnect()
    }
}

class AssistantActivity : ScreenActionActivity<AssistantNavigationFrame>() {
    private val task by viewModels<AssistantTask>()
    private val transport get() = task.transport
    private lateinit var contextPublisher: AlphaContextPublisher
    private var database: AlphaAssistantDatabase? = null
    private var owner by mutableStateOf<ResidentSession?>(null)
    private var calendarFocus by mutableStateOf<Any?>(null)
    private var requestingMic = false
    private var pendingAgentOpen: Intent? = null
    private var opening: Job? = null
    private val broker get() = task.broker
    private var screenOff: AutoCloseable? = null
    private lateinit var voiceAccess: NativeVoiceAccess
    private lateinit var voiceBridge: AndroidSpeechVoiceBridge
    private lateinit var speechOutput: AndroidTextToSpeechOutput
    private lateinit var store: AssistantStore
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private val screenVisit = AssistantScreenVisit({ foregroundAppBar.setTopResumed(it) }, ::leaveScreen)
    private val navigation = AssistantScreenNavigation(
        { if (screenVisit.token != null) store.currentScreenState() else null },
        { store.updateComposer(it) },
        { state, value -> store.updateVoiceTranscript(state.voiceVisit, value, state) },
        ::canStartScreenThread,
        { state -> if (canStartScreenThread()) store.startNewThread(state) else null },
        ::screenRendered,
    )
    private var screenshotDecodeJob: Job? = null
    private var activeSendJob: Job? = null
    private val picker = AlphaIntentUriGrants.PendingPicker()
    private val savedScreenshots = AlphaIntentUriGrants.SavedScreenshots(AssistantScreenshotCodec.MAX_ATTACHMENTS)
    private val camera = AlphaIntentUriGrants.CameraCapture(this, "assistant_captures")

    private val voiceEntry = AlphaCrossAppIntents.VoiceEntry()

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!requestingMic || !voiceAccess.allowed()) {
            requestingMic = false
            return@registerForActivityResult
        }
        requestingMic = false
        if (granted) {
            voiceEntry.request(SystemClock.elapsedRealtime(), AlphaCrossAppIntents.isUnlocked(this))
            takeVoiceEntry()
        } else {
            openInlineVoiceMode()
        }
    }

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(AssistantScreenshotCodec.MAX_ATTACHMENTS),
    ) { uris ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (uris.isNotEmpty()) {
                decodeAndAttachPickedUris(uris)
            }
        }
    }

    private val fallbackPhotoDocsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (uris.isNotEmpty()) {
                decodeAndAttachPickedUris(uris)
            }
        }
    }

    private val filesPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            if (uris.isNotEmpty()) {
                decodeAndAttachPickedUris(uris)
            }
        }
    }

    private val takePhotoLauncher = registerForActivityResult(
        AlphaIntentUriGrants.ExplicitGrantTakePicture(),
    ) { saved ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            val (capturedUri, capturedFile) = camera.finish(saved) ?: return@deliver
            readAttachments(cleanup = { capturedFile.delete() }) { ticket ->
                val decoded = withContext(Dispatchers.IO) {
                    AssistantScreenshotCodec.decodeFromContentUri(
                        context = applicationContext,
                        uri = capturedUri,
                        fallbackIndex = 1,
                        suggestedDisplayName = capturedFile.name,
                    )
                }
                store.finishAttachmentRead(
                    ticket, listOfNotNull(decoded), if (decoded == null) "Could not attach captured photo." else null,
                )
            }
        }
    }

    private val screenshotsPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        picker.deliver(owner.takeIf { isCurrentOwner() }) {
            val data = result.data ?: return@deliver
            val collected = LinkedHashSet<Uri>()
            data.data?.let { collected += it }
            val clip = data.clipData
            if (clip != null) {
                for (index in 0 until clip.itemCount) {
                    clip.getItemAt(index)?.uri?.let { collected += it }
                }
            }
            if (collected.isNotEmpty()) {
                decodeAndAttachPickedUris(collected.toList())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        picker.restore(savedInstanceState)
        camera.restore(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "assistant")
        voiceBridge = AndroidSpeechVoiceBridge(applicationContext)
        voiceAccess = NativeVoiceAccess(this, { !isDestroyed && !isFinishing && isCurrentOwner() }) {
            voiceEntry.retire()
            requestingMic = false
            store.retireVoice(::cancelSendJob)
        }
        speechOutput = AndroidTextToSpeechOutput(applicationContext, voiceAccess::allowed)
        store = AssistantStore(
            transport = transport,
            persistence = task.local,
            voiceBridge = voiceBridge,
            speechOutput = speechOutput,
            voiceAllowed = voiceAccess::allowed,
            questions = assistantQuestions,
        )
        switchOwner(transport.ownerSession.value)
        task.restoreDraft(store, AlphaCrossAppIntents.isUnlocked(this))
        lifecycleScope.launch { transport.ownerSession.collect(::switchOwner) }
        screenOff = AlphaCrossAppIntents.onScreenOff(this) {
            store.discardShare()
            discardAgentOpen()
            cancelAttachmentRead()
            picker.begin(null)
            camera.finish(false)
            screenVisit.foreground(false)
        }
        if (shouldConsumeLaunch(intent?.flags ?: 0, restored = savedInstanceState != null)) {
            AssistantOnboardingGate.launchWelcomeIfUnconfigured(
                context = this,
                intent = intent,
                hasExistingThreads = store.uiState.value.threads.isNotEmpty(),
            )
            handleIncomingIntent(intent, coldStart = true)
        }

        setContent {
            AlphaAppTheme {
                val uiState = store.uiState.collectAsState().value
                val connectionState by transport.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { AssistantContextBuilder.fromState(uiState) }

                val visit = screenVisit.token
                val session = owner
                val revision = session?.calendarCompletionRevision?.collectAsState()?.value
                val readingNotice by store.noticeRead.collectAsState()
                val focus = calendarFocus
                LaunchedEffect(
                    visit, session, uiState.activeThreadId, uiState.confirmedRequest, uiState.canReceiveCalendar,
                    revision, readingNotice, focus,
                ) {
                    if (session == null || focus == null || readingNotice != null || !uiState.canReceiveCalendar) return@LaunchedEffect
                    store.receiveCalendar(session, {
                        focus === calendarFocus && screenVisit.current(visit) && session === owner &&
                            isCurrentOwner() && !isFinishing && !isDestroyed
                    }) { origin, current, persist -> broker.collectCalendarCompletion(session, origin, current, persist) }
                }
                val talking = uiState.voiceHoldsScreen
                DisposableEffect(visit, session, talking) {
                    val decor = window.decorView
                    decor.keepScreenOn = talking && screenVisit.current(visit) && session === owner && isCurrentOwner()
                    onDispose { decor.keepScreenOn = false }
                }
                LaunchedEffect(visit, contextSnapshot, session) {
                    if (!screenVisit.current(visit) || session !== owner || !isCurrentOwner() ||
                        !AlphaCrossAppIntents.isUnlocked(this@AssistantActivity)
                    ) return@LaunchedEffect
                    val current = store.currentScreenState() ?: return@LaunchedEffect
                    reportScreenContext(
                        contextPublisher, if (current === uiState) contextSnapshot else AssistantContextBuilder.fromState(current),
                    )
                }

                LaunchedEffect(connectionState.mode, session) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        transport.refreshRuntimeStatus()
                    }
                }

                val pendingSend = store.pendingSend
                val playback = store.playbackVisit
                fun currentEditor() = session === owner && store.currentEditor(uiState)
                fun currentVoice() = !isFinishing && !isDestroyed && currentEditor() &&
                    screenVisit.currentVoice(visit, uiState, store.uiState.value)

                AssistantScreen(
                    uiState = uiState,
                    connectionState = connectionState.forResident(session),
                    inferenceProvider = key(owner) { owner?.inferenceProvider?.collectAsState()?.value },
                    navigation = navigation,
                    keyboardViewportBottom = ::keyboardViewportBottom,
                    onSelectThread = { if (currentEditor()) store.selectThread(it) },
                    onOpenThreadsHandled = store::consumeOpenThreadsRequest,
                    onPage = { if (currentEditor()) readNoticeEdge(it) },
                    onNewThread = { if (currentEditor()) store.startNewThread() },
                    onComposerChange = { if (currentEditor()) store.editComposer(it, visit) },
                    onSendPrompt = { if (currentEditor()) submitActivePrompt(ownerVisit = visit) },
                    onStopSending = {
                        if (currentEditor() && pendingSend === store.pendingSend &&
                            uiState.attachmentRead == store.uiState.value.attachmentRead
                        ) stopActiveSend()
                    },
                    onOpenVoice = {
                        if (currentVoice() && store.uiState.value.composerRightAction == ComposerRightAction.MIC) handleVoiceMicTap()
                    },
                    onCloseVoice = { id, state -> currentVoice() && store.closeVoiceSheet(id, state) },
                    onStopVoice = { if (currentVoice()) store.stopVoiceConversation(uiState.voiceVisit, ::cancelSendJob) },
                    onInterruptVoice = { if (currentVoice()) store.interruptVoiceReply(playback) },
                    onToggleVoiceMicMuted = {
                        if (currentVoice() && uiState.isVoiceMicMuted == store.uiState.value.isVoiceMicMuted) store.toggleVoiceMicMuted()
                    },
                    onToggleSpeakerMuted = {
                        if (currentVoice() && uiState.isSpeakerMuted == store.uiState.value.isSpeakerMuted) store.toggleSpeakerMuted()
                    },
                    onVoiceTranscriptChange = { id, text ->
                        if (currentVoice() && store.uiState.value.canFillVoicePrompt) store.updateVoiceTranscript(id, text, ownerVisit = visit)
                    },
                    onSubmitVoiceTranscript = { id, text ->
                        val now = store.uiState.value
                        if (currentVoice() && now.canFillVoicePrompt && now.voiceTranscript == text) submitActiveVoiceTranscript(id, text, visit)
                    },
                    onAttachSheetOpenChange = { if (currentEditor()) store.setAttachSheetOpen(it) },
                    onPickPhotoLibrary = { if (currentEditor()) launchPhotoLibraryPicker() },
                    onTakePhoto = { if (currentEditor()) launchCameraCapture() },
                    onPickFiles = { if (currentEditor()) launchFilesPicker() },
                    onCaptureScreenshot = { if (currentEditor()) captureCurrentScreenshot() },
                    onDismissAttachmentNotice = { if (currentEditor()) store.clearAttachmentNotice() },
                    onToggleTurnSelection = { if (currentEditor()) store.toggleTurnSelection(it) },
                    onClearTurnSelection = {
                        if (currentEditor() && uiState.selectedTurnId == store.uiState.value.selectedTurnId) store.clearTurnSelection()
                    },
                    onCopyMessage = { words ->
                        currentEditor() && store.currentScreenState() === uiState && !isFinishing && !isDestroyed &&
                            AlphaClipboard.copy(this@AssistantActivity, words)
                    },
                    onReplyToTurn = { if (currentEditor()) store.startReplyToTurn(it) },
                    onClearReplyQuote = { if (currentEditor()) store.clearReplyQuote() },
                    onEditTurn = { if (currentEditor()) store.startEditingTurn(it) },
                    onCancelEditing = { if (currentEditor()) store.cancelEditing() },
                    onForkFromTurn = { if (currentEditor()) store.forkConversationFromTurn(it) },
                    onToggleReadAloud = { if (currentVoice() && playback === store.playbackVisit) store.toggleReadAloud(it) },
                    questionAvailable = { name ->
                        visit != null && readingNotice == null && store.questionAvailable(name)
                    },
                    onSelectChoice = { turn, name, index ->
                        fun currentChoice() = screenVisit.current(visit) && session === owner && isCurrentOwner() &&
                            !isFinishing && !isDestroyed && !requestingMic && !picker.pending &&
                            pendingAgentOpen == null && opening?.isActive != true && store.currentScreenState() === uiState
                        if (currentChoice()) startSend {
                            if (currentChoice()) store.answerQuestion(uiState, turn, name, index)
                        }
                    },
                    onRuntimeSheetOpenChange = change@{ open ->
                        if (!currentEditor()) return@change
                        store.setRuntimeSheetOpen(open)
                        if (open) {
                            lifecycleScope.launch { transport.refreshRuntimeStatus() }
                        }
                    },
                    onRemoveScreenshot = { if (currentEditor()) store.removeScreenshot(it) },
                    onRetryLastPrompt = {
                        if (currentEditor() && uiState.failedTurn === store.uiState.value.failedTurn) retryActivePrompt()
                    },
                )
            }
        }
    }

    private fun isCurrentOwner() = owner != null && owner === transport.ownerSession.value

    private fun switchOwner(next: ResidentSession?) {
        if (next !== transport.ownerSession.value || (owner === next && store.currentScreenState() != null)) return
        navigation.retire()
        if (owner != null) {
            discardAgentOpen()
            savedScreenshots.clear()
            activeSendJob?.cancel()
            camera.finish(false)
            voiceEntry.retire()
            requestingMic = false
            contextPublisher.clear()
        }
        owner = next
        database?.close()
        database = next?.let { AlphaAssistantDatabase(applicationContext, it) }
        task.local = InMemoryAssistantPersistence()
        store.replaceOwner(
            database?.let { SqliteAssistantPersistence(it) } ?: task.local,
            next,
            visible = screenVisit.token != null && AlphaCrossAppIntents.isUnlocked(this),
        )
        cancelAttachmentRead(discardSaved = false)
        if (!picker.ownerChanged(next)) camera.finish(false)
        importSavedScreenshots()
        takeShare()
        takeAgentOpen()
        takeVoiceEntry()
    }

    override fun currentScreen() = navigation.current()

    override fun describeScreen(state: AssistantNavigationFrame) = navigation.describe(state)

    private fun canStartScreenThread() = store.uiState.value.attachmentRead == null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!shouldConsumeLaunch(intent.flags)) return
        voiceEntry.retire()
        requestingMic = false
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        store.keepHandedOffReply()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        calendarFocus = if (hasFocus) calendarFocus ?: Any() else null
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenVisit.foreground(topResumed)
        if (topResumed) {
            takeShare()
            takeAgentOpen()
        }
    }

    private fun leaveScreen() {
        transport.retireChatTurn()
        store.retireWaitingDraft()
        store.retireReadReply()
        opening?.cancel()
        window.decorView.keepScreenOn = false
        navigation.retire()
        contextPublisher.clear()
    }

    override fun onResume() {
        super.onResume()
        screenVisit.resume()
        takeShare()
        takeAgentOpen()
    }

    override fun onPause() {
        store.discardShare()
        screenVisit.pause()
        super.onPause()
    }

    override fun onStop() {
        task.retainDraft(store, isChangingConfigurations && !isFinishing && AlphaCrossAppIntents.isUnlocked(this))
        discardAgentOpen()
        voiceEntry.retire()
        cancelAttachmentRead()
        store.stopReadAloud()
        val shouldHandoffVoice = shouldHandoffVoiceOnStop(
            isVoiceSheetOpen = store.uiState.value.isVoiceSheetOpen && voiceBridge.hasMicPermission() &&
                voiceAccess.allowed(),
            isFinishing = isFinishing,
            isChangingConfigurations = isChangingConfigurations,
        )
        val handoff = store.leaveVoiceScreen(shouldHandoffVoice) { handOffVoice("") }
        if (handoff != null && !handoff.replyPending) {
            handOffVoice(handoff.heard, handoff.finalWords)
        }
        contextPublisher.disconnect()
        super.onStop()
    }

    private fun handOffVoice(heard: String, finalWords: VoiceFinalizer.Ticket? = null) {
        val session = owner
        if (session == null || !isCurrentOwner() || !voiceBridge.hasMicPermission() ||
            !voiceAccess.allowed() || !AlphaCrossAppIntents.hasTrustedCore(this)
        ) {
            finalWords?.close()
            return
        }
        val state = store.uiState.value
        val route = state.conversationRoute
        val handoff = buildVoiceHandoffIntent("native-assistant", (route as? ConversationRoute.Existing)?.id, heard)
            .putExtra("handoff_new_conversation", route is ConversationRoute.New)
            .putExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED, state.isSpeakerMuted)
            .putExtra("handoff_owner_scope", session.ownerScope)
            .putExtra("handoff_epoch", session.epoch)
            .putExtra("requested_elapsed_ms", SystemClock.elapsedRealtime())
        finalWords?.attach(handoff)
        runCatching { checkNotNull(startForegroundService(handoff)) }
            .recoverCatching { refused ->
                Log.w(TAG, "Voice hand-off refused as a foreground start; asking the running overlay", refused)
                checkNotNull(startService(handoff))
            }
            .onSuccess { finalWords?.onDispatched() }
            .onFailure {
                finalWords?.close()
                Log.w(TAG, "Voice hand-off to Core failed", it)
            }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        picker.save(outState)
        camera.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        discardAgentOpen()
        if (::voiceAccess.isInitialized) voiceAccess.close()
        screenOff?.close()
        if (isFinishing) camera.finish(false)
        cancelAttachmentRead()
        cancelSendJob()
        contextPublisher.close()
        owner = null
        store.release()
        database?.close()
        super.onDestroy()
    }

    private fun submitActivePrompt(explicitPrompt: String? = null, fromVoice: Boolean = false, ownerVisit: Any? = null) {
        startSend {
            store.submitPrompt(explicitPrompt = explicitPrompt, fromVoice = fromVoice) {
                ownerVisit?.takeIf { screenVisit.current(it) && isCurrentOwner() && !isFinishing && !isDestroyed }
            }
        }
    }

    private fun startSend(send: suspend () -> Unit) {
        if (!requireOwner() || !AlphaCrossAppIntents.isUnlocked(this) || store.uiState.value.isSending || !canStartScreenThread()) return
        activeSendJob?.cancel()
        activeSendJob = lifecycleScope.launch {
            try {
                send()
            } finally {
                if (activeSendJob === coroutineContext[Job]) activeSendJob = null
            }
        }
    }

    private fun submitActiveVoiceTranscript(visit: Long, transcript: String, ownerVisit: Any?) {
        val state = store.uiState.value
        if (state.voiceVisit == visit && state.isVoiceSheetOpen) {
            submitActivePrompt(explicitPrompt = transcript, fromVoice = true, ownerVisit = ownerVisit)
        }
    }

    private fun retryActivePrompt() {
        if (requireOwner() && AlphaCrossAppIntents.isUnlocked(this) && canStartScreenThread()) store.retryLastPrompt()
    }

    private fun stopActiveSend() {
        if (store.uiState.value.attachmentRead != null) {
            cancelAttachmentRead()
            return
        }
        cancelSendJob()
        store.cancelSending()
    }

    private fun cancelSendJob() {
        val job = activeSendJob
        activeSendJob = null
        job?.cancel()
    }

    override fun onPostResume() {
        super.onPostResume()
        takeVoiceEntry()
    }

    private fun takeVoiceEntry() {
        if (screenVisit.resumed && isCurrentOwner() && voiceEntry.take(SystemClock.elapsedRealtime(), AlphaCrossAppIntents.isUnlocked(this)) &&
            !store.uiState.value.isVoiceSheetOpen && !store.uiState.value.isSending
        ) handleVoiceMicTap()
    }

    private fun requireOwner(): Boolean {
        if (isCurrentOwner()) return true
        store.setAttachmentNotice("Reconnect to Alpha before continuing.")
        return false
    }

    private fun handleVoiceMicTap() {
        if (!requireOwner() || !canStartScreenThread() || !voiceAccess.allowed()) return
        if (!voiceBridge.hasMicPermission()) {
            requestingMic = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            openInlineVoiceMode()
        }
    }

    private fun openInlineVoiceMode() {
        val source = screenVisit.token
        store.openVoiceSheet { visit, finalSpoken ->
            submitActiveVoiceTranscript(visit, finalSpoken, source)
        }
    }

    private fun launchPhotoLibraryPicker() {
        if (!requireOwner()) return
        store.setAttachSheetOpen(false)
        if (store.uiState.value.remainingAttachmentSlots <= 0) {
            store.setAttachmentNotice("Up to ${AssistantScreenshotCodec.MAX_ATTACHMENTS} files can be attached.")
            return
        }
        picker.begin(owner)
        val launched = runCatching {
            if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            } else {
                fallbackPhotoDocsLauncher.launch(arrayOf("image/*"))
            }
            true
        }.getOrDefault(false)
        if (!launched) {
            picker.begin(null)
            store.setAttachmentNotice("Photo library is unavailable on this device.")
        }
    }

    private fun launchCameraCapture() {
        if (!requireOwner()) return
        store.setAttachSheetOpen(false)
        if (store.uiState.value.remainingAttachmentSlots <= 0) {
            store.setAttachmentNotice("Up to ${AssistantScreenshotCodec.MAX_ATTACHMENTS} files can be attached.")
            return
        }
        picker.begin(owner)
        if (!camera.launch { takePhotoLauncher.launch(it) }) {
            picker.begin(null)
            camera.finish(false)
            store.setAttachmentNotice("Camera app is unavailable on this device.")
        }
    }

    private fun launchFilesPicker() {
        if (!requireOwner()) return
        store.setAttachSheetOpen(false)
        if (store.uiState.value.remainingAttachmentSlots <= 0) {
            store.setAttachmentNotice("Up to ${AssistantScreenshotCodec.MAX_ATTACHMENTS} files can be attached.")
            return
        }
        picker.begin(owner)
        val launched = runCatching {
            filesPickerLauncher.launch(AssistantScreenshotCodec.ACCEPTED_FILE_PICKER_MIMES)
            true
        }.getOrDefault(false)
        if (!launched) {
            picker.begin(null)
            store.setAttachmentNotice("File picker is unavailable on this device.")
        }
    }

    private fun cancelAttachmentRead(discardSaved: Boolean = true) {
        if (discardSaved) savedScreenshots.clear()
        screenshotDecodeJob?.cancel()
        screenshotDecodeJob = null
        store.cancelAttachmentRead()
    }

    private fun readAttachments(cleanup: () -> Unit = {}, read: suspend (AttachmentRead) -> Unit) {
        val ticket = store.beginAttachmentRead()
        if (ticket == null) {
            cleanup()
            return
        }
        screenshotDecodeJob = lifecycleScope.launch {
            try {
                read(ticket)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (store.uiState.value.attachmentRead == ticket) savedScreenshots.clear()
                store.finishAttachmentRead(ticket, emptyList(), "Could not read the attachment.")
            } finally {
                store.cancelAttachmentRead(ticket)
            }
        }.also { job -> job.invokeOnCompletion { cleanup() } }
    }

    private suspend fun copyWindow(): Bitmap? {
        val decor = window.decorView
        if (decor.width <= 0 || decor.height <= 0) return null
        val bitmap = createBitmap(decor.width, decor.height)
        return suspendCancellableCoroutine { pending ->
            try {
                PixelCopy.request(window, bitmap, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        pending.resume(bitmap) { _, value, _ -> value?.recycle() }
                    } else {
                        bitmap.recycle()
                        pending.resume(null)
                    }
                }, Handler(Looper.getMainLooper()))
            } catch (_: RuntimeException) {
                bitmap.recycle()
                pending.resume(null)
            }
        }
    }

    private fun captureCurrentScreenshot() {
        val visit = screenVisit.token
        fun canCopyWindow() = screenVisit.current(visit) && !isFinishing && !isDestroyed &&
            isCurrentOwner() && AlphaCrossAppIntents.isUnlocked(this)
        store.setAttachSheetOpen(false)
        if (!requireOwner() || !canCopyWindow()) return
        readAttachments { ticket ->
            delay(220)
            if (!canCopyWindow()) return@readAttachments
            val bitmap = copyWindow()
            if (bitmap == null) {
                if (canCopyWindow()) launchScreenshotsFolderPicker()
                return@readAttachments
            }
            val encoded = try {
                if (!canCopyWindow()) return@readAttachments
                withContext(Dispatchers.IO) {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    AssistantScreenshotCodec.encodeBitmap(bitmap = bitmap, displayName = "Screenshot_$stamp.jpg")
                }
            } finally {
                bitmap.recycle()
            }
            if (canCopyWindow()) {
                store.finishAttachmentRead(
                    ticket, listOfNotNull(encoded), if (encoded == null) "Could not encode captured screenshot." else null,
                )
            }
        }
    }

    private fun launchScreenshotsFolderPicker() {
        if (!requireOwner()) return
        picker.begin(owner)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                "content://com.android.externalstorage.documents/document/primary%3APictures%2FScreenshots".toUri(),
            )
        }
        val launched = runCatching {
            screenshotsPickerLauncher.launch(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            picker.begin(null)
            store.setAttachmentNotice("Screenshot capture is unavailable on this device.")
        }
    }

    private fun decodeAndAttachPickedUris(uris: List<Uri>, suggestedDisplayName: String? = null, shareVisit: Any? = null) {
        if (uris.isEmpty()) return
        val remaining = store.uiState.value.remainingAttachmentSlots
        if (remaining <= 0) {
            store.setAttachmentNotice("Up to ${AssistantScreenshotCodec.MAX_ATTACHMENTS} files can be attached.")
            return
        }
        val existing = store.uiState.value.attachedScreenshots
        val capped = uris.take(remaining)
        readAttachments { ticket ->
            val decoded = withContext(Dispatchers.IO) {
                AssistantScreenshotCodec.decodeBatch(existing, capped.size) { index, limit ->
                    ensureActive()
                    AssistantScreenshotCodec.decodeAttachmentFromContentUri(
                        context = applicationContext,
                        uri = capped[index],
                        fallbackIndex = index + 1,
                        suggestedDisplayName = suggestedDisplayName,
                        maxRawBytes = limit,
                    )
                }
            }
            if (shareVisit != null &&
                (!screenVisit.current(shareVisit) || !isCurrentOwner() || !AlphaCrossAppIntents.isUnlocked(this))
            ) return@readAttachments
            val notice = when {
                decoded.size < capped.size -> "Some files could not be attached (duplicate, unsupported or over limit)."
                uris.size > remaining -> "Up to ${AssistantScreenshotCodec.MAX_ATTACHMENTS} files can be attached."
                else -> null
            }
            store.finishAttachmentRead(ticket, decoded, notice)
        }
    }

    private fun discardAgentOpen() {
        opening?.cancel()
        opening = null
        val pending = pendingAgentOpen ?: return
        pendingAgentOpen = null
        AlphaNativeAgentOpenActivity.consumeHandoff(pending, null)
            ?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
    }

    // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
    private fun readNoticeEdge(edge: String) {
        val visit = screenVisit.token ?: return
        val session = owner ?: return
        if (!isCurrentOwner() || !AlphaCrossAppIntents.isUnlocked(this)) return
        discardAgentOpen()
        opening = lifecycleScope.launch {
            AssistantAgentOpenHandler.page(store, edge, broker, session) {
                screenVisit.current(visit) && session === owner && isCurrentOwner() &&
                    AlphaCrossAppIntents.isUnlocked(this@AssistantActivity)
            }
        }
    }

    private fun takeAgentOpen() {
        val pending = pendingAgentOpen ?: return
        val visit = screenVisit.token ?: return
        val session = owner ?: return
        if (!isCurrentOwner()) return
        pendingAgentOpen = null
        val verified = AlphaNativeAgentOpenActivity.consumeHandoff(pending, session) ?: return
        opening = lifecycleScope.launch {
            try {
                AssistantAgentOpenHandler.awaitNoticeComposer(store, verified)
                AssistantAgentOpenHandler.open(store, verified, broker, session) {
                    screenVisit.current(visit) && session === owner && isCurrentOwner() &&
                        AlphaCrossAppIntents.isUnlocked(this@AssistantActivity) && canStartScreenThread()
                }
            } finally {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            }
        }
    }

    private fun takeShare() {
        val visit = screenVisit.token ?: return
        if (!store.waitingForShare) return
        val share = store.takeShare(SystemClock.elapsedRealtime(), AlphaCrossAppIntents.isUnlocked(this)) ?: return
        val files = share.imageUris + share.nonImageUris
        if (!share.blockedSelfCapture && files.isNotEmpty()) {
            decodeAndAttachPickedUris(files.map { it.toUri() }, share.suggestedDisplayName, visit)
        }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    private fun importSavedScreenshots() {
        val session = owner ?: return
        if (!savedScreenshots.pending || !isCurrentOwner() || store.uiState.value.attachmentRead != null) return
        if (!store.uiState.value.canAddSavedScreenshot(false) || !AlphaCrossAppIntents.isUnlocked(this)) {
            savedScreenshots.clear()
            return
        }
        store.setAttachSheetOpen(false)
        readAttachments { ticket ->
            while (savedScreenshots.pending) {
                val image = savedScreenshots.next(this@AssistantActivity, session, SystemClock.elapsedRealtime())
                if (image == null) {
                    store.setAttachmentNotice("Could not add the screenshot to this draft.")
                    break
                }
                val existing = store.uiState.value.attachedScreenshots
                val decoded = withContext(Dispatchers.IO) {
                    AssistantScreenshotCodec.decodeBatch(existing, 1) { _, limit ->
                        AssistantScreenshotCodec.decodeFromContentUri(
                            applicationContext, image, fallbackIndex = existing.size + 1,
                            maxRawBytes = minOf(AssistantScreenshotCodec.MAX_ENCODED_RAW_BYTES, limit),
                        )
                    }
                }
                if (store.currentScreenState()?.attachmentRead != ticket || session !== owner) return@readAttachments
                if (!AlphaCrossAppIntents.isUnlocked(this) || !savedScreenshots.finish(image, session)) {
                    savedScreenshots.clear()
                    return@readAttachments
                }
                if (decoded.isEmpty()) store.setAttachmentNotice("Could not attach the screenshot.")
                else store.attachScreenshots(decoded)
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?, coldStart: Boolean = false) {
        store.discardShare()
        discardAgentOpen()
        if (intent == null) return
        if (intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN) {
            pendingAgentOpen = intent
            takeAgentOpen()
            return
        }
        if (!AlphaCrossAppIntents.isUnlocked(this)) return
        if (AlphaIntentUriGrants.isSavedScreenshot(packageName, intent)) {
            setIntent(Intent())
            val state = store.currentScreenState()
            if (state == null || picker.pending || !state.canAddSavedScreenshot(savedScreenshots.pending) ||
                !savedScreenshots.offer(
                    this, intent, owner, if (coldStart) broker.firstOwner else null,
                    state.attachedScreenshots.map { it.sourceUri },
                    SystemClock.elapsedRealtime(),
                )
            ) {
                store.setAttachmentNotice("Could not add the screenshot to this draft.")
            } else if (coldStart && owner == null) {
                val ticket = store.beginAttachmentRead(waitingForOwner = true)
                if (ticket == null) {
                    savedScreenshots.clear()
                    return
                }
                lifecycleScope.launch {
                    transport.awaitConnectionAttempt {
                        screenVisit.token != null && store.currentScreenState()?.attachmentRead === ticket &&
                            savedScreenshots.pending && AlphaCrossAppIntents.isUnlocked(this@AssistantActivity)
                    }
                }
                lifecycleScope.launch {
                    if (savedScreenshots.awaitExpiry()) {
                        store.finishAttachmentRead(ticket, emptyList(), "Reconnect to Alpha, then share again.")
                    }
                }
            } else importSavedScreenshots()
            return
        }
        if (savedScreenshots.pending) return
        val explicitPrompt = intent.getStringExtra(EXTRA_PROMPT)
            ?: intent.getStringExtra(EXTRA_OVERLAY_INITIAL_QUERY)
        val streamUris = extractStreamUris(intent)
        val isShare = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE ||
            intent.action == AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT
        if (!isShare && streamUris.isNotEmpty()) {
            store.setAttachmentNotice("This attachment could not be opened.")
            return
        }
        val startVoice = !isShare && AlphaCrossAppIntents.isTrustedAsk(this, intent) &&
            (intent.getBooleanExtra(EXTRA_START_VOICE, false) || intent.getBooleanExtra(EXTRA_OVERLAY_START_VOICE, false))
        if ((isShare || !explicitPrompt.isNullOrBlank() || startVoice) &&
            !store.uiState.value.canChangeThread
        ) {
            store.setAttachmentNotice("Finish the current message before starting another.")
            return
        }
        if (isShare) {
            val share = AssistantShareIntentParser.extractSharePayload(
                action = intent.action,
                mimeType = intent.type,
                subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
                text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
                streamUris = streamUris,
                sourcePackage = intent.getStringExtra(AssistantScreenshotCodec.EXTRA_SCREENSHOT_SOURCE_PACKAGE),
                alternateSourcePackage = intent.getStringExtra(AssistantScreenshotCodec.EXTRA_ALTERNATE_SOURCE_PACKAGE),
            )
            if (share == null || share.blockedSelfCapture ||
                !AlphaIntentUriGrants.canReadSharedMedia(this, intent, share.imageUris + share.nonImageUris) ||
                (streamUris.isNotEmpty() && share.imageUris.isEmpty() && share.nonImageUris.isEmpty())
            ) {
                store.setAttachmentNotice("This attachment could not be opened.")
                return
            }
            if (store.stageShare(share, SystemClock.elapsedRealtime(), coldStart)) {
                takeShare()
                if (store.waitingForShare) lifecycleScope.launch {
                    delay(ASSISTANT_SHARE_WAIT_MS)
                    store.expireShare(SystemClock.elapsedRealtime())
                }
            }
            return
        }
        if (!explicitPrompt.isNullOrBlank()) {
            if (requireOwner()) store.applySharedDraft(explicitPrompt)
            return
        }
        if (startVoice) {
            voiceEntry.request(SystemClock.elapsedRealtime(), AlphaCrossAppIntents.isUnlocked(this))
            takeVoiceEntry()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUris(intent: Intent): List<String> {
        val collected = LinkedHashSet<String>()
        when (intent.action) {
            Intent.ACTION_SEND, AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (uri != null) collected += uri.toString()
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

    companion object {
        private const val TAG = "AlphaAssistant"
        const val EXTRA_PROMPT: String = "prompt"
        const val EXTRA_OVERLAY_INITIAL_QUERY: String = "alpha.overlay.initialQuery"
        const val EXTRA_START_VOICE: String = "start_voice"
        const val EXTRA_OVERLAY_START_VOICE: String = "alpha.overlay.startVoice"
        const val ACTION_HANDOFF_VOICE: String = "ai.alphacompute.alphaphone.action.HANDOFF_VOICE"
        const val EXTRA_HANDOFF_SOURCE: String = "handoff_source"
        const val EXTRA_HANDOFF_CONVERSATION: String = "handoff_conversation"
        const val EXTRA_HANDOFF_HEARD: String = "handoff_heard"
        const val CORE_PACKAGE: String = "ai.alphacompute.alphaphone"
        const val CORE_OVERLAY_SERVICE: String = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService"

        internal fun shouldConsumeLaunch(flags: Int, restored: Boolean = false): Boolean =
            !restored && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

        internal fun shouldHandoffVoiceOnStop(
            isVoiceSheetOpen: Boolean,
            isFinishing: Boolean,
            isChangingConfigurations: Boolean,
        ): Boolean = isVoiceSheetOpen && !isFinishing && !isChangingConfigurations

        internal fun buildVoiceHandoffIntent(source: String, conversation: String?, heard: String): Intent =
            Intent(ACTION_HANDOFF_VOICE)
                .setClassName(CORE_PACKAGE, CORE_OVERLAY_SERVICE)
                .putExtra(EXTRA_HANDOFF_SOURCE, source)
                .putExtra(EXTRA_HANDOFF_CONVERSATION, conversation.orEmpty())
                .putExtra(EXTRA_HANDOFF_HEARD, heard)
    }
}
