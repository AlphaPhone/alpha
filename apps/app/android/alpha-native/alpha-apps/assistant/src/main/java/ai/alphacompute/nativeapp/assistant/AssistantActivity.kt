package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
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
}
