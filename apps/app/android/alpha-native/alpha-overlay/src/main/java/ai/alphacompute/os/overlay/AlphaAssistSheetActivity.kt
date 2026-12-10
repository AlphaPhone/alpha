package ai.alphacompute.os.overlay

import android.Manifest
import android.app.KeyguardManager
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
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
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.ui.assist.AssistSheetScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import ai.alphacompute.os.overlay.voice.OverlayVoiceController
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure native Android 16 system assistant translucent bottom sheet activity.
 * Handles `android.intent.action.ASSIST`, `ai.alphacompute.alphaphone.TEXT_ASK`,
 * [AlphaQuickSettingsTileService] launches, and direct launcher invocation ("Ask Alpha").
 */
class AlphaAssistSheetActivity : ComponentActivity() {

    private var sheetState by mutableStateOf(AssistSheetState.defaultState())
    private val ownerComposer = OwnerComposerVisit()
    private var topResumed = false
    private lateinit var receiptStore: OverlayReceiptStore
    private lateinit var agentClient: AlphaOverlayAgentClient
    private lateinit var voiceController: OverlayVoiceController
    private var seeScreenObserver: ContentObserver? = null
    private var connectionObserverJob: Job? = null
    private var activeChatJob: Job? = null
    private val attachmentDecodeJobs = mutableSetOf<Job>()
    private var historyForFreshConversation: List<AssistTurn>? = null
    private var pendingInitialPrompt: String? = null
    private var ttsEngine: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private var pendingReadAloud: Pair<Int, String>? = null
    private var pendingCameraFile: File? = null
    private var pendingCameraUri: Uri? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            voiceController.startIfPermitted()
        } else {
            voiceController.toggle()
        }
    }

    private val photoLibraryLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(ScreenshotAttachmentCodec.MAX_ATTACHMENTS),
    ) { uris ->
        if (uris.isNotEmpty()) {
            decodeAndAttachFiles(uris.map { it.toString() })
        }
    }

    private val takeFullPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { saved ->
        val capturedUri = pendingCameraUri
        val capturedFile = pendingCameraFile
        pendingCameraUri = null
        pendingCameraFile = null
        if (saved && capturedUri != null && capturedFile != null && capturedFile.exists() && capturedFile.length() > 0L) {
            decodeCapturedCameraFile(capturedUri, capturedFile)
        } else {
            runCatching { capturedFile?.delete() }
        }
    }

    private val takePhotoPreviewLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicturePreview(),
    ) { bitmap: Bitmap? ->
        if (bitmap != null) {
            encodeCapturedBitmap(bitmap)
        }
    }

    private val openFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            decodeAndAttachFiles(uris.map { it.toString() })
        }
    }

    private val screenshotPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        receiptStore = OverlayReceiptStore.create(this)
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
            },
            onPartialTranscript = { partial ->
                ownerComposer.retire()
                sheetState = AssistSheetReducer.setVoicePhase(
                    AssistSheetReducer.updateComposer(sheetState, partial),
                    sheetState.voicePhase,
                    partial,
                )
            },
            onFinalTranscript = { finalTranscript ->
                submitAndPersist(finalTranscript)
            },
        )

        sheetState = AssistSheetReducer.setSeeScreenEnabled(
            sheetState,
            SeeScreenPreferenceSync.readSeeScreenEnabled(this),
        )

        receiptStore.loadTurns()?.let { persisted ->
            sheetState = AssistSheetReducer.withLoadedTurns(sheetState, persisted)
        }

        applyIncomingIntent(intent)

        setContent {
            AlphaOverlayTheme {
                val usesLightSurface = LocalAlphaDarkTheme.current == false
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView)
                        .isAppearanceLightNavigationBars = usesLightSurface
                }
                AssistSheetScreen(
                    state = sheetState,
                    onComposerChanged = { text -> sheetState = ownerComposer.edit(sheetState, text) },
                    onSubmitPrompt = ::submitOwnerComposer,
                    onToggleVoice = {
                        handleVoiceToggle()
                    },
                    onPauseVoice = {
                        voiceController.pause()
                    },
                    onResumeVoice = {
                        if (voiceController.isSystemSpeechAvailable() && !voiceController.hasRecordAudioPermission()) {
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            voiceController.resume()
                        }
                    },
                    onStopVoice = {
                        voiceController.stop()
                        sheetState = AssistSheetReducer.stopVoice(sheetState)
                    },
                    onInterruptSpeaking = {
                        handleInterruptSpeakingAndListen()
                    },
                    onToggleSpeakerMuted = {
                        val next = AssistSheetReducer.toggleSpeakerMuted(sheetState)
                        sheetState = next
                        if (next.isSpeakerMuted) {
                            stopReadAloud()
                        }
                    },
                    onStopSending = {
                        cancelInFlightTurn()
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
                        sheetState = AssistSheetReducer.dismissMessageActions(sheetState)
                    },
                    onQuoteMessage = { text ->
                        sheetState = AssistSheetReducer.quoteMessage(sheetState, text)
                    },
                    onClearReplyQuote = {
                        sheetState = AssistSheetReducer.clearReplyQuote(sheetState)
                    },
                    onCopyMessage = { text ->
                        copyTextToClipboard(text)
                        sheetState = AssistSheetReducer.dismissMessageActions(sheetState)
                    },
                    onEditMessage = { turnId ->
                        sheetState = AssistSheetReducer.startEditingTurn(sheetState, turnId)
                    },
                    onCancelEditing = {
                        sheetState = AssistSheetReducer.cancelEditing(sheetState)
                    },
                    onReadAloudTurn = { turnId ->
                        handleReadAloudToggle(turnId)
                    },
                    onForkFromTurn = { turnId, includeAssistantReply ->
                        handleForkConversation(turnId, includeAssistantReply)
                    },
                    onOpenCard = { card ->
                        if (OverlayRichTextParser.launchCardAction(this@AlphaAssistSheetActivity, card)) {
                            finish()
                        }
                    },
                    onSelectChoice = { value ->
                        if (value.isNotBlank() && !sheetState.isSending) {
                            submitAndPersist(value, SubmissionOrigin.Owner)
                        }
                    },
                    onRetryTurn = { turnId ->
                        retryFailedTurn(turnId)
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
        val bindStarted = agentClient.bind()
        connectionObserverJob?.cancel()
        connectionObserverJob = lifecycleScope.launch {
            agentClient.connected.collect { isConnected ->
                sheetState = AssistSheetReducer.setBrokerConnected(sheetState, isConnected)
                if (isConnected) {
                    val queued = pendingInitialPrompt
                    if (queued != null) {
                        pendingInitialPrompt = null
                        submitAndPersist(queued, SubmissionOrigin.Launch)
                    }
                }
            }
        }
        if (!bindStarted) {
            val queued = pendingInitialPrompt
            if (queued != null) {
                pendingInitialPrompt = null
                submitAndPersist(queued, SubmissionOrigin.Launch)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sheetState = AssistSheetReducer.setSeeScreenEnabled(
            sheetState,
            SeeScreenPreferenceSync.readSeeScreenEnabled(this),
        )
    }

    override fun onStop() {
        topResumed = false
        ownerComposer.retire()
        SeeScreenPreferenceSync.unregisterObserver(this, seeScreenObserver)
        seeScreenObserver = null
        connectionObserverJob?.cancel()
        connectionObserverJob = null
        stopReadAloud()
        attachmentDecodeJobs.toList().forEach { it.cancel() }
        attachmentDecodeJobs.clear()
        val shouldHandoffVoice = shouldHandoffVoiceOnStop(
            isVoiceListening = sheetState.isVoiceListening || sheetState.voicePhase == OverlayVoiceUiPhase.LISTENING,
            isFinishing = isFinishing,
            isChangingConfigurations = isChangingConfigurations,
        )
        voiceController.stop()
        if (shouldHandoffVoice) {
            handoffVoiceToPersistentOverlay()
        }
        val turn = activeChatJob
        if (turn?.isActive == true) {
            turn.invokeOnCompletion { mainHandler.post { if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) agentClient.unbind() } }
        } else {
            agentClient.unbind()
        }
        super.onStop()
    }

    private fun cancelInFlightTurn(reason: String = "Stopped.") {
        if (activeChatJob?.isActive == true) {
            activeChatJob?.cancel()
            val pendingTurn = sheetState.turns.lastOrNull { it.isPending }
            if (pendingTurn != null) {
                sheetState = AssistSheetReducer.failSubmission(
                    sheetState,
                    pendingTurn.id,
                    reason,
                )
            } else if (sheetState.isSending) {
                sheetState = sheetState.copy(isSending = false, voicePhase = OverlayVoiceUiPhase.IDLE)
            }
        }
        activeChatJob = null
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(isTopResumedActivity)
        if (!topResumed) ownerComposer.retire()
    }

    private fun handoffVoiceToPersistentOverlay() {
        runCatching {
            startForegroundService(buildVoiceHandoffIntent("alpha-overlay"))
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (::voiceController.isInitialized) {
            voiceController.release()
        }
        pendingReadAloud = null
        runCatching { pendingCameraFile?.delete() }
        pendingCameraFile = null
        pendingCameraUri = null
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
        if (!sheetState.canAttachMore) return
        val launched = runCatching {
            photoLibraryLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching { openFilesLauncher.launch(arrayOf("image/*")) }
        }
    }

    private fun launchTakePhotoPicker() {
        if (!sheetState.canAttachMore) return
        val fullResLaunched = runCatching {
            val dir = File(cacheDir, "overlay-camera").apply { mkdirs() }
            val tempFile = File(dir, "capture_${UUID.randomUUID()}.jpg")
            val outputUri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                tempFile,
            )
            pendingCameraFile?.let { runCatching { it.delete() } }
            pendingCameraFile = tempFile
            pendingCameraUri = outputUri
            takeFullPhotoLauncher.launch(outputUri)
            true
        }.getOrDefault(false)
        if (!fullResLaunched) {
            runCatching { pendingCameraFile?.delete() }
            pendingCameraFile = null
            pendingCameraUri = null
            runCatching { takePhotoPreviewLauncher.launch(null) }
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
        if (!sheetState.canAttachMore) return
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
        }
    }

    private fun launchScreenshotPicker() {
        if (!sheetState.canAttachMore) return
        if (!sheetState.seeScreenEnabled || sheetState.activeContext?.isSensitive == true) return
        val pickerIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3APictures%2FScreenshots"),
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

    private fun copyTextToClipboard(text: String) {
        if (text.isBlank()) return
        runCatching {
            val manager = getSystemService(ClipboardManager::class.java) ?: return
            manager.setPrimaryClip(ClipData.newPlainText("Ask Alpha", text))
        }
    }

    private fun handleForkConversation(turnId: Int, includeAssistantReply: Boolean) {
        cancelInFlightTurn("Switched to a new chat.")
        stopReadAloud()
        agentClient.resetConversation()
        val forked = AssistSheetReducer.forkConversationFromTurn(
            state = sheetState,
            turnId = turnId,
            includeAssistantReply = includeAssistantReply,
        )
        sheetState = forked
        val persistable = forked.turns.filter { !it.isPending && !it.isError }
        historyForFreshConversation = persistable
        if (persistable.isNotEmpty()) {
            receiptStore.saveTurns(persistable)
        } else {
            receiptStore.clear()
        }
    }

    private fun handleReadAloudToggle(turnId: Int) {
        if (sheetState.readingAloudTurnId == turnId) {
            stopReadAloud()
            return
        }
        val turn = sheetState.turns.firstOrNull { it.id == turnId } ?: return
        val answer = OverlayRichTextParser.toSpokenText(turn.answer).ifBlank { turn.answer.trim() }
        if (answer.isEmpty() || sheetState.isSpeakerMuted) {
            sheetState = AssistSheetReducer.dismissMessageActions(sheetState)
            return
        }
        sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, turnId)
        speakAnswer(turnId, answer)
    }

    private fun speakAnswer(turnId: Int, text: String) {
        if (isDestroyed || isFinishing) {
            pendingReadAloud = null
        runCatching { pendingCameraFile?.delete() }
        pendingCameraFile = null
        pendingCameraUri = null
            sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
            return
        }
        val existing = ttsEngine
        if (existing != null && ttsReady) {
            speakWithEngine(existing, turnId, text)
            return
        }
        pendingReadAloud = turnId to text
        if (existing == null) {
            var createdEngine: TextToSpeech? = null
            createdEngine = TextToSpeech(applicationContext) { status ->
                mainHandler.post {
                    val activeEngine = ttsEngine
                    if (isDestroyed || isFinishing || activeEngine == null || activeEngine !== createdEngine) {
                        pendingReadAloud = null
        runCatching { pendingCameraFile?.delete() }
        pendingCameraFile = null
        pendingCameraUri = null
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

                                override fun onDone(utteranceId: String?) {
                                    clearReadAloudIfMatching(utteranceId)
                                }

                                @Suppress("OVERRIDE_DEPRECATION")
                                override fun onError(utteranceId: String?) {
                                    clearReadAloudIfMatching(utteranceId)
                                }

                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    clearReadAloudIfMatching(utteranceId)
                                }
                            },
                        )
                        val queued = pendingReadAloud
                        pendingReadAloud = null
        runCatching { pendingCameraFile?.delete() }
        pendingCameraFile = null
        pendingCameraUri = null
                        if (queued != null && sheetState.readingAloudTurnId == queued.first && !sheetState.isSpeakerMuted) {
                            speakWithEngine(activeEngine, queued.first, queued.second)
                        } else if (queued != null) {
                            sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
                        }
                    } else {
                        ttsReady = false
                        pendingReadAloud = null
        runCatching { pendingCameraFile?.delete() }
        pendingCameraFile = null
        pendingCameraUri = null
                        ttsEngine = null
                        runCatching { activeEngine.shutdown() }
                        sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
                    }
                }
            }
            ttsEngine = createdEngine
        }
    }

    private fun speakWithEngine(engine: TextToSpeech, turnId: Int, text: String) {
        if (isDestroyed || isFinishing || ttsEngine !== engine) {
            sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
            return
        }
        val utteranceId = "turn-$turnId"
        val result = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result == TextToSpeech.ERROR) {
            sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
        }
    }

    private fun clearReadAloudIfMatching(utteranceId: String?) {
        runOnUiThread {
            if (isDestroyed || isFinishing) return@runOnUiThread
            val expected = sheetState.readingAloudTurnId?.let { "turn-$it" }
            if (expected != null && (utteranceId == null || utteranceId == expected)) {
                sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
            }
        }
    }

    private fun stopReadAloud() {
        pendingReadAloud = null
        runCatching { pendingCameraFile?.delete() }
        pendingCameraFile = null
        pendingCameraUri = null
        ttsEngine?.let { engine ->
            runCatching { engine.stop() }
        }
        if (sheetState.readingAloudTurnId != null) {
            sheetState = AssistSheetReducer.setReadingAloudTurn(sheetState, null)
        }
    }

    private fun handleInterruptSpeakingAndListen() {
        stopReadAloud()
        val outcome = resolveBargeInOutcome(
            state = sheetState,
            speechAvailable = voiceController.isSystemSpeechAvailable(),
            hasAudioPermission = voiceController.hasRecordAudioPermission(),
        )
        sheetState = outcome.nextState
        when (outcome.action) {
            BargeInVoiceAction.REQUEST_AUDIO_PERMISSION ->
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            BargeInVoiceAction.START_LISTENING ->
                voiceController.startIfPermitted()
        }
    }

    private fun handleVoiceToggle() {
        ownerComposer.retire()
        stopReadAloud()
        if (sheetState.isVoiceListening) {
            voiceController.stop()
            return
        }
        if (voiceController.isSystemSpeechAvailable() && !voiceController.hasRecordAudioPermission()) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            voiceController.toggle()
        }
    }

    private fun submitOwnerComposer() {
        when (val submission = ownerComposer.submit(sheetState, ::isLocalComposerForeground)) {
            OwnerComposerVisit.Submission.Send -> submitAndPersist(sheetState.composerText)
            is OwnerComposerVisit.Submission.KeepDraft -> sheetState = submission.state
        }
    }

    private fun isLocalComposerForeground(): Boolean {
        if (!topResumed || !hasWindowFocus() || isFinishing || isDestroyed ||
            pendingInitialPrompt != null || attachmentDecodeJobs.any { it.isActive }
        ) return false
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return false
        return !keyguard.isDeviceLocked && !keyguard.isKeyguardLocked
    }

    private fun hideSoftKeyboard() {
        currentFocus?.clearFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        WindowCompat.getInsetsController(window, window.decorView)
            .hide(WindowInsetsCompat.Type.ime())
    }

    private fun submitAndPersist(prompt: String, origin: SubmissionOrigin = SubmissionOrigin.Owner) {
        hideSoftKeyboard()
        ownerComposer.retire()
        stopReadAloud()
        val before = sheetState
        val started = when (val submission = AssistSheetReducer.beginSubmission(before, prompt, origin)) {
            null -> return
            is Submission.Local -> {
                sheetState = submission.state
                return
            }
            is Submission.Broker -> submission
        }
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
            agentClient.resetConversation()
            val rewoundPersistable = pendingState.turns.filter { !it.isPending && !it.isError }
            historyForFreshConversation = rewoundPersistable
            if (rewoundPersistable.isEmpty()) {
                receiptStore.clear()
            } else {
                receiptStore.saveTurns(rewoundPersistable)
            }
        }
        val seededHistory = historyForFreshConversation
        val resolvedPrompt = seededHistory
            ?.let { AssistSheetReducer.formatPromptWithHistory(it, quotedPrompt) }
            ?: quotedPrompt
        sheetState = pendingState
        activeChatJob?.cancel()
        activeChatJob = lifecycleScope.launch {
            val outcome = if (images.isNotEmpty()) {
                agentClient.sendChat(
                    prompt = resolvedPrompt,
                    activeContext = activeContext,
                    sharedAttachments = attachments,
                    images = images,
                    nextSnapId = sheetState.nextSnapId,
                )
            } else {
                agentClient.sendChat(
                    prompt = resolvedPrompt,
                    activeContext = activeContext,
                    sharedAttachments = attachments,
                    nextSnapId = sheetState.nextSnapId,
                )
            }
            if (outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success && historyForFreshConversation === seededHistory) {
                historyForFreshConversation = null
            }
            val settled = when (outcome) {
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success ->
                    AssistSheetReducer.completeSubmission(sheetState, turnId, outcome.reply)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.reason)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.message, outcome.action)
            }
            sheetState = settled
            val persistable = settled.turns.filter { !it.isPending && !it.isError && !it.isLocal }
            if (persistable.isNotEmpty()) {
                receiptStore.saveTurns(persistable)
            } else if (wasEditing) {
                receiptStore.clear()
            }
        }
    }

    private fun retryFailedTurn(turnId: Int) {
        val prepared = AssistSheetReducer.prepareRetryTurn(sheetState, turnId) ?: return
        val (restoredState, prompt) = prepared
        sheetState = restoredState
        submitAndPersist(prompt, SubmissionOrigin.Owner)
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

    private fun applyIncomingIntent(intent: Intent?) {
        if (intent == null) return
        ownerComposer.retire()

        val streamUris = extractStreamUris(intent)
        val sourcePackage = intent.getStringExtra(ScreenshotAttachmentCodec.EXTRA_SCREENSHOT_SOURCE_PACKAGE)
            ?: intent.getStringExtra(ScreenshotAttachmentCodec.EXTRA_LEGACY_SOURCE_PACKAGE)
            ?: intent.getStringExtra(EXTRA_ASSIST_PACKAGE)
        val screenshotIntent = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            streamUris = streamUris,
            sourcePackage = sourcePackage,
        )
        if (screenshotIntent != null && (screenshotIntent.isScreenshotAction || screenshotIntent.allAttachmentUris.isNotEmpty())) {
            pendingInitialPrompt = null
            if (!screenshotIntent.blockedSelfCapture && screenshotIntent.allAttachmentUris.isNotEmpty()) {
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
            val explicitPkg = intent.getStringExtra(EXTRA_ASSIST_PACKAGE)
                ?: sourcePackage?.takeIf { !ScreenshotAttachmentCodec.isSelfScreenshotSource(it) }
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
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            streamUris = streamUris,
        )
        if (sharedPayload != null) {
            pendingInitialPrompt = null
            sheetState = AssistSheetReducer.applySharedPayload(sheetState, sharedPayload)
            return
        }

        val webUri = intent.getStringExtra(EXTRA_ASSIST_WEB_URI)
            ?: intent.dataString?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val webTitle = intent.getStringExtra(EXTRA_ASSIST_WEB_TITLE)
        val explicitPackage = intent.getStringExtra(EXTRA_ASSIST_PACKAGE)
            ?: referrer?.takeIf { it.scheme == "android-app" }?.host
        val resolvedLabel = explicitPackage?.let { agentClient.resolveInstalledAppLabel(it) }

        val incomingContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = webUri,
            packageName = explicitPackage,
            appLabel = resolvedLabel,
            webTitle = webTitle,
        )

        val launchRequest = parseLaunchRequest(
            promptExtra = intent.getStringExtra(EXTRA_INITIAL_PROMPT),
            legacyPromptExtra = intent.getStringExtra(EXTRA_LEGACY_PROMPT),
            legacyQueryExtra = intent.getStringExtra(EXTRA_LEGACY_INITIAL_QUERY),
            startVoiceExtra = intent.getBooleanExtra(EXTRA_START_VOICE, false),
            legacyStartVoiceExtra = intent.getBooleanExtra(EXTRA_LEGACY_START_VOICE, false),
        )
        val initialQuery = launchRequest.initialPrompt
        val newLaunch = isNewAssistLaunch(intent.action) || initialQuery != null || launchRequest.startVoice
        if (newLaunch || incomingContext != null) pendingInitialPrompt = null
        sheetState = AssistSheetReducer.incomingContext(sheetState, incomingContext, newLaunch)
        if (!initialQuery.isNullOrEmpty()) {
            if (agentClient.connected.value || AssistSheetReducer.answersScreenReadLocally(sheetState, initialQuery, SubmissionOrigin.Launch)) {
                submitAndPersist(initialQuery, SubmissionOrigin.Launch)
            } else {
                pendingInitialPrompt = initialQuery
            }
        } else if (launchRequest.startVoice && !sheetState.isVoiceListening) {
            handleVoiceToggle()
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
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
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
            if (decoded.isNotEmpty()) {
                sheetState = AssistSheetReducer.attachScreenshots(sheetState, decoded)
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

        internal fun shouldHandoffVoiceOnStop(
            isVoiceListening: Boolean,
            isFinishing: Boolean,
            isChangingConfigurations: Boolean,
        ): Boolean = isVoiceListening && !isFinishing && !isChangingConfigurations

        internal fun buildVoiceHandoffIntent(source: String): Intent =
            Intent(ACTION_HANDOFF_VOICE)
                .setClassName(CORE_PACKAGE, CORE_OVERLAY_SERVICE)
                .putExtra(EXTRA_HANDOFF_SOURCE, source)

        const val ACTION_TEXT_ASK: String = "ai.alphacompute.alphaphone.TEXT_ASK"
        private const val ACTION_OPEN_ASK_ALPHA: String = "ai.alphacompute.os.overlay.ASK_ALPHA"

        internal fun isNewAssistLaunch(action: String?): Boolean =
            action == null || action == Intent.ACTION_MAIN || action == Intent.ACTION_ASSIST ||
                action == ACTION_TEXT_ASK || action == ACTION_OPEN_ASK_ALPHA

        const val EXTRA_INITIAL_PROMPT: String = "prompt"
        const val EXTRA_LEGACY_PROMPT: String = "alpha.prompt"
        const val EXTRA_LEGACY_INITIAL_QUERY: String = "alpha.overlay.initialQuery"
        const val EXTRA_LAUNCH_SOURCE: String = "launch_source"
        const val EXTRA_START_VOICE: String = "start_voice"
        const val EXTRA_LEGACY_START_VOICE: String = "alpha.overlay.startVoice"
        const val EXTRA_ASSIST_WEB_URI: String = "assist_web_uri"
        const val EXTRA_ASSIST_WEB_TITLE: String = "assist_web_title"
        const val EXTRA_ASSIST_PACKAGE: String = "assist_package"

        fun parseLaunchRequest(
            promptExtra: String?,
            legacyPromptExtra: String?,
            legacyQueryExtra: String?,
            startVoiceExtra: Boolean,
            legacyStartVoiceExtra: Boolean,
        ): AssistLaunchRequest {
            val resolvedPrompt = listOf(promptExtra, legacyPromptExtra, legacyQueryExtra)
                .firstNotNullOfOrNull { it?.trim()?.takeIf { text -> text.isNotEmpty() } }
            return AssistLaunchRequest(
                initialPrompt = resolvedPrompt,
                startVoice = resolvedPrompt == null && (startVoiceExtra || legacyStartVoiceExtra),
            )
        }
    }
}
