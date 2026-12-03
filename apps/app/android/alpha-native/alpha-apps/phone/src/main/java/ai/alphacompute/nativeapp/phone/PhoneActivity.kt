package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class PhoneActivity : ComponentActivity() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var store: PhoneStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        store = PhoneStore(transport)

        if (intent?.action == Intent.ACTION_DIAL) {
            intent.data?.schemeSpecificPart?.let { store.prefillDialFromIntent(it) }
        }

        setContent {
            AlphaAppTheme {
                val uiState by store.uiState.collectAsState()

                PhoneScreen(
                    uiState = uiState,
                    onSelectTab = store::selectTab,
                    onSearchChange = store::updateSearch,
                    onToggleExpandRecent = store::toggleExpandedRecent,
                    onEnrichRecent = { entryId ->
                        lifecycleScope.launch { store.enrichRecentInsight(entryId) }
                    },
                    onSelectContact = store::openContactDetail,
                    onToggleFavorite = store::toggleFavorite,
                    onAddContactDialogChange = store::setAddContactDialogOpen,
                    onAddContact = { name, number, role ->
                        store.addContact(name = name, phoneNumber = number, role = role)
                    },
                    onDialChar = store::appendDialChar,
                    onDialBackspace = store::backspaceDial,
                    onDialClear = store::clearDial,
                    onStartCall = store::startCall,
                    onToggleMute = store::toggleMute,
                    onToggleSpeaker = store::toggleSpeaker,
                    onEndCall = store::endCall,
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
