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
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private var pickerOwner: ResidentSession? = null
    private val pkpassPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val owner = pickerOwner
        pickerOwner = null
        if (uri?.scheme == "content" && owner != null && owner === activeSession && owner === transport.ownerSession.value) {
            importPkpassFromUri(uri, owner, store)
        }
    }

    private fun isCurrent(session: ResidentSession): Boolean =
        isActivityResumed && session === activeSession && session === transport.ownerSession.value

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
                    passRepository = FileWalletPassRepository(File(noBackupFilesDir, "wallet_passes_v1_${session.ownerScope}.json")),
                )
                store = wallet
                activeSession = session
                sessionScope.launch { wallet.loadPasses() }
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

            LaunchedEffect(isActivityResumed, uiState.passBrightnessBoosted) {
                applyScreenBrightnessBoost(isCurrent(session) && uiState.passBrightnessBoosted)
            }

            BackHandler(enabled = uiState.activeSheet != WalletSheet.NONE) {
                store.closeSheet()
            }

            WalletScreen(
                uiState = uiState,
                onSelectTab = store::selectTab,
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
                onImportPkpassClick = { if (isCurrent(session)) launchPkpassPicker(session) },
                onOpenAddPass = store::openAddPassSheet,
                onSelectAddPassMode = store::selectAddPassMode,
                onSaveManualPass = { draft -> sessionScope.launch { store.addManualPass(draft) } },
                onSaveBankLink = { name, url, accent ->
                    sessionScope.launch { store.addBankLink(name, url, accent) }
                },
                onSelectPass = store::selectPass,
                onTogglePassBrightness = store::togglePassBrightness,
                onCopyPassCode = { code ->
                    if (isCurrent(session) && store.uiState.value.selectedPass?.barcodeValue == code) copyPassCodeToClipboard(code)
                },
                onOpenBankLink = { url ->
                    if (isCurrent(session) && store.uiState.value.passes.any { it.bankUrl == url && !it.archived }) {
                        openBankPortalUrl(url)
                    }
                },
                onTogglePinPass = { id -> sessionScope.launch { store.togglePinPass(id) } },
                onToggleArchivePass = { id -> sessionScope.launch { store.toggleArchivePass(id) } },
                onDeletePass = { id -> sessionScope.launch { store.deletePass(id) } },
                onDismissPassNotice = store::dismissPassNotice,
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
        applyScreenBrightnessBoost(false)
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

    private fun copyPassCodeToClipboard(code: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Pass code", code)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        store.markPassCodeCopied(code)
    }

    private fun launchPkpassPicker(session: ResidentSession) {
        if (pickerOwner != null) return
        pickerOwner = session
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
            pickerOwner = null
            store.reportPassImportError("No file picker is available on this device.")
        }
    }

    private fun importPkpassFromUri(uri: Uri, owner: ResidentSession, store: WalletStore) {
        sessionScope.launch {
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
                if (owner === activeSession && owner === transport.ownerSession.value) store.importPkpass(bytes)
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

    private fun closeSession() {
        if (::sessionScope.isInitialized) sessionScope.cancel()
        applyScreenBrightnessBoost(false)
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
