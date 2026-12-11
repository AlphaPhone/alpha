package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class WalletActivity : ScreenActionActivity<WalletScreenFrame>() {
    private lateinit var binderProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: WalletStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: WalletUiState? = null
    private val screenFrames = WalletScreenFrames()
    private val placements = ScreenPlacements(Unit) { currentScreen() }
    private var displayedTab = WalletSectionTab.CRYPTO

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        binderProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = binderProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "wallet")
        val apiClient = BinderWalletApiClient(probe = binderProbe, transport = transport)
        val biometric = AndroidWalletBiometricAuthenticator(this)
        store = WalletStore(
            apiClient = apiClient,
            biometricAuthenticator = biometric,
        )

        handleIncomingIntent(intent)

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val connectionState by transport.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { WalletContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                LaunchedEffect(connectionState.mode) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        store.refresh()
                    }
                }

                BackHandler(enabled = uiState.activeSheet != WalletSheet.NONE) {
                    store.closeSheet()
                }

                val activeTab = screenFrames.selected.collectAsState().value
                WalletScreen(
                    activeTab = activeTab,
                    onSelectTab = screenFrames::select,
                    placements = placements,
                    uiState = uiState,
                    onRefresh = { lifecycleScope.launch { store.refresh() } },
                    onCreateWallet = { lifecycleScope.launch { store.createWallet() } },
                    onSwitchWallet = { on -> lifecycleScope.launch { store.switchWallet(on) } },
                    onOpenReceive = { store.openReceiveSheet() },
                    onSelectReceiveFamily = store::selectReceiveFamily,
                    onCopyAddress = ::copyAddressToClipboard,
                    onOpenSend = store::openSendSheet,
                    onSelectSendHolding = store::selectSendHolding,
                    onUpdateSendRecipient = store::updateSendRecipient,
                    onUpdateSendAmount = store::updateSendAmount,
                    onFillMaxAmount = store::fillMaxSendAmount,
                    onSubmitSendForReview = { lifecycleScope.launch { store.submitSendForReview() } },
                    onOpenTransferReview = { id -> lifecycleScope.launch { store.openTransferReview(id) } },
                    onApproveActiveReview = { lifecycleScope.launch { store.approveActiveReview() } },
                    onDeclineTransferRequest = { id -> lifecycleScope.launch { store.declineTransferRequest(id) } },
                    onResolveAgentApproval = { item, approve ->
                        lifecycleScope.launch { store.resolveAgentApproval(item, approve) }
                    },
                    onCloseSheet = store::closeSheet,
                    onDismissNotice = store::dismissNotice,
                    onCoverChanged = ::coverChanged,
                    onReceiveRendered = screenFrames::receiveRendered,
                )

                SideEffect {
                    displayedTab = activeTab
                    displayedState = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenFrames.leave()
        screenRendered(null)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
        lifecycleScope.launch { store.refresh() }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
    }

    override fun onPause() {
        isActivityResumed = false
        screenFrames.leave()
        screenRendered(null)
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): WalletScreenFrame? {
        val state = displayedState?.takeIf { isActivityResumed && it === store.uiState.value }
        return screenFrames.capture(state, displayedTab, placements.visible(Unit)).also(::screenRendered)
    }

    override fun describeScreen(state: WalletScreenFrame) = screenFrames.surface(store, state)

    private fun coverChanged(token: Any, mounted: Boolean) {
        screenFrames.coverChanged(token, mounted)
        currentScreen()
    }

    private fun copyAddressToClipboard(address: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Wallet address", address))
        store.markAddressCopied(address)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            WalletAgentOpenHandler.apply(store, verified)
        }
    }
}
