package ai.alphacompute.os.overlay

import android.Manifest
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import ai.alphacompute.os.overlay.ipc.AlphaOverlayAgentClient
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.ui.assist.AssistSheetScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import ai.alphacompute.os.overlay.voice.OverlayVoiceController
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure native Android 16 system assistant translucent bottom sheet activity.
 * Handles `android.intent.action.ASSIST`, `ai.alphacompute.alphaphone.TEXT_ASK`,
 * [AlphaQuickSettingsTileService] launches, and direct launcher invocation ("Ask Alpha").
 *
 * Wired with:
 * - [OverlayReceiptStore] for durable cross-launch tool receipt persistence
 * - [AlphaOverlayAgentClient] for live `IAlphaAgentBroker` Binder IPC & foreground context
 * - [OverlayVoiceController] for guarded Android `SpeechRecognizer` voice input
 */
class AlphaAssistSheetActivity : ComponentActivity() {

    private var sheetState by mutableStateOf(AssistSheetState.defaultState())
    private lateinit var receiptStore: OverlayReceiptStore
    private lateinit var agentClient: AlphaOverlayAgentClient
    private lateinit var voiceController: OverlayVoiceController
    private var connectionObserverJob: Job? = null
    private var activeChatJob: Job? = null
    private var pendingInitialPrompt: String? = null

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            voiceController.startIfPermitted()
        } else {
            // Fall back cleanly to quiet orb state with zero error clutter near the composer.
            voiceController.toggle()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        receiptStore = OverlayReceiptStore.create(this)
        agentClient = AlphaOverlayAgentClient(this)
        voiceController = OverlayVoiceController(
            context = this,
            onStateChanged = { voiceState ->
                sheetState = AssistSheetReducer.setVoiceListening(sheetState, voiceState.isActive)
            },
            onPartialTranscript = { partial ->
                sheetState = AssistSheetReducer.updateComposer(sheetState, partial)
            },
            onFinalTranscript = { finalTranscript ->
                submitAndPersist(finalTranscript)
            },
        )

        // Hydrate persisted tool receipts across launches if available.
        receiptStore.loadTurns()?.let { persisted ->
            sheetState = AssistSheetReducer.withLoadedTurns(sheetState, persisted)
        }

        applyIncomingIntent(intent)

        setContent {
            AlphaOverlayTheme {
                AssistSheetScreen(
                    state = sheetState,
                    onComposerChanged = { text ->
                        sheetState = AssistSheetReducer.updateComposer(sheetState, text)
                    },
                    onSubmitPrompt = {
                        submitAndPersist(sheetState.composerText)
                    },
                    onToggleVoice = {
                        handleVoiceToggle()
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
                        submitAndPersist(queued)
                    }
                }
            }
        }
        if (!bindStarted) {
            val queued = pendingInitialPrompt
            if (queued != null) {
                pendingInitialPrompt = null
                submitAndPersist(queued)
            }
        }
    }

    override fun onStop() {
        connectionObserverJob?.cancel()
        connectionObserverJob = null
        if (activeChatJob?.isActive == true) {
            activeChatJob?.cancel()
            val pendingTurn = sheetState.turns.lastOrNull { it.isPending }
            if (pendingTurn != null) {
                sheetState = AssistSheetReducer.failSubmission(
                    sheetState,
                    pendingTurn.id,
                    "Request cancelled when Ask Alpha closed.",
                )
            } else if (sheetState.isSending) {
                sheetState = sheetState.copy(isSending = false)
            }
        }
        activeChatJob = null
        voiceController.stop()
        agentClient.unbind()
        super.onStop()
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
        val activePkg = sheetState.activeContext?.packageName.orEmpty()
        if (activePkg.isNotBlank()) {
            outContent.webUri = Uri.parse("android-app://$activePkg")
        }
    }

    private fun handleVoiceToggle() {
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

    private fun submitAndPersist(prompt: String) {
        val attachments = sheetState.sharedAttachments
        val activeContext = sheetState.activeContext
        val started = AssistSheetReducer.beginSubmission(sheetState, prompt) ?: return
        val (pendingState, turnId) = started
        sheetState = pendingState
        activeChatJob?.cancel()
        activeChatJob = lifecycleScope.launch {
            val outcome = agentClient.sendChat(
                prompt = prompt.trim(),
                activeContext = activeContext,
                sharedAttachments = attachments,
                nextSnapId = sheetState.nextSnapId,
            )
            val settled = when (outcome) {
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success ->
                    AssistSheetReducer.completeSubmission(sheetState, turnId, outcome.reply)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.reason)
                is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed ->
                    AssistSheetReducer.failSubmission(sheetState, turnId, outcome.message)
            }
            sheetState = settled
            val persistable = settled.turns.filter { !it.isPending && !it.isError }
            if (persistable.isNotEmpty()) {
                receiptStore.saveTurns(persistable)
            }
        }
    }

    private fun applyIncomingIntent(intent: Intent?) {
        if (intent == null) return

        val sharedPayload = AlphaOverlayBrokerProtocol.extractSharedPrompt(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            streamUris = extractStreamUris(intent),
        )
        if (sharedPayload != null) {
            sheetState = AssistSheetReducer.applySharedPayload(sheetState, sharedPayload)
            return
        }

        val webUri = intent.getStringExtra(EXTRA_ASSIST_WEB_URI)
            ?: intent.dataString?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val explicitPackage = intent.getStringExtra(EXTRA_ASSIST_PACKAGE)
            ?: referrer?.takeIf { it.scheme == "android-app" }?.host
        val resolvedLabel = explicitPackage?.let { agentClient.resolveInstalledAppLabel(it) }

        AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = webUri,
            packageName = explicitPackage,
            appLabel = resolvedLabel,
        )?.let { extracted ->
            sheetState = AssistSheetReducer.withForegroundContext(sheetState, extracted)
        }

        val launchRequest = parseLaunchRequest(
            promptExtra = intent.getStringExtra(EXTRA_INITIAL_PROMPT),
            legacyPromptExtra = intent.getStringExtra(EXTRA_LEGACY_PROMPT),
            legacyQueryExtra = intent.getStringExtra(EXTRA_LEGACY_INITIAL_QUERY),
            startVoiceExtra = intent.getBooleanExtra(EXTRA_START_VOICE, false),
            legacyStartVoiceExtra = intent.getBooleanExtra(EXTRA_LEGACY_START_VOICE, false),
        )
        val initialQuery = launchRequest.initialPrompt
        if (!initialQuery.isNullOrEmpty()) {
            if (agentClient.connected.value) {
                submitAndPersist(initialQuery)
            } else {
                pendingInitialPrompt = initialQuery
            }
        } else if (launchRequest.startVoice && !sheetState.isVoiceListening) {
            handleVoiceToggle()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUris(intent: Intent): List<String> {
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri?.toString())
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                uris?.map { it.toString() }.orEmpty()
            }
            else -> emptyList()
        }
    }

    data class AssistLaunchRequest(
        val initialPrompt: String?,
        val startVoice: Boolean,
    )

    companion object {
        const val ACTION_ASK_ALPHA: String = "ai.alphacompute.os.overlay.ASK_ALPHA"
        const val ACTION_TEXT_ASK: String = "ai.alphacompute.alphaphone.TEXT_ASK"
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
