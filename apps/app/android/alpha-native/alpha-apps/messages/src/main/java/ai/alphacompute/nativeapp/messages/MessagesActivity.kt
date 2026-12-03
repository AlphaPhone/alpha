package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

class MessagesActivity : ComponentActivity() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var store: MessagesStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        store = MessagesStore()

        if (intent?.action == Intent.ACTION_SENDTO) {
            val number = intent.data?.schemeSpecificPart?.trim().orEmpty()
            if (number.isNotEmpty()) {
                store.startOrOpenChat(recipientName = number, phoneNumber = number)
            }
        }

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
                    onSendMessage = { store.sendMessage() },
                    onSendAttachmentCaption = { caption -> store.sendMessage(explicitBody = caption) },
                    onDismissDigest = store::dismissDigest,
                    onNewChatDialogChange = store::setNewChatDialogOpen,
                    onAttachSheetChange = store::setAttachSheetOpen,
                    onStartChat = store::startOrOpenChat,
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
