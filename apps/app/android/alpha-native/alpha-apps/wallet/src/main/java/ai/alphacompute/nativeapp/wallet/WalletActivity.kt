package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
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
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class WalletTask(application: Application) : AndroidViewModel(application) {
    private val probe = AndroidBinderBrokerProbe(application)
    val transport: AlphaAgentTransport = ResilientAlphaAgentTransport(probe = probe)
    private val current = MutableStateFlow<Account?>(null)
    val account = current.asStateFlow()
    val picker = PassPicker()

    inner class Account(val owner: ResidentSession) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        val store = WalletStore(
            apiClient = BinderWalletApiClient(probe.forSession(owner)),
            biometricAuthenticator = AndroidWalletBiometricAuthenticator(getApplication<Application>()),
            passRepository = FileWalletPassRepository.forOwner(
                getApplication<Application>().noBackupFilesDir, owner, transport.ownerSession,
            ),
        )
    }

    init {
        viewModelScope.launch {
            transport.ownerSession.collect { owner ->
                current.value?.scope?.cancel()
                current.value = owner?.let { Account(it) }
            }
        }
    }

    fun acceptPassResult(uri: Uri?) {
        val account = current.value
        val visit = picker.take(transport.ownerSession.value, account?.store?.passVisit) ?: return
        if (uri == null || account == null || account.owner !== transport.ownerSession.value) return
        val store = account.store
        val context = getApplication<Application>()
        fun canRead(): Boolean = uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
            context.checkUriPermission(
                uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
            ) == PackageManager.PERMISSION_GRANTED
        account.scope.launch {
            store.setImportingPass(true)
            try {
                val bytes = withContext(Dispatchers.IO) {
                    if (!canRead()) throw SecurityException()
                    context.contentResolver.openInputStream(uri)?.use { WalletPkpassParser.readBoundedBytes(it) }
                }
                if (account.owner !== transport.ownerSession.value || store.passVisit != visit) return@launch
                if (!canRead()) throw SecurityException()
                if (bytes == null) {
                    store.reportPassImportError("Pass file must be readable and under 2 MB.")
                } else {
                    store.importPkpass(bytes, visit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (store.passVisit == visit) store.reportPassImportError("Could not read selected .pkpass file.")
            } finally {
                store.setImportingPass(false)
            }
        }
    }

    override fun onCleared() {
        current.value?.scope?.cancel()
        transport.disconnect()
    }
}

class WalletActivity : ScreenActionActivity<WalletScreenFrame>() {
    private val task by viewModels<WalletTask>()
    private val transport get() = task.transport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: WalletStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val pendingOpen = PendingWalletOpen<Intent> { intent, owner ->
        val current = owner?.takeIf { isCurrent(it) && AlphaCrossAppIntents.isUnlocked(this) }
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, current)
    }
    private var loaded = false
    private lateinit var sessionScope: CoroutineScope
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: WalletUiState? = null
    private val screenFrames = WalletScreenFrames()
    private val placements = ScreenPlacements(WalletSheet.NONE) { currentScreen() }
    private var topResumed by mutableStateOf(false)
    private val pkpassPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        task.acceptPassResult(uri)
    }

    private fun isCurrent(session: ResidentSession): Boolean =
        isActivityResumed && session === activeSession && session === transport.ownerSession.value

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "wallet")
        if (savedInstanceState == null) pendingOpen.replace(intent)
        lifecycleScope.launch {
            task.account.collect { account ->
                if (activeSession === account?.owner) return@collect
                closeSession()
                if (account == null || account.owner !== transport.ownerSession.value) return@collect
                val session = account.owner
                sessionScope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
                val wallet = account.store
                store = wallet
                activeSession = session
                account.scope.launch { wallet.loadPasses() }
                sessionScope.launch {
                    wallet.refresh()
                    if (activeSession === session && session === transport.ownerSession.value) {
                        loaded = true
                        wallet.uiState.collect { state ->
                            if (!state.isLoading) deliverPending()
                        }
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
            val account = task.account.collectAsState().value
            if (account != null && account.owner === session) {
                key(session) { AccountScreen(session, account.store, sessionScope, account.scope) }
            }
        }
    }

    @Composable
    private fun AccountScreen(
        session: ResidentSession,
        store: WalletStore,
        sessionScope: CoroutineScope,
        passScope: CoroutineScope,
    ) {
        val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
        AlphaAppTheme(themeMode = themeMode) {
            val uiState by store.uiState.collectAsState()
            val contextSnapshot = remember(uiState) { WalletContextBuilder.fromState(uiState) }

            LaunchedEffect(isActivityResumed, topResumed, uiState) {
                if (session === activeSession && uiState.isForeground(
                        topResumed && isActivityResumed, session, transport.ownerSession.value, store.uiState.value,
                    )
                ) contextPublisher.publish(contextSnapshot) else contextPublisher.clear()
            }

            LaunchedEffect(isActivityResumed, uiState.passBrightnessBoosted) {
                applyScreenBrightnessBoost(isCurrent(session) && uiState.passBrightnessBoosted)
            }

            BackHandler(enabled = uiState.activeSheet != WalletSheet.NONE) {
                store.closeSheet()
            }

            val visit = store.passVisit
            WalletScreen(
                placements = placements,
                uiState = uiState,
                onSelectTab = store::selectTab,
                onRefresh = {
                    if (uiState.activeTab == WalletSectionTab.PASSES) {
                        passScope.launch { store.loadPasses(refresh = true) }
                    } else {
                        sessionScope.launch { store.refresh() }
                    }
                },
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
                onUpdatePassEditor = store::updatePassEditor,
                onSaveManualPass = { draft ->
                    if (isCurrent(session)) passScope.launch {
                        store.submitPass(visit, AddPassMode.MANUAL) { store.addManualPass(draft) }
                    }
                },
                onSaveBankLink = { name, url, accent ->
                    if (isCurrent(session)) passScope.launch {
                        store.submitPass(visit, AddPassMode.BANK) { store.addBankLink(name, url, accent) }
                    }
                },
                onSelectPass = store::selectPass,
                onTogglePassBrightness = store::togglePassBrightness,
                onCopyPassCode = { code ->
                    if (isCurrent(session) && store.uiState.value.selectedPass?.barcodeValue == code) copyPassCodeToClipboard(code)
                },
                onOpenBankLink = { url ->
                    if (isCurrent(session) && store.passVisit == visit && store.uiState.value.passes.any {
                            it.kind == PassKind.BANK_LINK && it.bankUrl == url && !it.archived
                        }
                    ) {
                        openBankPortalUrl(url)
                    }
                },
                onTogglePinPass = { id ->
                    if (isCurrent(session) && store.passVisit == visit) passScope.launch { store.togglePinPass(id) }
                },
                onToggleArchivePass = { id ->
                    if (isCurrent(session) && store.passVisit == visit) passScope.launch { store.toggleArchivePass(id) }
                },
                onDeletePass = { id ->
                    if (isCurrent(session) && store.passVisit == visit) passScope.launch { store.deletePass(id) }
                },
                onDismissPassNotice = store::dismissPassNotice,
                onCloseSheet = store::closeSheet,
                onDismissNotice = store::dismissNotice,
                onCoverChanged = ::coverChanged,
            )

            SideEffect {
                if (uiState.requiresSecureWindow) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else if (session === transport.ownerSession.value) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                displayedState = uiState
                currentScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenFrames.leave()
        screenRendered(null)
        setIntent(intent)
        pendingOpen.replace(intent)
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
            !store.uiState.value.isCryptoBusy
        ) {
            val wallet = store
            sessionScope.launch { wallet.refresh() }
        }
        deliverPending()
    }

    override fun onPause() {
        isActivityResumed = false
        pendingOpen.cancel()
        screenFrames.leave()
        screenRendered(null)
        applyScreenBrightnessBoost(false)
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        pendingOpen.cancel()
        closeSession()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        this.topResumed = topResumed
        if (!topResumed) {
            screenFrames.leave()
            contextPublisher.clear()
        }
        currentScreen()
    }

    override fun currentScreen(): WalletScreenFrame? {
        val state = displayedState?.takeIf {
            it.isForeground(topResumed && isActivityResumed, activeSession, transport.ownerSession.value, store.uiState.value)
        }
        return screenFrames.capture(state, state?.let { placements.visible(it.activeSheet) }.orEmpty()).also(::screenRendered)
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
        val clip = ClipData.newPlainText("Pass code", code)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        store.markPassCodeCopied(code)
    }

    private fun launchPkpassPicker(session: ResidentSession) {
        if (store.uiState.value.isImportingPass || !task.picker.begin(session, store.passVisit)) return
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
            task.picker.cancel()
            store.reportPassImportError("No file picker is available on this device.")
        } catch (_: SecurityException) {
            task.picker.cancel()
            store.reportPassImportError("File selection is not allowed on this device.")
        }
    }

    private fun openBankPortalUrl(rawUrl: String) {
        if (!store.beginBankLinkOpen()) return
        val target = WalletBankLinkRouting.resolve(rawUrl)
        if (target == null || packageManager.checkSignatures(packageName, target.preferredBrowserPackage) !=
            PackageManager.SIGNATURE_MATCH
        ) {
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
        } catch (_: SecurityException) {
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
        screenFrames.leave()
        screenRendered(null)
        if (::sessionScope.isInitialized) sessionScope.cancel()
        if (activeSession != null) {
            pendingOpen.cancel()
            store.detachCrypto()
        }
        applyScreenBrightnessBoost(false)
        activeSession = null
        loaded = false
        displayedState = null
        contextPublisher.clear()
        currentScreen()
    }

    private fun deliverPending() {
        val owner = activeSession ?: return
        pendingOpen.deliver(store, owner, transport.ownerSession.value, loaded, isActivityResumed)
    }
}
