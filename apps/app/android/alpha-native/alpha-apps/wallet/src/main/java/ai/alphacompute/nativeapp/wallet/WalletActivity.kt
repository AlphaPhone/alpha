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
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WalletActivity : ScreenActionActivity<WalletScreenFrame>() {
    private lateinit var binderProbe: AndroidBinderBrokerProbe
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: WalletStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: WalletUiState? = null
    private val screenFrames = WalletScreenFrames()
    private val placements = ScreenPlacements(Unit) { currentScreen() }
    private var topResumed = false
    private val pkpassPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importPkpassFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        binderProbe = AndroidBinderBrokerProbe(applicationContext)
        transport = ResilientAlphaAgentTransport(probe = binderProbe)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "wallet")
        val apiClient = BinderWalletApiClient(probe = binderProbe, transport = transport)
        val biometric = AndroidWalletBiometricAuthenticator(this)
        val passRepo = FileWalletPassRepository(File(filesDir, "wallet_passes_v1.json"))
        store = WalletStore(
            apiClient = apiClient,
            biometricAuthenticator = biometric,
            passRepository = passRepo,
        )
        lifecycleScope.launch { store.loadPasses() }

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

                LaunchedEffect(isActivityResumed, uiState.passBrightnessBoosted) {
                    applyScreenBrightnessBoost(isActivityResumed && uiState.passBrightnessBoosted)
                }

                BackHandler(enabled = uiState.activeSheet != WalletSheet.NONE) {
                    store.closeSheet()
                }

                WalletScreen(
                    placements = placements,
                    uiState = uiState,
                    onSelectTab = store::selectTab,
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
                    onImportPkpassClick = ::launchPkpassPicker,
                    onOpenAddPass = store::openAddPassSheet,
                    onSelectAddPassMode = store::selectAddPassMode,
                    onSaveManualPass = { draft -> lifecycleScope.launch { store.addManualPass(draft) } },
                    onSaveBankLink = { name, url, accent ->
                        lifecycleScope.launch { store.addBankLink(name, url, accent) }
                    },
                    onSelectPass = store::selectPass,
                    onTogglePassBrightness = store::togglePassBrightness,
                    onCopyPassCode = ::copyPassCodeToClipboard,
                    onOpenBankLink = ::openBankPortalUrl,
                    onTogglePinPass = { id -> lifecycleScope.launch { store.togglePinPass(id) } },
                    onToggleArchivePass = { id -> lifecycleScope.launch { store.toggleArchivePass(id) } },
                    onDeletePass = { id -> lifecycleScope.launch { store.deletePass(id) } },
                    onDismissPassNotice = store::dismissPassNotice,
                    onCloseSheet = store::closeSheet,
                    onDismissNotice = store::dismissNotice,
                    onCoverChanged = ::coverChanged,
                    onReceiveRendered = screenFrames::receiveRendered,
                )

                SideEffect {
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
        applyScreenBrightnessBoost(false)
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        store.cancelPendingAgentOpen()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        this.topResumed = topResumed
        if (!topResumed) screenFrames.leave()
        currentScreen()
    }

    override fun currentScreen(): WalletScreenFrame? {
        val state = displayedState?.takeIf { topResumed && isActivityResumed && it === store.uiState.value }
        return screenFrames.capture(state, placements.visible(Unit)).also(::screenRendered)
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

    private fun copyPassCodeToClipboard(code: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Pass code", code))
        store.markPassCodeCopied(code)
    }

    private fun launchPkpassPicker() {
        try {
            pkpassPickerLauncher.launch(
                arrayOf(
                    "application/vnd.apple.pkpass",
                    "application/zip",
                    "application/octet-stream",
                    "*/*",
                ),
            )
        } catch (_: ActivityNotFoundException) {
            store.reportPassImportError("No file picker is available on this device.")
        }
    }

    private fun importPkpassFromUri(uri: Uri) {
        lifecycleScope.launch {
            store.setImportingPass(true)
            try {
                val bytes = try {
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            WalletPkpassParser.readBoundedBytes(stream, WalletPkpassParser.MAX_ARCHIVE_BYTES)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    store.reportPassImportError("Could not read selected .pkpass file.")
                    return@launch
                }
                if (bytes == null) {
                    store.reportPassImportError("Pass file must be readable and under 2 MB.")
                    return@launch
                }
                store.importPkpass(bytes)
            } finally {
                store.setImportingPass(false)
            }
        }
    }

    private fun openBankPortalUrl(rawUrl: String) {
        if (!store.beginBankLinkOpen()) return
        val target = WalletBankLinkRouting.resolve(rawUrl)
        if (target == null) {
            store.reportBankLinkResult(opened = false)
            return
        }
        val alphaBrowserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(target.url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage(target.preferredBrowserPackage)
        }
        try {
            startActivity(alphaBrowserIntent)
            store.reportBankLinkResult(opened = true)
        } catch (_: ActivityNotFoundException) {
            store.reportBankLinkResult(opened = false)
        }
    }

    private fun applyScreenBrightnessBoost(boosted: Boolean) {
        val attrs = window?.attributes ?: return
        val target = if (boosted) 1.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (attrs.screenBrightness != target) {
            attrs.screenBrightness = target
            window.attributes = attrs
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            WalletAgentOpenHandler.apply(store, verified)
        }
    }
}
