package ai.alphacompute.nativeapp.phone

import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.LocalContactPhotoLoader
import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PhoneActivity : ScreenActionActivity<PhoneScreenFrame>() {
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var voicemailPlayer: VoicemailAudioPlayer
    private lateinit var store: PhoneStore
    private var renderedState: PhoneUiState? = null
    private val mounts = PhoneScreenMounts { state, source -> store.canOpenContactDraft(state, source) }
    private var isActivityResumed by mutableStateOf(false)
    private val providerDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val refreshes = Channel<Unit>(Channel.CONFLATED)
    private var savingContact = false

    private fun requestRefresh() {
        store.discardRevokedRows()
        refreshes.trySend(Unit)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        contactPhotoLoader.clearAll()
        requestRefresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "phone")
        voicemailPlayer = VoicemailAudioPlayer(applicationContext)
        store = PhoneStore(
            transport = transport,
            systemProvider = AndroidPhoneSystemProvider(applicationContext),
            blockedNumbersStore = AndroidBlockedNumbersStore(applicationContext),
        )
        lifecycleScope.launch {
            for (request in refreshes) {
                if (isActivityResumed) withContext(providerDispatcher) { store.refreshFromSystemProviders() }
            }
        }
        handleIntent(intent)

        lifecycleScope.launch {
            TelecomCallBridge.liveCall.collect { call ->
                val previous = store.uiState.value.activeCall
                store.onTelecomChanged(call)
                if (call != null && previous == null) {
                    voicemailPlayer.stop()
                    store.updateVoicemailPlayback(voicemailPlayer.pollState())
                } else if (call == null && previous != null && isActivityResumed) {
                    requestRefresh()
                }
            }
        }

        setContent {
            AlphaAppTheme {
                CompositionLocalProvider(LocalContactPhotoLoader provides contactPhotoLoader) {
                    val uiState = store.uiState.collectAsState().value
                    val shownCall = uiState.activeCall
                    fun matchesLiveCall() = shownCall != null && shownCall == TelecomCallBridge.liveCall.value
                    val contextSnapshot = remember(uiState) { PhoneContextBuilder.fromState(uiState) }

                    LaunchedEffect(isActivityResumed, contextSnapshot) {
                        if (isActivityResumed) {
                            contextPublisher.publish(contextSnapshot)
                        }
                    }

                    LaunchedEffect(uiState.voicemailPlayback.voicemailId, uiState.voicemailPlayback.isPlaying) {
                        while (isActive && uiState.voicemailPlayback.isPlaying) {
                            val polled = voicemailPlayer.pollState()
                            store.updateVoicemailPlayback(polled)
                            if (!polled.isPlaying) break
                            delay(150L)
                        }
                    }

                    PhoneScreen(
                        uiState = uiState,
                        onSelectTab = store::selectTab,
                        onSearchChange = store::updateSearch,
                        onSearchPillPlaced = { pill, visible ->
                            mounts.searchPills.placed(pill, visible)
                            currentScreen()
                        },
                        onToggleExpandRecent = store::toggleExpandedRecent,
                        onRecentRowDrawn = { mount, row ->
                            mounts.recentRow(mount, row)
                            currentScreen()
                        },
                        onEnrichRecent = { entryId ->
                            lifecycleScope.launch { store.enrichRecentInsight(entryId) }
                        },
                        onSelectContact = store::openContactDetail,
                        onContactRowDrawn = { mounted, visible ->
                            mounts.contactRow(mounted, visible)
                            currentScreen()
                        },
                        onOpenRecentContact = { target -> store.openRecentContactDetail(target) },
                        onRecentContactDrawn = { mounted, drawn ->
                            mounts.recentContact(mounted, drawn)
                            currentScreen()
                        },
                        onCloseContactDetail = { store.closeContactDetail(it) },
                        onContactDetailDrawn = { visit, drawn ->
                            if (drawn == null || store.uiState.value.contactDetail?.visit == visit) mounts.contactDetail(visit, drawn)
                            currentScreen()
                        },
                        onToggleFavorite = { id ->
                            val contact = uiState.contacts.firstOrNull { it.id == id }
                            lifecycleScope.launch(providerDispatcher) {
                                if (contact != null && contact in store.uiState.value.contacts) store.toggleFavorite(id)
                            }
                        },
                        onNewContact = { store.openNewContactDraft() },
                        onAddToContacts = { source -> store.startAddContactFromNumber(source) },
                        onContactDraftSourceDrawn = { mounted, drawn ->
                            mounts.contactDraftSource(mounted, drawn)
                            currentScreen()
                        },
                        onNewContactDraftChange = { visit, field, value -> store.updateNewContactDraft(visit, field, value) },
                        onCloseContactDraft = { store.closeNewContactDraft(it) },
                        onSaveContactDraft = { visit ->
                            if (!savingContact) {
                                savingContact = true
                                val draft = uiState.newContactDraft
                                lifecycleScope.launch {
                                    try {
                                        withContext(providerDispatcher) {
                                            if (store.uiState.value.newContactDraft === draft) store.saveNewContactDraft(visit)
                                        }
                                        contactPhotoLoader.clearAll()
                                    } finally {
                                        savingContact = false
                                    }
                                }
                            }
                        },
                        onContactDraftDrawn = { drawn ->
                            if (store.uiState.value.newContactDraft === drawn.draft) mounts.contactDraft(drawn)
                            currentScreen()
                        },
                        onContactDraftRemoved = { mount ->
                            mounts.retireContactDraft(mount)
                            currentScreen()
                        },
                        onDialChar = store::appendDialChar,
                        onDialBackspace = store::backspaceDial,
                        onDialClear = store::clearDial,
                        onStartCall = { phoneNumber, displayName ->
                            voicemailPlayer.stop()
                            store.updateVoicemailPlayback(voicemailPlayer.pollState())
                            store.startCall(phoneNumber, displayName)
                        },
                        onToggleMute = { if (matchesLiveCall()) store.toggleMute() },
                        onToggleSpeaker = { if (matchesLiveCall()) store.toggleSpeaker() },
                        onAnswerCall = { if (matchesLiveCall()) store.answerCall() },
                        onEndCall = { if (matchesLiveCall()) store.endCall() },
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
                        onTogglePlayVoicemail = { vm ->
                            if (!vm.isRead) {
                                lifecycleScope.launch(providerDispatcher) {
                                    if (vm in store.uiState.value.voicemails) store.markVoicemailRead(vm.id)
                                }
                            }
                            val nextPlayback = voicemailPlayer.togglePlay(
                                voicemailId = vm.id,
                                contentUri = vm.contentUri,
                                fallbackDurationSec = vm.durationSec,
                            )
                            store.updateVoicemailPlayback(nextPlayback)
                        },
                        onSeekVoicemail = { vmId, positionMs ->
                            val nextPlayback = voicemailPlayer.seekTo(vmId, positionMs)
                            if (nextPlayback.voicemailId == vmId) {
                                store.updateVoicemailPlayback(nextPlayback)
                            }
                        },
                        onToggleVoicemailSpeaker = {
                            store.updateVoicemailPlayback(voicemailPlayer.toggleSpeaker())
                        },
                        onDeleteVoicemail = { vmId ->
                            if (store.uiState.value.voicemailPlayback.voicemailId == vmId) {
                                voicemailPlayer.stop()
                            }
                            val selected = uiState.voicemails.firstOrNull { it.id == vmId }
                            if (selected != null) {
                                lifecycleScope.launch(providerDispatcher) { store.deleteVoicemail(vmId, selected) }
                            }
                        },
                        onOpenBlockedNumbers = {
                            store.openBlockedNumbersSheet()
                            requestRefresh()
                        },
                        onCloseBlockedNumbers = store::closeBlockedNumbersSheet,
                        onBlockedInputChange = store::updateBlockedInput,
                        onBlockNumber = { number, label ->
                            lifecycleScope.launch(providerDispatcher) { store.blockNumber(number, label) }
                        },
                        onUnblockNumber = { number ->
                            lifecycleScope.launch(providerDispatcher) { store.unblockNumber(number) }
                        },
                        onDismissStatusMessage = store::clearStatusMessage,
                    )
                    SideEffect {
                        renderedState = uiState
                        currentScreen()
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
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        contactPhotoLoader.clearAll()
        requestRefresh()
    }

    override fun onPause() {
        isActivityResumed = false
        if (store.uiState.value.voicemailPlayback.isPlaying) {
            voicemailPlayer.stop()
            store.updateVoicemailPlayback(voicemailPlayer.pollState())
        }
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contactPhotoLoader.clearAll()
        voicemailPlayer.release()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): PhoneScreenFrame? {
        val state = store.uiState.value.takeIf {
            it === renderedState && TelecomCallBridge.liveCall.value == null
        }
        return mounts.frame(
            state,
            allowsRecentRows = state != null && store.canUseRecentRows(state),
            allowsContactRows = state != null && store.canReadContactRows(state),
        ).also(::screenRendered)
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        mounts.foregroundChanged(topResumed)
        foregroundAppBar.setTopResumed(topResumed)
    }

    override fun describeScreen(state: PhoneScreenFrame) = store.phoneScreenSurface(state, mounts)

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            PhoneAgentOpenHandler.apply(store, verified)
            return
        }
        intent.getStringExtra(EXTRA_TAB)?.let { store.selectTabByName(it) }
        if (intent.action == Intent.ACTION_DIAL || intent.action == Intent.ACTION_VIEW) {
            val rawNumber = intent.data?.encodedSchemeSpecificPart ?: intent.data?.schemeSpecificPart
            val dialable = PhoneDialUriParser.extractDialableFromIntent(
                action = intent.action,
                scheme = intent.data?.scheme,
                rawSchemeSpecificPart = rawNumber,
            )
            if (dialable.isNotEmpty()) {
                store.prefillDialFromIntent(dialable)
            } else if (intent.action == Intent.ACTION_DIAL) {
                store.selectTab(PhoneTab.KEYPAD)
            }
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"
    }
}
