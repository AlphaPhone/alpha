package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WalletActivity : ScreenActionActivity<WalletScreenFrame>() {
    private lateinit var binderProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: WalletStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private var pendingIntent: Intent? = null
    private var loaded = false
    private lateinit var sessionScope: CoroutineScope
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: WalletUiState? = null
    private val screenFrames = WalletScreenFrames()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        binderProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = binderProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "wallet")
        pendingIntent = intent
        lifecycleScope.launch {
            transport.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                closeSession()
                if (session == null) return@collect
                sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
                val wallet = WalletStore(
                    apiClient = BinderWalletApiClient(binderProbe.forSession(session)),
                    biometricAuthenticator = AndroidWalletBiometricAuthenticator(this@WalletActivity),
                )
                store = wallet
                activeSession = session
                sessionScope.launch {
                    wallet.refresh()
                    if (activeSession === session && session === transport.ownerSession.value) {
                        loaded = true
                        deliverPending()
                    }
                }
            }
        }

        setContent {
            val session = activeSession
            val observed by transport.ownerSession.collectAsState()
            if (session == null || session !== observed) {
                AlphaAppTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = transport::connect) { Text("Waiting for Alpha. Retry") }
                    }
                }
                return@setContent
            }
            key(session) { AccountScreen(session, store, sessionScope) }
        }
    }

    @Composable
    private fun AccountScreen(session: ResidentSession, store: WalletStore, sessionScope: CoroutineScope) {
        val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = themeMode) {
            val uiState by store.uiState.collectAsState()
            val contextSnapshot = remember(uiState) { WalletContextBuilder.fromState(uiState) }

            LaunchedEffect(isActivityResumed, contextSnapshot) {
                if (isActivityResumed && session === transport.ownerSession.value) {
                    contextPublisher.publish(contextSnapshot)
                }
            }

            BackHandler(enabled = uiState.activeSheet != WalletSheet.NONE) {
                store.closeSheet()
            }

            WalletScreen(
                uiState = uiState,
                onRefresh = { sessionScope.launch { store.refresh() } },
                onCreateWallet = { sessionScope.launch { store.createWallet() } },
                onSwitchWallet = { on -> sessionScope.launch { store.switchWallet(on) } },
                onOpenReceive = { store.openReceiveSheet() },
                onSelectReceiveFamily = store::selectReceiveFamily,
                onCopyAddress = { address ->
                    if (session === transport.ownerSession.value && session === activeSession) {
                        copyAddressToClipboard(address)
                    }
                },
                onOpenSend = store::openSendSheet,
                onSelectSendHolding = store::selectSendHolding,
                onUpdateSendRecipient = store::updateSendRecipient,
                onUpdateSendAmount = store::updateSendAmount,
                onFillMaxAmount = store::fillMaxSendAmount,
                onSubmitSendForReview = { sessionScope.launch { store.submitSendForReview() } },
                onOpenTransferReview = { id -> sessionScope.launch { store.openTransferReview(id) } },
                onApproveActiveReview = { sessionScope.launch { store.approveActiveReview() } },
                onDeclineTransferRequest = { id -> sessionScope.launch { store.declineTransferRequest(id) } },
                onResolveAgentApproval = { item, approve ->
                    sessionScope.launch { store.resolveAgentApproval(item, approve) }
                },
                onCloseSheet = store::closeSheet,
                onDismissNotice = store::dismissNotice,
                onCoverChanged = ::coverChanged,
            )

            SideEffect {
                displayedState = uiState
                currentScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        rejectPending()
        pendingIntent = intent
        deliverPending()
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        if (loaded && activeSession != null && activeSession === transport.ownerSession.value &&
            !store.uiState.value.isDeciding && !store.uiState.value.isLoading
        ) {
            val wallet = store
            sessionScope.launch { wallet.refresh() }
        }
        deliverPending()
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        rejectPending()
        closeSession()
        transport.disconnect()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): WalletScreenFrame? {
        val state = displayedState?.takeIf {
            activeSession != null && activeSession === transport.ownerSession.value && it === store.uiState.value
        }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: WalletScreenFrame) = store.walletScreenSurface(state)

    private fun coverChanged(token: Any, mounted: Boolean) {
        screenFrames.coverChanged(token, mounted)
        currentScreen()
    }

    private fun copyAddressToClipboard(address: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Wallet address", address))
        store.markAddressCopied(address)
    }

    private fun closeSession() {
        if (::sessionScope.isInitialized) sessionScope.cancel()
        activeSession = null
        loaded = false
        displayedState = null
        contextPublisher.clear()
        currentScreen()
    }

    private fun rejectPending() {
        AlphaNativeAgentOpenActivity.consumeHandoff(pendingIntent, null)
        pendingIntent = null
    }

    private fun deliverPending() {
        val intent = pendingIntent ?: return
        if (!loaded || !isActivityResumed || activeSession == null || activeSession !== transport.ownerSession.value) return
        pendingIntent = null
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            WalletAgentOpenHandler.apply(store, verified)
        }
    }
}
