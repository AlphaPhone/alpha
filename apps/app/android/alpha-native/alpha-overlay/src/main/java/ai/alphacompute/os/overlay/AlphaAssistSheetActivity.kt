package ai.alphacompute.os.overlay

import android.Manifest
import android.app.KeyguardManager
import android.app.assist.AssistContent
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import ai.alphacompute.os.overlay.ipc.AlphaOverlayAgentClient
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetReducer.Submission
import ai.alphacompute.os.overlay.model.AssistSheetReducer.SubmissionOrigin
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.model.OwnerComposerVisit
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.ui.assist.AssistSheetScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import ai.alphacompute.os.overlay.voice.OverlayVoiceController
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
    private var connectionObserverJob: Job? = null
    private var activeChatJob: Job? = null
    private var screenshotDecodeJob: Job? = null
    private var pendingInitialPrompt: String? = null

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            voiceController.startIfPermitted()
        } else {
            voiceController.toggle()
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
                sheetState = AssistSheetReducer.updateComposer(sheetState, partial)
            },
            onFinalTranscript = { finalTranscript ->
                submitAndPersist(finalTranscript)
            },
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
                        sheetState = AssistSheetReducer.toggleSpeakerMuted(sheetState)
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
                    onRemoveScreenshot = { attachmentId ->
                        sheetState = AssistSheetReducer.removeScreenshot(sheetState, attachmentId)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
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

    override fun onStop() {
        topResumed = false
        ownerComposer.retire()
        connectionObserverJob?.cancel()
        connectionObserverJob = null
        cancelInFlightTurn("Request cancelled when Ask Alpha closed.")
        screenshotDecodeJob?.cancel()
        screenshotDecodeJob = null
        val shouldHandoffVoice = shouldHandoffVoiceOnStop(
            isVoiceListening = sheetState.isVoiceListening || sheetState.voicePhase == OverlayVoiceUiPhase.LISTENING,
            isFinishing = isFinishing,
            isChangingConfigurations = isChangingConfigurations,
        )
        voiceController.stop()
        if (shouldHandoffVoice) {
            handoffVoiceToPersistentOverlay()
        }
        agentClient.unbind()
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
        if (::voiceController.isInitialized) {
            voiceController.release()
        }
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

    private fun handleInterruptSpeakingAndListen() {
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
            pendingInitialPrompt != null || screenshotDecodeJob?.isActive == true
        ) return false
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return false
        return !keyguard.isDeviceLocked && !keyguard.isKeyguardLocked
    }

    private fun submitAndPersist(prompt: String, origin: SubmissionOrigin = SubmissionOrigin.Owner) {
        ownerComposer.retire()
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
        val activeContext = before.activeContext
        val (pendingState, turnId) = started
        val resolvedPrompt = pendingState.turns.lastOrNull { it.id == turnId }?.userPrompt ?: prompt.trim()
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
            val settled = when (outcome) {
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success ->
                    AssistSheetReducer.completeSubmission(sheetState, turnId, outcome.reply)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.reason)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.message)
            }
            sheetState = settled
            receiptStore.saveTurns(settled.turns)
        }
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
        if (screenshotIntent != null && (screenshotIntent.isScreenshotAction || screenshotIntent.imageUris.isNotEmpty())) {
            pendingInitialPrompt = null
            if (!screenshotIntent.blockedSelfCapture && screenshotIntent.imageUris.isNotEmpty()) {
                if (screenshotIntent.draftText.isNotEmpty()) {
                    sheetState = AssistSheetReducer.updateComposer(sheetState, screenshotIntent.draftText)
                }
                decodeAndAttachScreenshots(
                    rawUris = screenshotIntent.imageUris,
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
        val explicitPackage = intent.getStringExtra(EXTRA_ASSIST_PACKAGE)
            ?: referrer?.takeIf { it.scheme == "android-app" }?.host
        val resolvedLabel = explicitPackage?.let { agentClient.resolveInstalledAppLabel(it) }

        val incomingContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = webUri,
            packageName = explicitPackage,
            appLabel = resolvedLabel,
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

    private fun decodeAndAttachScreenshots(
        rawUris: List<String>,
        suggestedDisplayName: String? = null,
    ) {
        if (rawUris.isEmpty()) return
        screenshotDecodeJob?.cancel()
        val parsedUris = rawUris
            .take(ScreenshotAttachmentCodec.MAX_ATTACHMENTS)
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
        if (parsedUris.isEmpty()) return
        screenshotDecodeJob = lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                parsedUris.mapIndexedNotNull { index, uri ->
                    ScreenshotAttachmentCodec.decodeFromContentUri(
                        context = applicationContext,
                        uri = uri,
                        fallbackIndex = index + 1,
                        suggestedDisplayName = suggestedDisplayName,
                    )
                }
            }
            if (decoded.isNotEmpty()) {
                sheetState = AssistSheetReducer.attachScreenshots(sheetState, decoded)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUris(intent: Intent): List<String> {
        val collected = LinkedHashSet<String>()
        when (intent.action) {
            Intent.ACTION_SEND, ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT -> {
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
        const val CORE_OVERLAY_SERVICE: String = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService"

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
