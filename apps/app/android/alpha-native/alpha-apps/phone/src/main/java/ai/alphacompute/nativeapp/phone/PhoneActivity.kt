package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class PhoneActivity : ScreenActionActivity<PhoneUiState>() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var store: PhoneStore
    private var renderedContactDraft: View? = null
    private val contactDetailDrawn = MutableStateFlow<Long?>(null)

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
                val uiState = store.uiState.collectAsState().value
                val liveTelecomCall = TelecomCallBridge.liveCall.collectAsState().value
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
                    onCloseContactDetail = { store.closeContactDetail(it) },
                    onContactDetailDrawn = { visit, drawn ->
                        if (drawn && store.uiState.value.contactDetail?.visit == visit) {
                            contactDetailDrawn.value = visit
                        } else if (!drawn && contactDetailDrawn.value == visit) contactDetailDrawn.value = null
                        screenRendered(currentScreen())
                    },
                    onToggleFavorite = store::toggleFavorite,
                    onNewContact = { store.openNewContactDraft() },
                    onNewContactDraftChange = { visit, field, value -> store.updateNewContactDraft(visit, field, value) },
                    onCloseContactDraft = { store.closeNewContactDraft(it) },
                    onSaveContactDraft = store::saveNewContactDraft,
                    onContactDraftRendered = { view ->
                        renderedContactDraft = view
                        screenRendered(currentScreen())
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
                SideEffect {
                    if (uiState.newContactDraft == null || liveTelecomCall != null) {
                        renderedContactDraft = null
                        screenRendered(currentScreen())
                    }
                }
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

    override fun currentScreen() = store.uiState.value.takeIf { state ->
        TelecomCallBridge.liveCall.value == null && state.contactDetail?.visit == contactDetailDrawn.value &&
            (state.newContactDraft == null ||
            renderedContactDraft?.let { it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0 } == true)
    }

    override fun describeScreen(state: PhoneUiState) = store.phoneScreenSurface(state, contactDetailDrawn)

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
