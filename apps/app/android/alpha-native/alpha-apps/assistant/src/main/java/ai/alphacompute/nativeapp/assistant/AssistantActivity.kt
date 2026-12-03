package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class AssistantActivity : ComponentActivity() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var store: AssistantStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        store = AssistantStore(transport)

        setContent {
            AlphaAppTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by transport.connectionState.collectAsState()

                AssistantScreen(
                    uiState = uiState,
                    connectionState = connectionState,
                    onSelectThread = store::selectThread,
                    onNewThread = store::startNewThread,
                    onComposerChange = store::updateComposer,
                    onSendPrompt = { lifecycleScope.launch { store.submitPrompt() } },
                    onOpenVoice = store::openVoiceSheet,
                    onCloseVoice = store::closeVoiceSheet,
                    onVoiceTranscriptChange = store::updateVoiceTranscript,
                    onSubmitVoiceTranscript = { text ->
                        lifecycleScope.launch { store.submitPrompt(explicitPrompt = text) }
                    },
                    onRuntimeSheetOpenChange = store::setRuntimeSheetOpen,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
    }

    override fun onStop() {
        transport.disconnect()
        super.onStop()
    }
}
