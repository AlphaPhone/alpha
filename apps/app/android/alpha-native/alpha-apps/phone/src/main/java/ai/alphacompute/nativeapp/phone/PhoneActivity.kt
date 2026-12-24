package ai.alphacompute.nativeapp.phone

import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.LocalContactPhotoLoader
import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.VoicemailContract
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class PhoneTask(application: Application) : AndroidViewModel(application) {
    val providerDispatcher = Dispatchers.IO.limitedParallelism(1)
    val provider = AndroidPhoneSystemProvider(application)
    val store = PhoneStore(
        systemProvider = provider,
        blockedNumbersStore = AndroidBlockedNumbersStore(application),
    )
    private var savingContact = false

    fun saveContact(draft: NewContactDraft) {
        if (savingContact || store.uiState.value.newContactDraft !== draft) return
        savingContact = true
        viewModelScope.launch {
            try {
                withContext(providerDispatcher) { store.saveNewContactDraft(draft) }
            } finally {
                savingContact = false
            }
        }
    }
}

class PhoneActivity : ScreenActionActivity<PhoneScreenFrame>() {
    private val task by viewModels<PhoneTask>()
    private val store get() = task.store
    private val providerDispatcher get() = task.providerDispatcher
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var voicemailPlayer: VoicemailAudioPlayer
    private var renderedState: PhoneUiState? = null
    private val mounts = PhoneScreenMounts(::rowViewportBottom) { state, source -> store.canOpenContactDraft(state, source) }
    private val recentsFilters = ScreenPlacements(Unit) { currentScreen() }
    private val voicemailObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = requestRefresh()
    }
    private var isActivityResumed by mutableStateOf(false)
    private var callLogAsked by mutableStateOf(false)
    private var contactsAsked by mutableStateOf(false)
    private var minimizedCall: Long? = null
    private val pendingOpen by lazy(LazyThreadSafetyMode.NONE) { PendingPhoneOpen(store) }

    private fun requestRefresh() {
        if (!isActivityResumed) return
        store.discardRevokedRows()
        store.beginProviderRead()
    }

    private fun showCallOverLockScreen(call: ActiveCallState?) {
        setShowWhenLocked(call != null && call.token != minimizedCall)
        setTurnScreenOn(call?.isIncomingRinging == true)
    }

    private fun onCallLogAction(notice: RecentsNotice) {
        if (!isActivityResumed) return
        if (getPreferences(MODE_PRIVATE).getBoolean(LOG_ASKED, false)) callLogAsked = true
        if (!store.uiState.value.acceptsRecentsAction(notice, callLogAsked)) return
        val granted = checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        if (notice == RecentsNotice.RETRY || granted) {
            requestRefresh()
            return
        }
        when (notice) {
            RecentsNotice.ALLOW -> {
                callLogAsked = true
                getPreferences(MODE_PRIVATE).edit { putBoolean(LOG_ASKED, true) }
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
            }
            RecentsNotice.SETTINGS -> openAppSettings()
            else -> Unit
        }
    }

    private fun openAppSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    // spec/app/contacts/index.md, "After asking, the control opens Android's Settings"
    private fun requestContactsAccess() {
        if (contactsAsked) return openAppSettings()
        contactsAsked = true
        getPreferences(MODE_PRIVATE).edit { putBoolean(CONTACTS_ASKED, true) }
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.WRITE_CONTACTS,
                Manifest.permission.CALL_PHONE,
            ),
        )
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

        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "phone")
        voicemailPlayer = VoicemailAudioPlayer(applicationContext)
        store.discardRevokedRows()
        if (savedInstanceState == null) handleIntent(intent)

        lifecycleScope.launch {
            TelecomCallBridge.liveCall.collectLatest { call ->
                val previous = store.uiState.value.activeCall
                if (call?.token != minimizedCall) minimizedCall = null
                showCallOverLockScreen(call)
                if (call == null && previous != null && isLocked) delay(LOCK_SCREEN_RETURN_MS)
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
                    LaunchedEffect(isActivityResumed, uiState.providerRead) {
                        val ticket = uiState.providerRead ?: return@LaunchedEffect
                        if (!isActivityResumed) return@LaunchedEffect
                        withContext(providerDispatcher) { store.refreshFromSystemProviders(ticket) }
                        if (isActivityResumed) pendingOpen.finish(ticket)
                    }
                    val shownCall = uiState.activeCall
                    fun matchesLiveCall() = shownCall != null && shownCall == TelecomCallBridge.liveCall.value
                    val contextSnapshot = remember(uiState) { PhoneContextBuilder.fromState(uiState) }

                    PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot)

                    LaunchedEffect(uiState.voicemailPlayback.voicemailId, uiState.voicemailPlayback.isPlaying) {
                        if (uiState.voicemailPlayback.voicemailId == null) voicemailPlayer.stop()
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
                        onSelectRecentsFilter = { store.selectRecentsFilter(it, uiState) },
                        recentsFilters = recentsFilters,
                        onRetryVoicemail = ::requestRefresh,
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
                            uiState.newContactDraft?.takeIf { it.visit == visit }?.let(task::saveContact)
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
                            if (isActivityResumed && store.canCallFromScreen(uiState, phoneNumber, displayName)) {
                                voicemailPlayer.stop()
                                store.updateVoicemailPlayback(voicemailPlayer.pollState())
                                store.startCall(phoneNumber, displayName)
                            }
                        },
                        onToggleMute = { if (matchesLiveCall()) store.toggleMute() },
                        onToggleSpeaker = { if (matchesLiveCall()) store.toggleSpeaker() },
                        onAnswerCall = { if (matchesLiveCall()) store.answerCall() },
                        onChooseLine = { if (matchesLiveCall()) store.chooseLine(it) },
                        onEndCall = { if (matchesLiveCall()) store.endCall() },
                        callLogAsked = callLogAsked,
                        onCallLogAction = ::onCallLogAction,
                        contactsAsked = contactsAsked,
                        onRequestPermissions = ::requestContactsAccess,
                        onTogglePlayVoicemail = play@{ vm ->
                            val current = store.uiState.value
                            if (!isActivityResumed || current.selectedTab != PhoneTab.VOICEMAIL ||
                                vm !in current.voicemails || !task.provider.canReadVoicemail() ||
                                current.activeCall != null || TelecomCallBridge.liveCall.value != null
                            ) return@play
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
                        onAskDeleteVoicemail = { vm ->
                            voicemailPlayer.stop()
                            store.askDeleteVoicemail(vm)
                        },
                        onKeepVoicemail = store::keepVoicemail,
                        onConfirmDeleteVoicemail = { vm ->
                            lifecycleScope.launch(providerDispatcher) { store.confirmDeleteVoicemail(vm) }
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
                        onCallMinimized = { token ->
                            minimizedCall = token
                            showCallOverLockScreen(TelecomCallBridge.liveCall.value)
                        },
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
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        callLogAsked = getPreferences(MODE_PRIVATE).getBoolean(LOG_ASKED, false) ||
            shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)
        contactsAsked = getPreferences(MODE_PRIVATE).getBoolean(CONTACTS_ASKED, false) ||
            shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
        isActivityResumed = true
        if (task.provider.canReadVoicemail()) {
            runCatching {
                contentResolver.registerContentObserver(VoicemailContract.Status.CONTENT_URI, true, voicemailObserver)
                contentResolver.registerContentObserver(VoicemailContract.Voicemails.CONTENT_URI, true, voicemailObserver)
            }
        }
        contactPhotoLoader.clearAll()
        requestRefresh()
    }

    override fun onPause() {
        isActivityResumed = false
        pendingOpen.cancel()
        contentResolver.unregisterContentObserver(voicemailObserver)
        voicemailPlayer.stop()
        store.leavePhone()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        pendingOpen.cancel()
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
            visibleFilters = recentsFilters.visible(Unit),
        ).also(::screenRendered)
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        mounts.foregroundChanged(topResumed)
        foregroundAppBar.setTopResumed(topResumed)
    }

    override fun describeScreen(state: PhoneScreenFrame) = store.phoneScreenSurface(state, mounts)

    override fun onUserInteraction() {
        super.onUserInteraction()
        pendingOpen.cancel()
    }

    private fun handleIntent(intent: Intent?) {
        pendingOpen.cancel()
        if (intent == null) return
        if (intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN) {
            if (pendingOpen.waitForRead { AlphaNativeAgentOpenActivity.consumeHandoff(intent) }) requestRefresh()
            return
        }
        val tab = PhoneTab.named(intent.getStringExtra(EXTRA_TAB))
        val dialing = intent.action == Intent.ACTION_DIAL || intent.action == Intent.ACTION_VIEW
        if (tab == PhoneTab.VOICEMAIL && !dialing) {
            if (pendingOpen.waitForRead()) requestRefresh()
            return
        }
        if (dialing) {
            val data = intent.data
            store.openDialIntent(intent.action, data?.scheme, data?.encodedSchemeSpecificPart, data?.encodedFragment != null)
        } else if (tab != null) store.selectTab(tab)
    }

    companion object {
        private const val LOG_ASKED = "asked_call_log"
        private const val CONTACTS_ASKED = "asked_contacts"
        /** How long an ended call stays drawn while the lock screen covers it again, so no other Phone content shows there. */
        private const val LOCK_SCREEN_RETURN_MS = 1_000L
        const val EXTRA_TAB = "tab"
    }
}
