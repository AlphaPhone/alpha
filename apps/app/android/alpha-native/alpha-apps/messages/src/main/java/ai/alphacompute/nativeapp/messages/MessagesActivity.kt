package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState

class MessagesActivity : ScreenActionActivity<MessagesScreenFrame>() {
    private val mounts = MessagesScreenMounts()
    private var renderedState: MessagesUiState? = null
    private lateinit var transport: AlphaAgentTransport
    private lateinit var store: MessagesStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        store = MessagesStore(smsProvider = AndroidSmsSystemProvider(applicationContext))
        store.refreshFromSystemTelephony()
        handleIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState = store.uiState.collectAsState().value

                BackHandler(enabled = uiState.activeThreadId != null && uiState.attachmentVisit == null) {
                    store.closeThread()
                }

                MessagesScreen(
                    uiState = uiState,
                    mounts = mounts,
                    onSearchChange = store::updateSearch,
                    onOpenThread = store::openThread,
                    onCloseThread = store::closeThread,
                    onComposerChange = store::updateComposer,
                    onSendMessage = { store.sendMessage(userInitiatedTap = true) },
                    onSendAttachmentCaption = { caption ->
                        store.sendMessage(explicitBody = caption, userInitiatedTap = true)
                    },
                    onDismissDigest = store::dismissDigest,
                    onNewChatDialogChange = store::setNewChatDialogOpen,
                    onNewChatDraftChange = store::updateNewChatDraft,
                    onAttachSheetChange = store::setAttachSheetOpen,
                    onStartChat = { name, phone, firstMsg ->
                        store.startOrOpenChat(
                            recipientName = name,
                            phoneNumber = phone,
                            initialMessage = firstMsg,
                            userInitiatedSend = true,
                        )
                    },
                )
                SideEffect {
                    renderedState = uiState
                    currentScreen()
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
        store.refreshFromSystemTelephony()
    }

    override fun onStop() {
        transport.disconnect()
        super.onStop()
    }

    override fun currentScreen(): MessagesScreenFrame? {
        return mounts.frame(store.uiState.value.takeIf { it === renderedState }).also(::screenRendered)
    }

    override fun describeScreen(state: MessagesScreenFrame) = store.messagesScreenSurface(state, mounts)

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SENDTO || intent.action == Intent.ACTION_SEND) {
            val number = intent.data?.schemeSpecificPart?.trim().orEmpty()
            val draftBody = intent.getStringExtra("sms_body")
                ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: ""
            if (number.isNotEmpty()) {
                // Strictly pre-fills draft only; NEVER auto-sends on intent launch!
                store.startOrOpenChat(
                    recipientName = number,
                    phoneNumber = number,
                    initialMessage = draftBody,
                    userInitiatedSend = false,
                )
            }
        }
    }
}
