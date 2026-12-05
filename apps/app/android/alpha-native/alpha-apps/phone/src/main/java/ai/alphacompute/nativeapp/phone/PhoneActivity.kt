package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class PhoneActivity : ScreenActionActivity<PhoneUiState>() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var store: PhoneStore

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        store.refreshFromSystemProviders()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        store = PhoneStore(
            transport = transport,
            systemProvider = AndroidPhoneSystemProvider(applicationContext),
        )
        store.refreshFromSystemProviders()
        handleIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState by store.uiState.collectAsState()
                val liveTelecomCall by TelecomCallBridge.liveCall.collectAsState()
                val mergedState = if (liveTelecomCall != null) {
                    uiState.copy(activeCall = liveTelecomCall)
                } else {
                    uiState
                }

                PhoneScreen(
                    uiState = mergedState,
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
                    onRequestPermissions = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_CONTACTS,
                                Manifest.permission.WRITE_CONTACTS,
                                Manifest.permission.READ_CALL_LOG,
                                Manifest.permission.CALL_PHONE,
                            ),
                        )
                    },
                )
                SideEffect { screenRendered(uiState.takeIf { liveTelecomCall == null }) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
    }

    override fun onResume() {
        super.onResume()
        store.refreshFromSystemProviders()
    }

    override fun onStop() {
        transport.disconnect()
        super.onStop()
    }

    override fun currentScreen() = store.uiState.value.takeIf { TelecomCallBridge.liveCall.value == null }

    override fun describeScreen(state: PhoneUiState) = store.phoneScreenSurface(state)

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        intent.getStringExtra(EXTRA_TAB)?.let { store.selectTabByName(it) }
        if (intent.action == Intent.ACTION_DIAL || intent.action == Intent.ACTION_VIEW) {
            intent.data?.schemeSpecificPart?.let { store.prefillDialFromIntent(it) }
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"
    }
}
