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
import androidx.compose.runtime.getValue

class MessagesActivity : ScreenActionActivity<MessagesUiState>() {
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
                val uiState by store.uiState.collectAsState()

                BackHandler(enabled = uiState.activeThreadId != null) {
                    store.closeThread()
                }

                MessagesScreen(
                    uiState = uiState,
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
                SideEffect { screenRendered(uiState) }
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

    override fun currentScreen() = store.uiState.value

    override fun describeScreen(state: MessagesUiState) = store.messagesScreenSurface(state)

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
