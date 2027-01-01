package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.WithholdScreen
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeui.theme.AlphaNativeTheme
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.resolveIsDarkTheme
import ai.alphacompute.os.settings.carrier.CarrierSetupActivity
import ai.alphacompute.os.settings.device.AndroidDevicePrivacyAdapter
import ai.alphacompute.os.settings.device.DevicePrivacyController
import ai.alphacompute.os.settings.device.DevicePrivacyRoute
import ai.alphacompute.os.settings.screens.AccountBillingScreen
import ai.alphacompute.os.settings.screens.PlanSwitchDialog
import ai.alphacompute.os.settings.screens.DevicePrivacyScreen
import ai.alphacompute.os.settings.screens.HubScreen
import ai.alphacompute.os.settings.screens.LinuxTerminalScreen
import ai.alphacompute.os.settings.screens.LocalAiScreen
import ai.alphacompute.os.settings.screens.NotificationsScreen
import ai.alphacompute.os.settings.screens.PasswordVaultScreen
import ai.alphacompute.os.settings.screens.PhoneUseScreen
import ai.alphacompute.os.settings.screens.ProviderKeysScreen
import ai.alphacompute.os.settings.screens.SandboxedPlayScreen
import ai.alphacompute.os.settings.screens.SystemUpdatesScreen
import ai.alphacompute.os.settings.screens.ThemesScreen
import ai.alphacompute.os.settings.screens.VaultWindowProtection
import ai.alphacompute.os.settings.screens.VisibleSettingsChoices
import ai.alphacompute.os.settings.vault.PasswordVaultUiState
import ai.alphacompute.os.settings.vault.VaultClipboard
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import ai.alphacompute.nativeipc.SandboxedPlayStateMachine
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map

/**
 * Pure native Android 16 Material 3 Expressive entry activity for Alpha OS Settings.
 *
 * Registered for stock Android Settings homepage injection (`com.android.settings.action.IA_SETTINGS`,
 * category `com.android.settings.category.ia.homepage`) and direct launcher access (`Alpha Settings`).
 */
class AlphaSettingsHubActivity : ScreenActionActivity<SettingsScreenFrame>() {
    companion object {
        const val EXTRA_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val EXTRA_THEME = "ai.alphacompute.os.settings.EXTRA_THEME"

        internal fun shouldConsumeLaunch(flags: Int, restored: Boolean = false): Boolean =
            !restored && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

        internal fun shortcutRoute(page: String?, theme: String?): String? = when {
            DevicePrivacyRoute.matches(page) -> DevicePrivacyRoute.ROUTE
            page == "google" -> AlphaSettingsRoute.ACCOUNT
            !page.isNullOrBlank() -> AlphaSettingsRoute.normalize(page)
            AlphaThemeMode.fromId(theme) != null -> AlphaSettingsRoute.THEMES
            else -> null
        }
    }

    private val viewModel: AlphaOsSettingsViewModel by viewModels()
    private lateinit var devicePrivacyController: DevicePrivacyController
    private var deviceRead: Job? = null
    private var requestedRoute by mutableStateOf<String?>(null)
    private var routeRequestNonce by mutableIntStateOf(0)
    private var driveFocusRequest by mutableStateOf<Int?>(null)
    private var pendingUpdateCheck: Int? = null
    private val routeFrames = SettingsRouteFrames<NavBackStackEntry>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        devicePrivacyController = DevicePrivacyController(AndroidDevicePrivacyAdapter(applicationContext))
        if (shouldConsumeLaunch(intent?.flags ?: 0, restored = savedInstanceState != null)) {
            applyLaunchIntent(intent, newIntent = false)
        }

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val isDark = resolveIsDarkTheme(state.themes.activeThemeMode, systemDark)

            DisposableEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
                onDispose {}
            }

            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides ai.alphacompute.nativeapp.common.theme.rememberAlphaTextDensity(),
                ai.alphacompute.nativeapp.common.theme.LocalAlphaTextScaleApplied provides true,
            ) {
                AlphaNativeTheme(
                    themeMode = state.themes.activeThemeMode,
                    systemDarkTheme = systemDark,
                ) {
                    AlphaSettingsNavApp(
                        viewModel = viewModel,
                        devicePrivacyController = devicePrivacyController,
                        foregroundVisit = { foregroundVisitToken },
                        requestedRoute = requestedRoute,
                        routeRequestNonce = routeRequestNonce,
                        takeUpdateCheck = ::takeUpdateCheck,
                        driveFocusRequest = driveFocusRequest,
                        onDriveFocusHandled = { if (driveFocusRequest == it) driveFocusRequest = null },
                        routeFrames = routeFrames,
                        onRouteRendered = ::routeRendered,
                        onRouteChanged = {
                            routeFrames.changed()
                            screenRendered(null)
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingUpdateCheck = null
        if (!shouldConsumeLaunch(intent.flags)) return
        setIntent(intent)
        applyLaunchIntent(intent, newIntent = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) VaultClipboard.expire(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onSettingsResumed()
        deviceRead = lifecycleScope.launch {
            launch { devicePrivacyController.refreshBattery() }
            devicePrivacyController.refresh()
        }
    }

    override fun onPause() {
        deviceRead?.cancel()
        deviceRead = null
        super.onPause()
    }

    override fun currentScreen() = routeFrames.current().also(::screenRendered)

    override fun screenDescription(state: SettingsScreenFrame) = state.settingsChoices?.let { choices ->
        Bundle().apply { putStringArray(NativeSettingsScreen.CHOICES, NativeSettingsScreen.encode(choices)) }
    }

    override fun describeScreen(state: SettingsScreenFrame) = state.describe()

    private fun routeRendered(entry: NavBackStackEntry, visit: () -> SettingsScreenFrame?) {
        routeFrames.rendered(entry, visit)
        screenRendered(visit())
    }

    override fun onStop() {
        pendingUpdateCheck = null
        super.onStop()
    }

    private fun trustedUpdateEntry(newIntent: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 35) return false
        return runCatching {
            val caller = if (newIntent) currentCaller else initialCaller
            caller.getPackage() == AlphaIpcContract.CORE_PACKAGE &&
                caller.uid == packageManager.getPackageUid(AlphaIpcContract.CORE_PACKAGE, 0) &&
                AlphaIpcContract.hasSameSignatureAsCore(this)
        }.getOrDefault(false)
    }

    private fun takeUpdateCheck(nonce: Int): Boolean {
        if (pendingUpdateCheck != nonce) return false
        pendingUpdateCheck = null
        return nonce == routeRequestNonce && AlphaIpcContract.isInteractiveAndUnlocked(this)
    }

    private fun applyLaunchIntent(launchIntent: Intent?, newIntent: Boolean) {
        val page = launchIntent?.getStringExtra(EXTRA_ROUTE)
        shortcutRoute(page, launchIntent?.getStringExtra(EXTRA_THEME))?.let { route ->
            requestedRoute = route
            routeRequestNonce += 1
            if (page == AlphaSettingsRoute.UPDATES && launchIntent?.action == "ai.alphacompute.os.settings.OPEN" &&
                trustedUpdateEntry(newIntent)
            ) pendingUpdateCheck = routeRequestNonce
        }
        // Navigation only. The owner still chooses the level of access and confirms in Google.
        driveFocusRequest = routeRequestNonce.takeIf {
            page == "google" || (page == AlphaSettingsRoute.ACCOUNT &&
                launchIntent?.getBooleanExtra("ai.alphacompute.os.settings.FOCUS_GOOGLE_DRIVE", false) == true)
        }
    }
}

internal fun accountRouteObserver(onLeave: () -> Unit): (String?) -> Unit {
    var inAccount = false
    return { route ->
        val wasInAccount = inAccount
        inAccount = route == AlphaSettingsRoute.ACCOUNT
        if (wasInAccount && !inAccount) onLeave()
    }
}

@Composable
private fun AlphaSettingsNavApp(
    viewModel: AlphaOsSettingsViewModel,
    devicePrivacyController: DevicePrivacyController,
    foregroundVisit: () -> Any?,
    requestedRoute: String?,
    routeRequestNonce: Int,
    takeUpdateCheck: (Int) -> Boolean,
    driveFocusRequest: Int?,
    onDriveFocusHandled: (Int) -> Unit,
    routeFrames: SettingsRouteFrames<NavBackStackEntry>,
    onRouteRendered: (NavBackStackEntry, () -> SettingsScreenFrame?) -> Unit,
    onRouteChanged: () -> Unit,
) {
    val navController = rememberNavController()
    val vaultProtection = remember { VaultWindowProtection() }
    val records = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshAccountBilling()
    }
    val confirmation = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.coreConfirmationReturned(result.resultCode == Activity.RESULT_OK)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val accountState by viewModel.accountState.collectAsStateWithLifecycle()
    val updatesState by viewModel.updatesState.collectAsStateWithLifecycle()
    val vaultState by viewModel.vaultState.collectAsState()
    val providerKeysState by viewModel.providerKeysState.collectAsStateWithLifecycle()
    val devicePrivacyState by devicePrivacyController.state.collectAsStateWithLifecycle()
    val seeScreenEnabled by viewModel.seeScreenEnabled.collectAsStateWithLifecycle()
    val askBeforeActingEnabled by viewModel.askBeforeActingEnabled.collectAsStateWithLifecycle()
    val linuxClipboardFeedback by viewModel.linuxClipboardFeedback.collectAsStateWithLifecycle()

    DisposableEffect(navController, viewModel) {
        val accountRoute = accountRouteObserver(viewModel::closeEmailSignInForm)
        val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
            accountRoute(destination.route)
            onRouteChanged()
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }

    LaunchedEffect(requestedRoute, routeRequestNonce) {
        val target = requestedRoute ?: return@LaunchedEffect
        if (navController.currentDestination?.route != target) {
            navController.navigate(target) {
                popUpTo(AlphaSettingsRoute.HUB) { inclusive = (target == AlphaSettingsRoute.HUB) }
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = AlphaSettingsRoute.HUB,
    ) {
        composable(AlphaSettingsRoute.HUB) { entry ->
            val navigate = remember(navController) {
                { section: SettingsHubSection ->
                    navController.navigate(section.route) { launchSingleTop = true }
                    navController.currentBackStackEntry?.takeIf { it.destination.route == section.route }
                }
            }
            val visit = remember(entry, navigate, routeFrames) {
                SettingsHubVisit(
                    current = { navController.presents(entry) },
                    navigate = { section ->
                        val destination = navigate(section)
                        if (destination == null) null else routeFrames.confirm(
                            destination, section,
                            destination.lifecycle.currentStateFlow.map { it == Lifecycle.State.RESUMED },
                        ) { navController.currentBackStackEntry === destination }
                    },
                )
            }
            fun reportHub() {
                if (navController.currentBackStackEntry === entry) onRouteRendered(entry, visit::frame)
            }
            val resident by viewModel.residentSession.collectAsStateWithLifecycle()
            val hubView = androidx.compose.ui.platform.LocalView.current
            HubScreen(
                state = state,
                serving = resident != null,
                accountState = accountState,
                updatesState = updatesState,
                vaultState = vaultState,
                providerKeysState = providerKeysState,
                devicePrivacyState = devicePrivacyState,
                onNavigate = { navigate(it.destination) },
                onLinkPlaced = { mounted, coordinates ->
                    visit.placed(mounted, coordinates::fullyVisibleInWindow)
                    reportHub()
                },
                onLinkRemoved = { mounted ->
                    visit.removed(mounted)
                    reportHub()
                },
                onOpenCarrierSetup = {
                    if (navController.presents(entry) && foregroundVisit() != null && hubView.hasWindowFocus()) {
                        hubView.context.startActivity(Intent(hubView.context, CarrierSetupActivity::class.java))
                    }
                },
                onOpenWelcomeSetup = viewModel::openWelcomeSetup,
                onOpenAndroidSettings = { viewModel.openAndroidSettings() },
            )
            SideEffect { reportHub() }
        }

        composable(AlphaSettingsRoute.ACCOUNT) { entry ->
            SettingsDetail(SettingsHubSection.ACCOUNT, entry, navController, onRouteRendered) { back ->
                val reviewed = accountState
                val resident by viewModel.residentSession.collectAsStateWithLifecycle()
                val view = androidx.compose.ui.platform.LocalView.current
                val visit = foregroundVisit()
                val currentEntry by navController.currentBackStackEntryAsState()
                val entryState by entry.lifecycle.currentStateFlow.collectAsState()
                val accountCurrent = {
                    visit != null && foregroundVisit() === visit && view.hasWindowFocus() && navController.presents(entry)
                }
                PlanSwitchDialog(
                    reviewed.planSwitch,
                    viewModel::decidePlanSwitch,
                    onLeave = viewModel::leaveBilling,
                    onEnter = viewModel::enterBilling,
                )
                AccountBillingScreen(
                    state = reviewed,
                    ownerReviewReady = visit != null && currentEntry === entry &&
                        entryState == Lifecycle.State.RESUMED && LocalWindowInfo.current.isWindowFocused,
                    driveFocusRequest = driveFocusRequest,
                    onDriveFocusHandled = onDriveFocusHandled,
                    onBack = back,
                    onRefresh = viewModel::refreshAccountBilling,
                    onOpenSignIn = viewModel::openAccountSignIn,
                    onStartGoogleSignIn = viewModel::startGoogleSignIn,
                    onOpenEmailSignIn = viewModel::openEmailSignInForm,
                    onCloseEmailSignIn = viewModel::closeEmailSignInForm,
                    onSendEmailCode = viewModel::sendEmailSignInCode,
                    onRetrySms = viewModel::retrySmsCode,
                    onVerifyEmailCode = viewModel::verifyEmailSignInCode,
                    onSignOut = { viewModel.signOutAccount(reviewed.signIn) },
                    onChoosePlan = { viewModel.chooseBillingPlan(it, reviewed) },
                    onCheckPayment = { viewModel.checkPayment(reviewed) },
                    onOpenBillingPortal = { viewModel.openBillingPortal(reviewed) },
                    onOpenInvoice = { viewModel.openBillingInvoice(it, reviewed) },
                    onCancelSubscription = { viewModel.cancelSubscription(reviewed) },
                    onKeepSubscription = { viewModel.keepSubscription(reviewed) },
                    onRedeemCode = { viewModel.redeemSubscriptionCode(it, reviewed, accountCurrent) },
                    onCopyReferralCode = { viewModel.copyReferralCode(reviewed, accountCurrent) },
                    onShareReferralCode = { viewModel.shareReferralCode(reviewed, accountCurrent) },
                    onApplyReferralCode = { viewModel.applyReferralCode(it, reviewed, accountCurrent) },
                    onConnectGoogle = { drive, owner -> viewModel.connectGoogleAccount(drive, owner, accountCurrent) },
                    onDisconnectGoogle = { grantId ->
                        viewModel.disconnectGoogleAccount(grantId, reviewed) {
                            visit != null && foregroundVisit() === visit && navController.presents(entry)
                        }
                    },
                    onUpdateGoogleConsent = viewModel::updateAgentGoogleConsent,
                    serving = resident != null,
                    onStartResidentAgent = { viewModel.startResidentAgent(reviewed, accountCurrent) },
                    onReviewRecords = {
                        viewModel.reviewRecords(reviewed, accountCurrent) { ticket ->
                            records.launch(Intent().setClassName(AlphaIpcContract.CORE_PACKAGE, AlphaIpcContract.CORE_RECORDS_ACTIVITY)
                                .putExtra(AlphaIpcContract.EXTRA_RECORDS_TICKET, ticket))
                        }
                    },
                    onReconnectResidentAgent = viewModel::reconnectResidentAgent,
                    onUpgradeGoogleMailLease = { viewModel.upgradeGoogleMailLease(reviewed.signIn, accountCurrent) },
                )
            }
        }

        composable(AlphaSettingsRoute.UPDATES) { entry ->
            LaunchedEffect(entry, routeRequestNonce) {
                entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    viewModel.observeSystemUpdates {
                        takeUpdateCheck(routeRequestNonce) && navController.presents(entry)
                    }
                }
            }
            val refresh = remember(entry, navController) {
                UpdateRefreshVisit(
                    foreground = { foregroundVisit().takeIf { navController.presents(entry) } },
                    live = { viewModel.updatesState.value },
                    refresh = viewModel::refreshSystemUpdates,
                )
            }
            DisposableEffect(refresh) { onDispose { refresh.retire() } }
            val drawnUpdates = updatesState
            SideEffect { refresh.rendered(drawnUpdates) }
            SettingsDetail(
                SettingsHubSection.UPDATES, entry, navController, onRouteRendered,
                covered = refresh::covered, readButtons = refresh::buttons,
            ) { back ->
                SystemUpdatesScreen(
                    state = drawnUpdates,
                    onBack = back,
                    onRefresh = { viewModel.refreshSystemUpdates() },
                    refreshModifier = Modifier.onGloballyPositioned { coordinates ->
                        refresh.placed(coordinates::fullyVisibleInWindow)
                    },
                    onCheckForUpdates = viewModel::checkForSystemUpdates,
                    onInstallUpdate = viewModel::installAvailableUpdate,
                    onContinueUpdate = { id ->
                        if (navController.presents(entry)) viewModel.continueCoreUpdate(id) { activation ->
                            confirmation.launch(Intent().setClassName(AlphaIpcContract.CORE_PACKAGE,
                                AlphaIpcContract.CORE_UPDATE_CONFIRMATION_ACTIVITY)
                                .putExtra(AlphaIpcContract.EXTRA_UPDATE_ACTIVATION_ID, activation))
                        }
                    },
                    onOpenInstallPermission = viewModel::openUpdateInstallPermission,
                    onOpenAndroidSystemUpdate = {
                        val visit = foregroundVisit()
                        if (visit != null && navController.presents(entry)) {
                            viewModel.openAndroidSystemUpdate(drawnUpdates) {
                                foregroundVisit() === visit && navController.presents(entry)
                            }
                        }
                    },
                    onRequestReboot = viewModel::requestRebootConfirmation,
                    onDismissReboot = viewModel::dismissRebootConfirmation,
                    onConfirmReboot = viewModel::confirmReboot,
                )
            }
        }

        composable(AlphaSettingsRoute.PASSWORDS) { entry ->
            val session by viewModel.residentSession.collectAsStateWithLifecycle()
            val owner = session
            val signIn = accountState.signIn
            val current = remember(entry, owner, signIn.signedIn, signIn.credentialId) {
                {
                    val live = viewModel.accountState.value.signIn
                    navController.currentBackStackEntry === entry && owner === viewModel.residentSession.value &&
                        signIn.signedIn == live.signedIn && signIn.credentialId == live.credentialId
                }
            }
            SettingsDetail(SettingsHubSection.PASSWORDS, entry, navController, onRouteRendered) { back ->
                PasswordVaultScreen(
                    protection = vaultProtection,
                    state = if (vaultState.unlocked && !viewModel.vaultVisible(vaultState.unlockVisit)) {
                        PasswordVaultUiState()
                    } else vaultState,
                    current = current,
                    onBack = back,
                    onRefresh = viewModel::refreshPasswordVaultStatus,
                    onUnlockAuthenticated = viewModel::onVaultUnlockAuthenticated,
                    onAuthenticationFailed = viewModel::onVaultAuthFailed,
                    onLockVault = viewModel::lockPasswordVault,
                    onRevealAuthenticated = viewModel::onVaultRevealAuthenticated,
                    onHidePassword = viewModel::hideRevealedVaultPassword,
                    onCopyPassword = viewModel::copyVaultPassword,
                    onSearchQueryChange = viewModel::updateVaultSearchQuery,
                    onOpenNewEntry = viewModel::openNewVaultEntry,
                    onOpenEditEntry = viewModel::openEditVaultEntry,
                    onUpdateDraft = viewModel::updateVaultDraft,
                    onGeneratePassword = viewModel::generateVaultPassword,
                    onSaveDraft = viewModel::saveVaultDraft,
                    onDismissEditor = viewModel::dismissVaultEditor,
                    onDeleteEntry = viewModel::deleteVaultEntry,
                    onOpenAutofillSettings = viewModel::openAutofillSettings,
                    onOpenCredentialProviderSettings = viewModel::openCredentialProviderSettings,
                    onOpenSecurityLockSettings = viewModel::openSecurityLockSettings,
                    onOpenProtonPass = viewModel::openProtonPass,
                    onInstallProtonPass = viewModel::installProtonPass,
                )
            }
        }

        composable(AlphaSettingsRoute.PROVIDER_KEYS) { entry ->
            LifecycleResumeEffect(entry, viewModel) {
                onPauseOrDispose { viewModel.retireProviderInput() }
            }
            SettingsDetail(SettingsHubSection.PROVIDER_KEYS, entry, navController, onRouteRendered) { back ->
                ProviderKeysScreen(
                    state = providerKeysState,
                    accountState = accountState,
                    localAiState = state.localAi,
                    onBack = back,
                    onSelectEngine = viewModel::selectAiEngine,
                    onSelectLlmProvider = viewModel::selectByokLlmProvider,
                    onUpdateLlmBaseUrl = viewModel::updateByokLlmBaseUrl,
                    onUpdateLlmModel = viewModel::updateByokLlmModel,
                    onUpdateLlmApiKey = viewModel::updateByokLlmApiKey,
                    onTestLlmKey = viewModel::testByokLlmConnection,
                    onSaveLlmKey = viewModel::saveByokLlmKey,
                    onRemoveLlmKey = viewModel::removeByokLlmKey,
                    onSelectVoiceProvider = viewModel::selectByokVoiceProvider,
                    onUpdateVoiceModelId = viewModel::updateByokVoiceModelId,
                    onUpdateVoiceVoiceId = viewModel::updateByokVoiceVoiceId,
                    onUpdateVoiceApiKey = viewModel::updateByokVoiceApiKey,
                    onTestVoiceKey = viewModel::testByokVoiceConnection,
                    onSaveVoiceKey = viewModel::saveByokVoiceKey,
                    onRemoveVoiceKey = viewModel::removeByokVoiceKey,
                    onOpenLocalAi = {
                        navController.navigate(AlphaSettingsRoute.LOCAL_AI) { launchSingleTop = true }
                    },
                )
            }
        }

        composable(AlphaSettingsRoute.LOCAL_AI) { entry ->
            LaunchedEffect(state.localAi.brokerConnected) {
                if (state.localAi.brokerConnected && !state.localAi.loaded) {
                    viewModel.refreshLocalAiStatus()
                }
            }
            val refresh = remember(entry, navController) {
                LocalAiRefreshVisit({ navController.presents(entry) }, viewModel::refreshLocalAiStatus)
            }
            val confirmation = remember(entry, navController) {
                LocalAiMeteredConfirmationVisit(
                    { navController.presents(entry) },
                    { viewModel.uiState.value.localAi },
                    viewModel::dismissMeteredDownloadPrompt,
                )
            }
            DisposableEffect(refresh, confirmation) {
                onDispose {
                    refresh.retire()
                    confirmation.retire()
                }
            }
            SideEffect { refresh.rendered(state.localAi) }
            SettingsDetail(
                SettingsHubSection.LOCAL_AI, entry, navController, onRouteRendered,
                covered = confirmation::covers, readButtons = refresh::buttons, readCovered = confirmation::frame,
            ) { back ->
                LocalAiScreen(
                    state = state.localAi,
                    confirmation = confirmation,
                    onBack = back,
                    onRefresh = { viewModel.refreshLocalAiStatus() },
                    onSelectMode = { mode ->
                        if (mode == LocalAiMode.OWN_KEY) {
                            navController.navigate(AlphaSettingsRoute.PROVIDER_KEYS) { launchSingleTop = true }
                        } else {
                            viewModel.setLocalAiMode(mode)
                        }
                    },
                    onDownloadModel = viewModel::downloadLocalAiModel,
                    onCancelDownload = viewModel::cancelLocalAiDownload,
                    onActivateModel = viewModel::activateLocalAiModel,
                    onDeleteModel = viewModel::deleteLocalAiModel,
                    onUnload = viewModel::unloadLocalAiModels,
                    onAdoptPreStaged = viewModel::adoptPreStagedLocalAiModels,
                    refreshModifier = Modifier.onGloballyPositioned { coordinates ->
                        refresh.placed(coordinates::fullyVisibleInWindow)
                    },
                )
            }
        }

        composable(AlphaSettingsRoute.PHONE_USE) { entry ->
            val listState = rememberLazyListState()
            val choices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            val previewChoices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            val previewVisit = remember(entry) { SettingsProfilePreviewVisit() }
            val reset = remember(entry, accountState.signIn.credentialId, accountState.signIn.signedIn) {
                OverlayChatReset()
            }
            val current = remember(entry, navController) { { navController.presents(entry) } }
            val owner = viewModel.residentSession.collectAsStateWithLifecycle().value
            val visit = foregroundVisit()
            val account = accountState.signIn
            val controls = remember(entry, owner, visit, account, routeRequestNonce) { PhoneControlReview() }
            val activity = remember(entry, owner, visit, account, routeRequestNonce) { PhoneControlActivityState() }
            var controlRecheckNonce by remember(entry, owner, visit, account, routeRequestNonce) { mutableIntStateOf(0) }
            val phoneUseOwnerPresent = {
                owner != null && owner === viewModel.residentSession.value && visit != null && foregroundVisit() === visit &&
                    account.signedIn && !account.credentialId.isNullOrBlank() && account == viewModel.accountState.value.signIn &&
                    current() && !reset.active && viewModel.uiState.value.phoneUse.previewingProfile == null && previewVisit.heading == null
            }
            val ownerReviewActive = { controls.active || controls.busyNotice || activity.active || reset.active }
            if (ownerReviewActive()) WithholdScreen()
            PhoneControlDialog(
                review = controls,
                epoch = owner?.epoch ?: 0L,
                recheckNonce = controlRecheckNonce,
                onOpenActivity = { if (phoneUseOwnerPresent()) activity.open(phoneUseOwnerPresent) },
                onDismissBusyNotice = { controlRecheckNonce += 1 },
            ) {
                phoneUseOwnerPresent() && !activity.active
            }
            PhoneControlActivityDialog(
                activity = activity,
                epoch = owner?.epoch ?: 0L,
                current = { phoneUseOwnerPresent() && !controls.active && !controls.busyNotice },
                onSettledClosed = { controlRecheckNonce += 1 },
            )
            SettingsDetail(
                SettingsHubSection.PHONE_USE, entry, navController, onRouteRendered,
                covered = {
                    ownerReviewActive() || viewModel.uiState.value.phoneUse.previewingProfile != null || previewVisit.heading != null
                },
                readChoices = choices::read,
                readCovered = {
                    if (ownerReviewActive()) null else previewVisit.frame(
                        viewModel.uiState.value.phoneUse.previewingProfile, previewChoices.read().singleOrNull()?.button,
                    )
                },
            ) { back ->
                PhoneUseScreen(
                    state = state.phoneUse,
                    reset = reset,
                    controls = controls,
                    activity = activity,
                    seeScreenEnabled = seeScreenEnabled,
                    askBeforeActingEnabled = askBeforeActingEnabled,
                    onBack = back,
                    onOpenActivity = { if (phoneUseOwnerPresent()) activity.open(phoneUseOwnerPresent) },
                    onSeeScreenToggle = viewModel::setSeeScreenEnabled,
                    onAskBeforeActingToggle = viewModel::setAskBeforeActingEnabled,
                    onExecutionModeChange = viewModel::setExecutionMode,
                    onAccessibilityToggle = viewModel::setAccessibilityEnabled,
                    onPreviewProfile = viewModel::previewProfile,
                    onDismissPreview = viewModel::dismissProfilePreview,
                    onApplyProfile = viewModel::applyProfile,
                    onRestoreProfile = viewModel::restoreActiveProfile,
                    choices = choices,
                    previewChoices = previewChoices,
                    previewVisit = previewVisit,
                    current = current,
                )
            }
        }

        composable(AlphaSettingsRoute.NOTIFICATIONS) { entry ->
            val listState = rememberLazyListState()
            val choices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            val notifications = viewModel.crossAppNotificationsController
            val policy by notifications.state.collectAsStateWithLifecycle()
            LifecycleResumeEffect(entry, accountState.signIn.credentialId, accountState.signIn.signedIn) {
                notifications.refresh()
                val apps = viewModel.refreshNotificationApps()
                onPauseOrDispose {
                    apps.cancel()
                    notifications.retire()
                }
            }
            SettingsDetail(SettingsHubSection.NOTIFICATIONS, entry, navController, onRouteRendered, readChoices = choices::read) { back ->
                NotificationsScreen(
                    state = state.notifications,
                    onBack = back,
                    onShadeSummariesToggle = viewModel::setShadeSummariesEnabled,
                    onSmartBundlesToggle = viewModel::setSmartBundlesEnabled,
                    onAppToggle = viewModel::setAppNotificationSummarize,
                    choices = choices,
                    crossAppState = policy,
                    notifications = notifications,
                )
            }
        }

        composable(DevicePrivacyRoute.ROUTE) { entry ->
            val scope = rememberCoroutineScope()
            val owner by viewModel.residentSession.collectAsStateWithLifecycle()
            val visit = foregroundVisit()
            val account = accountState.signIn
            val pii = remember(entry, owner, visit, account) {
                viewModel.localPiiVisit(scope, owner) {
                    visit != null && foregroundVisit() === visit && navController.presents(entry) &&
                        account == viewModel.accountState.value.signIn
                }
            }
            LifecycleResumeEffect(pii) {
                pii.resume()
                onPauseOrDispose { pii.pause() }
            }
            SettingsDetail(SettingsHubSection.DEVICE_PRIVACY, entry, navController, onRouteRendered) { back ->
                DevicePrivacyScreen(
                    state = devicePrivacyState,
                    pii = pii,
                    onBack = back,
                    onSmoothDisplayToggle = { scope.launch { devicePrivacyController.setSmoothDisplay(it) } },
                    onAdaptiveBrightnessToggle = { scope.launch { devicePrivacyController.setAdaptiveBrightness(it) } },
                    onLockedUsbToggle = { scope.launch { devicePrivacyController.setLockedUsbProtection(it) } },
                    onBatteryLimitToggle = { scope.launch { devicePrivacyController.setBatteryLimit80(it) } },
                    onDisable2gToggle = { scope.launch { devicePrivacyController.setDisable2g(it) } },
                    onSelectAutoReboot = { scope.launch { devicePrivacyController.selectAutoRebootInterval(it) } },
                    onOpenWriteSettingsPermission = devicePrivacyController::openWriteSettingsPermission,
                    onOpenDisplaySettings = devicePrivacyController::openDisplaySettings,
                    onOpenUsbSettings = devicePrivacyController::openUsbSettings,
                    onOpenBatterySettings = devicePrivacyController::openBatterySettings,
                    onOpenMobileNetworkSettings = devicePrivacyController::openMobileNetworkSettings,
                    onOpenCellularSecuritySettings = devicePrivacyController::openCellularNetworkSecuritySettings,
                    onOpenSimLockSettings = devicePrivacyController::openSimLockSettings,
                    onOpenSecurityLockSettings = devicePrivacyController::openSecurityLockSettings,
                )
            }
        }

        composable(AlphaSettingsRoute.SANDBOXED_PLAY) { entry ->
            val context = LocalContext.current
            LifecycleResumeEffect(entry, context) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        if (intent.data?.schemeSpecificPart in SandboxedPlayStateMachine.REQUIRED_INSTALL_ORDER) {
                            viewModel.refreshSandboxedPlay()
                        }
                    }
                }
                val filter = IntentFilter(Intent.ACTION_PACKAGE_REMOVED).apply { addDataScheme("package") }
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                viewModel.refreshSandboxedPlay()
                onPauseOrDispose { context.unregisterReceiver(receiver) }
            }
            val listState = rememberLazyListState()
            val choices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            SettingsDetail(SettingsHubSection.SANDBOXED_PLAY, entry, navController, onRouteRendered, readChoices = choices::read) { back ->
                SandboxedPlayScreen(
                    state = state.sandboxedPlay,
                    onBack = back,
                    onInstall = viewModel::startSandboxedPlayInstall,
                    onUninstall = viewModel::uninstallSandboxedPlay,
                    choices = choices,
                )
            }
        }

        composable(AlphaSettingsRoute.THEMES) { entry ->
            val listState = rememberLazyListState()
            val choices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            SettingsDetail(SettingsHubSection.THEMES, entry, navController, onRouteRendered, readChoices = choices::read) { back ->
                ThemesScreen(
                    state = state.themes,
                    onBack = back,
                    onSelectTheme = viewModel::selectThemeMode,
                    onSelectNavMode = viewModel::selectNavPolicyMode,
                    choices = choices,
                )
            }
        }

        composable(AlphaSettingsRoute.LINUX_TERMINAL) { entry ->
            val visit = foregroundVisit()
            val owner = viewModel.residentSession.collectAsStateWithLifecycle().value
            val account = accountState.signIn
            val bridge = state.linuxBridge
            LifecycleResumeEffect(entry, visit, Triple(owner, account, bridge)) {
                onPauseOrDispose { viewModel.retireLinuxSetupCopy() }
            }
            LaunchedEffect(Unit) {
                if (state.linuxBridge.brokerConnected) {
                    viewModel.refreshLinuxBridgeStatus()
                }
            }
            val refresh = remember(entry, navController) {
                LinuxTerminalRefreshVisit({ navController.presents(entry) }) {
                    LinuxTerminalStatusRead(viewModel.refreshAvfTerminal(), viewModel.refreshLinuxBridgeStatus())
                }
            }
            DisposableEffect(refresh) { onDispose { refresh.retire() } }
            SideEffect { refresh.rendered(state.avfTerminal, state.linuxBridge) }
            SettingsDetail(SettingsHubSection.LINUX_TERMINAL, entry, navController, onRouteRendered, readButtons = refresh::buttons) { back ->
                LinuxTerminalScreen(
                    avfState = state.avfTerminal,
                    bridgeState = state.linuxBridge,
                    clipboardFeedback = linuxClipboardFeedback,
                    onBack = back,
                    onRefresh = { refresh.refreshStatus() },
                    onLaunchLinuxTerminal = viewModel::launchLinuxTerminal,
                    onToggleLinuxBridge = viewModel::setLinuxBridgeEnabled,
                    onRotateToken = viewModel::rotateLinuxBridgeToken,
                    onCopySetupCommand = {
                        viewModel.copyLinuxBridgeSetupCommand {
                            visit != null && foregroundVisit() === visit && navController.presents(entry) &&
                                owner === viewModel.residentSession.value && account == viewModel.accountState.value.signIn &&
                                bridge === viewModel.uiState.value.linuxBridge
                        }
                    },
                    refreshModifier = Modifier.onGloballyPositioned { coordinates ->
                        refresh.placed(coordinates::fullyVisibleInWindow)
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsDetail(
    section: SettingsHubSection,
    entry: NavBackStackEntry,
    navController: NavController,
    onRouteRendered: (NavBackStackEntry, () -> SettingsScreenFrame?) -> Unit,
    covered: () -> Boolean = { false },
    readChoices: () -> List<DrawnSettingChoice> = { emptyList() },
    readButtons: () -> List<ScreenControl.Button> = { emptyList() },
    readCovered: () -> SettingsScreenFrame? = { null },
    content: @Composable (onBack: () -> Unit) -> Unit,
) {
    val isCovered by rememberUpdatedState(covered)
    val cover by rememberUpdatedState(readCovered)
    val back = remember(navController) { { navController.popBackStack() } }
    var layout by remember(entry) { mutableStateOf<LayoutCoordinates?>(null) }
    fun laidOut(): Boolean = layout?.let { it.isAttached && it.size.width > 0 && it.size.height > 0 } == true
    val frame = remember(entry, navController) {
        val resumed = { navController.presents(entry) && laidOut() }
        val visit = SettingsDetailVisit(
            section,
            current = { resumed() && !isCovered() },
            readChoices = readChoices,
            readButtons = readButtons,
            resumed = resumed,
            back = back,
        )
        val read: () -> SettingsScreenFrame? = {
            val detail = visit.frame()
            if (isCovered() && resumed()) cover() else detail
        }
        read
    }
    fun reportDetail() {
        if (navController.currentBackStackEntry === entry && laidOut()) onRouteRendered(entry, frame)
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
        layout = coordinates
        reportDetail()
    }) { content { back() } }
    SideEffect { reportDetail() }
}

private fun NavController.presents(entry: NavBackStackEntry): Boolean =
    currentBackStackEntry === entry && entry.lifecycle.currentState == Lifecycle.State.RESUMED

private fun LayoutCoordinates.fullyVisibleInWindow(): Boolean =
    isAttached && boundsInWindow().let { bounds ->
        !bounds.isEmpty && bounds.width + 1 >= size.width && bounds.height + 1 >= size.height
    }
