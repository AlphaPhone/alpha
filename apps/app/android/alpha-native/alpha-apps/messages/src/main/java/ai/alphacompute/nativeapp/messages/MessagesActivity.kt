package ai.alphacompute.nativeapp.messages

import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.LocalContactPhotoLoader
import android.Manifest
import android.app.Application
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Retains the unconsumed launch across rotation. Device drafts cannot claim an owner-bound handoff. */
internal class PendingMessageLaunch<T : Any>(
    private val scope: CoroutineScope,
    private val reject: (T) -> Unit,
) {
    var pending by mutableStateOf<T?>(null)
        private set
    private var expiry: Job? = null
    val waitingForOwner get() = pending != null && expiry != null

    fun replace(entry: T?, requiresOwner: Boolean) {
        if (entry === pending) return
        rejectHandoff()
        pending = entry
        if (entry != null && requiresOwner) {
            expiry = scope.launch {
                delay(5_000)
                if (pending === entry) rejectHandoff()
            }
        }
    }

    fun take(entry: T, owner: String?, residentOwner: String?): Boolean {
        if (entry !== pending || owner != (residentOwner ?: DEVICE_DRAFTS) ||
            (waitingForOwner && residentOwner == null)
        ) return false
        clear()
        return true
    }

    fun rejectHandoff() {
        val previous = pending ?: return
        if (expiry == null) return
        clear()
        reject(previous)
    }

    private fun clear() {
        expiry?.cancel()
        expiry = null
        pending = null
    }
}

internal class MessagesTask(application: Application) : AndroidViewModel(application) {
    private val broker = AndroidBinderBrokerProbe(application)
    private val provider = AndroidSmsSystemProvider(application)
    private val notifications = AndroidMessagesNotifications.create(application, provider)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(probe = broker)
    val store = MessagesStore(
        smsProvider = provider,
        replyDraftClient = BinderMessagesReplyDraftClient(probe = broker),
        notificationController = notifications,
    )
    val launches = PendingMessageLaunch<Intent>(viewModelScope) { AlphaNativeAgentOpenActivity.consumeHandoff(it, null) }

    fun queue(intent: Intent?) {
        launches.replace(
            intent,
            intent?.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN &&
                intent.hasExtra(AlphaAgentOpenContract.EXTRA_INTERNAL_HANDOFF),
        )
    }

    init {
        notifications.ensureChannel()
    }

    override fun onCleared() {
        transport.disconnect()
        launches.rejectHandoff()
    }
}

/** A draft scope survives restarts. A rendered screen belongs to just one verified binding. */
internal class MessagesScreenAccess(private val mounts: MessagesScreenMounts) {
    class Visit(val session: ResidentSession?) {
        val owner = session?.ownerScope ?: DEVICE_DRAFTS
        var rendered: MessagesUiState? = null
    }

    var verified by mutableStateOf<Visit?>(null)
        private set

    fun replace(visit: Visit?) {
        if (verified != null) mounts.frame(null)
        verified = visit
    }

    fun accepts(visit: Visit?, owner: String?, live: ResidentSession?): Boolean =
        visit != null && visit === verified && visit.owner == owner && visit.session === live

    fun frame(state: MessagesUiState, live: ResidentSession?, waitingForOwner: Boolean): MessagesScreenFrame? {
        val visit = verified
        return mounts.frame(state.takeIf {
            !waitingForOwner && visit?.rendered === it && accepts(visit, it.draftOwner, live)
        })
    }
}

