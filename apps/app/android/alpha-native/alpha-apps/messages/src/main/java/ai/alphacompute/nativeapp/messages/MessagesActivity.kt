package ai.alphacompute.nativeapp.messages

import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.LocalContactPhotoLoader
import android.Manifest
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MessagesActivity : ScreenActionActivity<MessagesScreenFrame>() {
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private val mounts = MessagesScreenMounts()
    private var renderedState: MessagesUiState? = null
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: MessagesStore
    private var isActivityResumed by mutableStateOf(false)
    private var smsObserverRegistered = false
    private var smsChangeJob: Job? = null
    private val smsContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            store.refreshFromSystemTelephony(markActiveThreadRead = isActivityResumed)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        contactPhotoLoader.clearAll()
        store.refreshFromSystemTelephony()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        val brokerProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = brokerProbe)
        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "messages")
        val smsProvider = AndroidSmsSystemProvider(applicationContext)
        val notifications = AndroidMessagesNotifications.create(applicationContext, smsProvider)
        notifications.ensureChannel()
        store = MessagesStore(
            smsProvider = smsProvider,
            replyDraftClient = BinderMessagesReplyDraftClient(probe = brokerProbe),
            notificationController = notifications,
        )
        store.refreshFromSystemTelephony()
        handleIntent(intent)

        setContent {
            AlphaAppTheme {
                CompositionLocalProvider(LocalContactPhotoLoader provides contactPhotoLoader) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { MessagesContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(
                    enabled = (uiState.activeThreadId != null && uiState.attachmentVisit == null) ||
                        (uiState.activeThreadId == null && uiState.newChatDraft == null && uiState.searchQuery.isNotEmpty()),
                ) {
                    if (uiState.activeThreadId != null) {
                        store.closeThread()
                    } else if (uiState.searchQuery.isNotEmpty()) {
                        store.updateSearch("")
                    }
                }

                MessagesScreen(
                    uiState = uiState,
                    mounts = mounts,
                    onSearchChange = store::updateSearch,
                    onSearchPillPlaced = { pill, visible ->
                        mounts.searchPills.placed(pill, visible)
                        currentScreen()
                    },
                    onOpenThread = store::openThread,
                    onCloseThread = store::closeThread,
                    onComposerChange = store::updateComposer,
                    onSendMessage = { store.sendMessage(userInitiatedTap = true) },
                    onRequestReplyDraft = { lifecycleScope.launch { store.generateAiReplyDraft() } },
                    onDismissReplyDraftStatus = store::dismissReplyDraftStatus,
                    onDismissSendError = store::dismissSendError,
                    onDismissDigest = store::dismissDigest,
                    onNewChatDialogChange = store::setNewChatDialogOpen,
                    onNewChatDraftChange = { field, value -> store.updateNewChatDraft(field, value) },
                    onAttachSheetChange = store::setAttachSheetOpen,
                    onStartChat = { name, phone, firstMsg ->
                        store.startOrOpenChat(
                            recipientName = name,
                            phoneNumber = phone,
                            initialMessage = firstMsg,
                            userInitiatedSend = true,
                        )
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
        store.refreshFromSystemTelephony()
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
        registerSmsObserver()
        smsChangeJob?.cancel()
        smsChangeJob = lifecycleScope.launch {
            SmsStoreChangeBus.events.collect {
                store.refreshFromSystemTelephony(markActiveThreadRead = isActivityResumed)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        contactPhotoLoader.clearMisses()
        registerSmsObserver()
        store.refreshFromSystemTelephony(markActiveThreadRead = true)
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        smsChangeJob?.cancel()
        smsChangeJob = null
        unregisterSmsObserver()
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
            smsObserverRegistered = true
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
        return mounts.frame(store.uiState.value.takeIf { it === renderedState }).also(::screenRendered)
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        mounts.foregroundChanged(topResumed)
        foregroundAppBar.setTopResumed(topResumed)
    }

    override fun describeScreen(state: MessagesScreenFrame) = store.messagesScreenSurface(state, mounts)

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            MessagesAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = SmsIntentParser.parse(
            action = intent.action,
            dataUri = intent.dataString,
            smsBodyExtra = intent.getStringExtra("sms_body"),
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
        ) ?: return

        val recipient = parsed.primaryRecipient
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
