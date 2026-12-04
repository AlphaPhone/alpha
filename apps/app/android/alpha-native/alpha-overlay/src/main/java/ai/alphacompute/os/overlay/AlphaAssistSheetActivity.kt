package ai.alphacompute.os.overlay

import android.Manifest
import android.app.assist.AssistContent
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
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
        if (agentClient.bind()) {
            lifecycleScope.launch {
                agentClient.fetchNotificationsStatus()
            }
        }
    }

    override fun onStop() {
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
        val activePkg = sheetState.activeContext.packageName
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
        val beforeCount = sheetState.turns.size
        val next = AssistSheetReducer.submitPrompt(sheetState, prompt)
        sheetState = next
        if (next.turns.size > beforeCount) {
            receiptStore.saveTurns(next.turns)
        }
    }

    private fun applyIncomingIntent(intent: Intent?) {
        if (intent == null) return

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

        val initialQuery = intent.getStringExtra(EXTRA_INITIAL_PROMPT)?.trim()
        if (!initialQuery.isNullOrEmpty()) {
            submitAndPersist(initialQuery)
        }
    }

    companion object {
        const val ACTION_TEXT_ASK: String = "ai.alphacompute.alphaphone.TEXT_ASK"
        const val EXTRA_INITIAL_PROMPT: String = "prompt"
        const val EXTRA_LAUNCH_SOURCE: String = "launch_source"
        const val EXTRA_ASSIST_WEB_URI: String = "assist_web_uri"
        const val EXTRA_ASSIST_PACKAGE: String = "assist_package"
    }
}