class MessagesActivity : ScreenActionActivity<MessagesScreenFrame>() {
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private val mounts = MessagesScreenMounts(::rowViewportBottom)
    private val access = MessagesScreenAccess(mounts)
    private val task by viewModels<MessagesTask>()
    private val transport get() = task.transport
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private val store get() = task.store
    private var isActivityResumed by mutableStateOf(false)
    private var smsObserverRegistered = false
    private var smsChangeJob: Job? = null
    private var smsRefreshJob: Job? = null
    private var ownershipJob: Job? = null
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)
    private val smsContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            requestRefresh()
        }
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
        contextPublisher = AlphaContextPublisher.create(applicationContext, "messages")
        if (savedInstanceState == null) task.queue(intent)
        requestRefresh()

        setContent {
            AlphaAppTheme {
                CompositionLocalProvider(LocalContactPhotoLoader provides contactPhotoLoader) {
                    val uiState by store.uiState.collectAsState()
                    val owner = uiState.draftOwner
                    val shownDraft = uiState.newChatDraft
                    if (owner == null) {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                        return@CompositionLocalProvider
                    }
                    val visit = access.verified
                    fun current() = isActivityResumed && !task.launches.waitingForOwner &&
                        access.accepts(visit, owner, transport.ownerSession.value)
                    val liveSession by transport.ownerSession.collectAsState()
                    val ready = !task.launches.waitingForOwner && access.accepts(visit, owner, liveSession)
                    val contextSnapshot = remember(uiState) { MessagesContextBuilder.fromState(uiState) }

                    PublishScreenContext(contextPublisher, isActivityResumed && ready, contextSnapshot, visit) { current() }

                    BackHandler(enabled = ready && uiState.handlesBack) {
                        if (current()) store.back(uiState)
                    }

                    Box(if (ready) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}) {
                        MessagesScreen(
                            uiState = uiState,
                            mounts = mounts,
                            onSearchChange = store::updateSearch,
                            onSearchPillPlaced = { pill, visible ->
                                mounts.searchPills.placed(pill, visible)
                                currentScreen()
                            },
                            onOpenThread = { id ->
                                if (store.uiState.value === uiState && current()) {
                                    store.openThread(id)
                                    requestRefresh()
                                }
                            },
                            onCloseThread = store::closeThread,
                            onRetry = ::requestRefresh,
                            onEarlier = {
                                lifecycleScope.launch { store.loadEarlier(uiState, current = ::current) }
                            },
                            visible = isActivityResumed && ready && task.launches.pending == null,
                            newChatVisible = isActivityResumed && ready,
                            onShown = { ids ->
                                store.acknowledgeShown(uiState, ids) { current() }
                            },
                            onComposerChange = store::updateComposer,
                            canSend = { current() && store.currentDraft(uiState) },
                            onSubmitted = {
                                store.submitted(uiState)
                                requestRefresh()
                            },
                            onRequestReplyDraft = {
                                lifecycleScope.launch {
                                    if (current() && store.uiState.value === uiState) store.generateAiReplyDraft()
                                }
                            },
                            onDismissReplyDraftStatus = store::dismissReplyDraftStatus,
                            onDismissSendError = store::dismissSendError,
                            onNewChatDialogChange = { open ->
                                if (current()) {
                                    if (open) store.setNewChatDialogOpen(true)
                                    else if (shownDraft != null) store.dismissNewChat(owner, shownDraft)
                                }
                            },
                            onNewChatDraftChange = { field, value ->
                                store.editNewChatDraft(field, value) { state ->
                                    state.draftOwner == owner && state.newChatDraft?.visit === shownDraft?.visit
                                }
                            },
                            onAttachSheetChange = store::setAttachSheetOpen,
                            onStartChat = { name, phone, firstMsg ->
                                if (!current() || store.uiState.value.newChatDraft !== shownDraft) false
                                else {
                                    store.startOrOpenChat(
                                        recipientName = name,
                                        phoneNumber = phone,
                                        initialMessage = firstMsg,
                                        userInitiatedSend = false,
                                    )
                                    store.uiState.value.newChatDraft == null
                                }
                            },
                            onOpenDraft = { address ->
                                if (current() && store.uiState.value.newChatDraft === shownDraft) {
                                    store.startOrOpenChat("", address, savedDraft = true)
                                }
                            },
                            onRequestPermissions = {
                                val permissionsToRequest = buildList {
                                    add(Manifest.permission.READ_SMS)
                                    add(Manifest.permission.SEND_SMS)
                                    add(Manifest.permission.READ_CONTACTS)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                permissionLauncher.launch(permissionsToRequest)
                            },
                        )
                    }
                    if (!ready && isActivityResumed) {
                        Dialog(onDismissRequest = {}) {
                            Surface { CircularProgressIndicator() }
                        }
                    }
                    SideEffect {
                        visit?.rendered = uiState.takeIf { ready }
                        currentScreen()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        task.queue(intent)
        if (task.launches.waitingForOwner) contextPublisher.clear()
        requestRefresh()
    }

    private fun requestRefresh() {
        store.discardRevokedRows()
        refreshRequests.trySend(Unit)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
        ownershipJob = lifecycleScope.launch {
            transport.ownerSession.collectLatest { session ->
                access.replace(null)
                screenRendered(null)
                contextPublisher.clear()
                if (session == null && store.uiState.value.draftOwner != DEVICE_DRAFTS) delay(1_200)
                if (session !== transport.ownerSession.value) return@collectLatest
                val visit = MessagesScreenAccess.Visit(session)
                store.draftOwnerChanged(visit.owner)
                access.replace(visit)
                requestRefresh()
            }
        }
        registerSmsObserver()
        smsChangeJob?.cancel()
        smsRefreshJob = lifecycleScope.launch {
            for (request in refreshRequests) {
                val queued = task.launches.pending
                val notice = MessageNotice.fromEntry(queued?.component?.className, queued?.dataString)
                if (!store.refreshOffMainThread(target = notice)) {
                    requestRefresh()
                    continue
                }
                val visit = access.verified ?: continue
                if (!isActivityResumed || queued == null || task.launches.pending !== queued) continue
                if (notice != null && !store.canReadConversationRows(store.uiState.value)) continue
                if (!access.accepts(visit, store.uiState.value.draftOwner, transport.ownerSession.value)) continue
                if (!task.launches.take(queued, visit.owner, visit.session?.ownerScope)) continue
                if (notice != null) store.openNotice(notice) else handleIntent(queued)
            }
        }
        smsChangeJob = lifecycleScope.launch {
            SmsStoreChangeBus.events.collect {
                requestRefresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        contactPhotoLoader.clearAll()
        registerSmsObserver()
        requestRefresh()
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) task.launches.rejectHandoff()
        smsChangeJob?.cancel()
        smsChangeJob = null
        ownershipJob?.cancel()
        ownershipJob = null
        access.replace(null)
        screenRendered(null)
        smsRefreshJob?.cancel()
        smsRefreshJob = null
        unregisterSmsObserver()
        store.suspendSystemRows()
        mounts.releaseProviderRows()
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    private fun registerSmsObserver() {
        if (smsObserverRegistered) return
        runCatching {
            contentResolver.registerContentObserver(
                Telephony.Sms.CONTENT_URI,
                true,
                smsContentObserver,
            )
            contentResolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, smsContentObserver)
            smsObserverRegistered = true
        }.onFailure {
            runCatching { contentResolver.unregisterContentObserver(smsContentObserver) }
        }
    }

    private fun unregisterSmsObserver() {
        if (!smsObserverRegistered) return
        runCatching {
            contentResolver.unregisterContentObserver(smsContentObserver)
        }
        smsObserverRegistered = false
    }

    override fun onDestroy() {
        contactPhotoLoader.clearAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): MessagesScreenFrame? {
        return access.frame(store.uiState.value, transport.ownerSession.value, task.launches.waitingForOwner)
            .also(::screenRendered)
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        mounts.foregroundChanged(topResumed)
        foregroundAppBar.setTopResumed(topResumed)
    }

    override fun describeScreen(state: MessagesScreenFrame): ScreenSurface? {
        val visit = access.verified
        return store.messagesScreenSurface(state, mounts, refreshThread = ::requestRefresh) {
            isActivityResumed && task.launches.pending == null &&
                access.accepts(visit, state.state.draftOwner, transport.ownerSession.value)
        }
    }

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN) {
            val owner = transport.ownerSession.value
            val visit = access.verified
            val verified = AlphaNativeAgentOpenActivity.consumeLiveHandoff(intent) ?: return
            val context = applicationContext
            var handled = false
            try {
                MessagesAgentOpenHandler.apply(store, verified, current = {
                    isActivityResumed && task.launches.pending == null && AlphaCrossAppIntents.isUnlocked(this) &&
                        owner === transport.ownerSession.value && access.accepts(visit, store.uiState.value.draftOwner, owner) &&
                        verified.matchesSession(owner) && verified.admissionCurrent()
                }) { id ->
                    MessageDrafts.writes.async { MessageDrafts.open(context).vacant(id) }.await()
                }
                handled = true
            } finally {
                if (!handled) verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            }
            return
        }
        val parsed = SmsIntentParser.parse(
            action = intent.action,
            dataUri = intent.dataString,
            smsBodyExtra = intent.getStringExtra("sms_body"),
            extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
        ) ?: return

        val recipient = parsed.recipients.takeIf { it.isNotEmpty() }?.joinToString(", ")
        if (recipient != null) {
            // Strictly pre-fills draft only; NEVER auto-sends on intent launch!
            store.startOrOpenChat(
                recipientName = "",
                phoneNumber = recipient,
                initialMessage = parsed.body,
                userInitiatedSend = false,
            )
        } else if (parsed.body.isNotEmpty()) {
            store.openNewChatWithDraft(message = parsed.body)
        }
    }
}
