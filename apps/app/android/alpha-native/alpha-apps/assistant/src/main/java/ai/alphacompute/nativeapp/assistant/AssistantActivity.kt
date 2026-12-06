package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class AssistantActivity : ComponentActivity() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var database: AlphaAssistantDatabase
    private lateinit var voiceBridge: AndroidSpeechVoiceBridge
    private lateinit var store: AssistantStore

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        openVoiceCaptureSheet()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        database = AlphaAssistantDatabase(applicationContext)
        voiceBridge = AndroidSpeechVoiceBridge(applicationContext)
        store = AssistantStore(
            transport = transport,
            persistence = SqliteAssistantPersistence(database),
            voiceBridge = voiceBridge,
        )
        handleIncomingIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by transport.connectionState.collectAsState()

                LaunchedEffect(connectionState.mode) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        transport.refreshRuntimeStatus()
                    }
                }

                AssistantScreen(
                    uiState = uiState,
                    connectionState = connectionState,
                    onSelectThread = store::selectThread,
                    onNewThread = store::startNewThread,
                    onComposerChange = store::updateComposer,
                    onSendPrompt = { lifecycleScope.launch { store.submitPrompt() } },
                    onOpenVoice = { handleVoiceFabTap() },
                    onCloseVoice = store::closeVoiceSheet,
                    onVoiceTranscriptChange = store::updateVoiceTranscript,
                    onSubmitVoiceTranscript = { text ->
                        lifecycleScope.launch { store.submitPrompt(explicitPrompt = text) }
                    },
                    onRuntimeSheetOpenChange = { open ->
                        store.setRuntimeSheetOpen(open)
                        if (open) {
                            lifecycleScope.launch { transport.refreshRuntimeStatus() }
                        }
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
    }

    override fun onStop() {
        store.closeVoiceSheet()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        store.release()
        database.close()
        super.onDestroy()
    }

    private fun handleVoiceFabTap() {
        if (!voiceBridge.hasMicPermission() && voiceBridge.isRecognizerAvailable()) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            openVoiceCaptureSheet()
        }
    }

    private fun openVoiceCaptureSheet() {
        store.openVoiceSheet { finalSpoken ->
            lifecycleScope.launch { store.submitPrompt(explicitPrompt = finalSpoken) }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val draft = AssistantShareIntentParser.extractDraft(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            streamUris = extractStreamUris(intent),
            explicitPrompt = intent.getStringExtra(EXTRA_PROMPT),
        )
        if (!draft.isNullOrBlank()) {
            store.applySharedDraft(draft)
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

    companion object {
        const val EXTRA_PROMPT: String = "prompt"
    }
}
