package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeui.theme.AlphaNativeTheme
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.resolveIsDarkTheme
import ai.alphacompute.os.settings.screens.AccountBillingScreen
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
import ai.alphacompute.os.settings.screens.VisibleSettingsChoices
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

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
    }

    private val viewModel: AlphaOsSettingsViewModel by viewModels()
    private var requestedRoute by mutableStateOf<String?>(null)
    private var routeRequestNonce by mutableStateOf(0)
    private var screenVisit: (() -> SettingsScreenFrame?)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyLaunchIntent(intent)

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

            AlphaNativeTheme(
                themeMode = state.themes.activeThemeMode,
                systemDarkTheme = systemDark,
            ) {
                AlphaSettingsNavApp(
                    viewModel = viewModel,
                    requestedRoute = requestedRoute,
                    routeRequestNonce = routeRequestNonce,
                    onRouteRendered = ::routeRendered,
                    onRouteChanged = {
                        screenVisit = null
                        screenRendered(null)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onSettingsResumed()
    }

    override fun currentScreen() = screenVisit?.invoke().also(::screenRendered)

    override fun screenDescription(state: SettingsScreenFrame) = state.settingsChoices?.let { choices ->
        Bundle().apply { putStringArray(NativeSettingsScreen.CHOICES, NativeSettingsScreen.encode(choices)) }
    }

    override fun describeScreen(state: SettingsScreenFrame) = state.describe()

    private fun routeRendered(visit: () -> SettingsScreenFrame?) {
        screenVisit = visit
        screenRendered(visit())
    }

    private fun applyLaunchIntent(launchIntent: Intent?) {
        val requestedTheme = AlphaThemeMode.fromId(launchIntent?.getStringExtra(EXTRA_THEME))
        if (requestedTheme != null) {
            viewModel.selectThemeMode(requestedTheme)
        }
        val rawRoute = launchIntent?.getStringExtra(EXTRA_ROUTE)
        if (!rawRoute.isNullOrBlank()) {
            requestedRoute = AlphaSettingsRoute.normalize(rawRoute)
            routeRequestNonce += 1
        }
    }
}

@Composable
private fun AlphaSettingsNavApp(
    viewModel: AlphaOsSettingsViewModel,
    requestedRoute: String?,
    routeRequestNonce: Int,
    onRouteRendered: (() -> SettingsScreenFrame?) -> Unit,
    onRouteChanged: () -> Unit,
) {
    val navController = rememberNavController()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val accountState by viewModel.accountState.collectAsStateWithLifecycle()
    val updatesState by viewModel.updatesState.collectAsStateWithLifecycle()
    val vaultState by viewModel.vaultState.collectAsStateWithLifecycle()
    val providerKeysState by viewModel.providerKeysState.collectAsStateWithLifecycle()
    val seeScreenEnabled by viewModel.seeScreenEnabled.collectAsStateWithLifecycle()
    val linuxClipboardFeedback by viewModel.linuxClipboardFeedback.collectAsStateWithLifecycle()

    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, _, _ -> onRouteChanged() }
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
                    navController.currentDestination?.route == section.route
                }
            }
            val visit = remember(entry, navigate) {
                SettingsHubVisit(
                    current = {
                        navController.currentBackStackEntry === entry &&
                            entry.lifecycle.currentState == Lifecycle.State.RESUMED
                    },
                    navigate = navigate,
                )
            }
            HubScreen(
                state = state,
                accountState = accountState,
                updatesState = updatesState,
                vaultState = vaultState,
                providerKeysState = providerKeysState,
                onNavigate = { navigate(it) },
                onSectionPlaced = { section, coordinates ->
                    visit.placed(section) { coordinates.isAttached && !coordinates.boundsInRoot().isEmpty }
                    if (navController.currentBackStackEntry === entry) onRouteRendered(visit::frame)
                },
                onOpenLinuxTerminal = {
                    navController.navigate(AlphaSettingsRoute.LINUX_TERMINAL) { launchSingleTop = true }
                },
                onOpenWelcomeSetup = viewModel::openWelcomeSetup,
            )
            SideEffect {
                if (navController.currentBackStackEntry === entry) onRouteRendered(visit::frame)
            }
        }

        composable(AlphaSettingsRoute.ACCOUNT) { entry ->
            LaunchedEffect(Unit) {
                viewModel.refreshAccountBilling()
            }
            SettingsDetail(SettingsHubSection.ACCOUNT, entry, navController, onRouteRendered) { back ->
                AccountBillingScreen(
                    state = accountState,
                    onBack = back,
                    onRefresh = viewModel::refreshAccountBilling,
                    onOpenSignIn = viewModel::openAccountSignIn,
                    onStartGoogleSignIn = viewModel::startGoogleSignIn,
                    onOpenEmailSignIn = viewModel::openEmailSignInForm,
                    onCloseEmailSignIn = viewModel::closeEmailSignInForm,
                    onSendEmailCode = viewModel::sendEmailSignInCode,
                    onVerifyEmailCode = viewModel::verifyEmailSignInCode,
                    onSignOut = viewModel::signOutAccount,
                    onChoosePlan = viewModel::chooseBillingPlan,
                    onOpenBillingPortal = viewModel::openBillingPortal,
                    onOpenInvoice = viewModel::openBillingInvoice,
                    onCancelSubscription = viewModel::cancelSubscription,
                    onKeepSubscription = viewModel::keepSubscription,
                    onRedeemCode = viewModel::redeemSubscriptionCode,
                    onCopyReferralCode = viewModel::copyReferralCode,
                    onShareReferralCode = viewModel::shareReferralCode,
                    onApplyReferralCode = viewModel::applyReferralCode,
                    onConnectGoogle = viewModel::connectGoogleAccount,
                    onDisconnectGoogle = viewModel::disconnectGoogleAccount,
                    onUpdateGoogleConsent = viewModel::updateAgentGoogleConsent,
                    onReconnectResidentAgent = viewModel::reconnectResidentAgent,
                    onUpgradeGoogleMailLease = viewModel::upgradeGoogleMailLease,
                )
            }
        }

        composable(AlphaSettingsRoute.UPDATES) { entry ->
            LaunchedEffect(Unit) {
                viewModel.refreshSystemUpdates()
            }
            SettingsDetail(SettingsHubSection.UPDATES, entry, navController, onRouteRendered) { back ->
                SystemUpdatesScreen(
                    state = updatesState,
                    onBack = back,
                    onRefresh = viewModel::refreshSystemUpdates,
                    onCheckForUpdates = viewModel::checkForSystemUpdates,
                    onInstallUpdate = viewModel::installAvailableUpdate,
                    onOpenInstallPermission = viewModel::openUpdateInstallPermission,
                    onOpenAndroidSystemUpdate = viewModel::openAndroidSystemUpdate,
                    onRequestReboot = viewModel::requestRebootConfirmation,
                    onDismissReboot = viewModel::dismissRebootConfirmation,
                    onConfirmReboot = viewModel::confirmReboot,
                )
            }
        }

        composable(AlphaSettingsRoute.PASSWORDS) { entry ->
            LaunchedEffect(Unit) {
                viewModel.refreshPasswordVaultStatus()
            }
            SettingsDetail(SettingsHubSection.PASSWORDS, entry, navController, onRouteRendered) { back ->
                PasswordVaultScreen(
                    state = vaultState,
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
            SettingsDetail(SettingsHubSection.LOCAL_AI, entry, navController, onRouteRendered) { back ->
                LocalAiScreen(
                    state = state.localAi,
                    onBack = back,
                    onRefresh = viewModel::refreshLocalAiStatus,
                    onSelectMode = { mode -> viewModel.setLocalAiMode(mode) },
                    onDownloadModel = viewModel::downloadLocalAiModel,
                    onDismissMeteredPrompt = viewModel::dismissMeteredDownloadPrompt,
                    onCancelDownload = viewModel::cancelLocalAiDownload,
                    onActivateModel = viewModel::activateLocalAiModel,
                    onDeleteModel = viewModel::deleteLocalAiModel,
                    onUnload = viewModel::unloadLocalAiModels,
                    onAdoptPreStaged = viewModel::adoptPreStagedLocalAiModels,
                )
            }
        }

        composable(AlphaSettingsRoute.PHONE_USE) { entry ->
            val listState = rememberLazyListState()
            val choices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            val previewChoices = remember(entry, listState) { VisibleSettingsChoices(listState) }
            val previewVisit = remember(entry) { SettingsProfilePreviewVisit() }
            val current = remember(entry, navController) { { navController.presents(entry) } }
            SettingsDetail(
                SettingsHubSection.PHONE_USE, entry, navController, onRouteRendered,
                covered = { viewModel.uiState.value.phoneUse.previewingProfile != null || previewVisit.heading != null },
                readChoices = choices::read,
                readCovered = {
                    previewVisit.frame(viewModel.uiState.value.phoneUse.previewingProfile, previewChoices.read().singleOrNull()?.button)
                },
            ) { back ->
                PhoneUseScreen(
                    state = state.phoneUse,
                    seeScreenEnabled = seeScreenEnabled,
                    onBack = back,
                    onSeeScreenToggle = viewModel::setSeeScreenEnabled,
                    onExecutionModeChange = viewModel::setExecutionMode,
                    onAccessibilityToggle = viewModel::setAccessibilityEnabled,
                    onPreviewProfile = viewModel::previewProfile,
                    onDismissPreview = viewModel::dismissProfilePreview,
                    onApplyProfile = viewModel::applyProfile,
                    onSimulateManualEdit = viewModel::simulateManualProfileEdit,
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
            SettingsDetail(SettingsHubSection.NOTIFICATIONS, entry, navController, onRouteRendered, readChoices = choices::read) { back ->
                NotificationsScreen(
                    state = state.notifications,
                    onBack = back,
                    onShadeSummariesToggle = viewModel::setShadeSummariesEnabled,
                    onSmartBundlesToggle = viewModel::setSmartBundlesEnabled,
                    onModeChange = viewModel::setNotificationSummaryMode,
                    onAppToggle = viewModel::setAppNotificationSummarize,
                    choices = choices,
                )
            }
        }

        composable(AlphaSettingsRoute.SANDBOXED_PLAY) { entry ->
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

        composable(AlphaSettingsRoute.LINUX_TERMINAL) {
            LaunchedEffect(Unit) {
                if (state.linuxBridge.brokerConnected) {
                    viewModel.refreshLinuxBridgeStatus()
                }
            }
            LinuxTerminalScreen(
                avfState = state.avfTerminal,
                bridgeState = state.linuxBridge,
                clipboardFeedback = linuxClipboardFeedback,
                onBack = { navController.popBackStack() },
                onRefresh = {
                    viewModel.refreshAvfTerminal()
                    viewModel.refreshLinuxBridgeStatus()
                },
                onLaunchLinuxTerminal = viewModel::launchLinuxTerminal,
                onToggleLinuxBridge = viewModel::setLinuxBridgeEnabled,
                onRotateToken = viewModel::rotateLinuxBridgeToken,
                onCopySetupCommand = viewModel::copyLinuxBridgeSetupCommand,
            )
        }
    }
}

@Composable
private fun SettingsDetail(
    section: SettingsHubSection,
    entry: NavBackStackEntry,
    navController: NavController,
    onRouteRendered: (() -> SettingsScreenFrame?) -> Unit,
    covered: () -> Boolean = { false },
    readChoices: () -> List<DrawnSettingChoice> = { emptyList() },
    readCovered: () -> SettingsScreenFrame? = { null },
    content: @Composable (onBack: () -> Unit) -> Unit,
) {
    val isCovered by rememberUpdatedState(covered)
    val cover by rememberUpdatedState(readCovered)
    val back = remember(navController) { { navController.popBackStack() } }
    val frame = remember(entry, navController) {
        val resumed = { navController.presents(entry) }
        val visit = SettingsDetailVisit(
            section,
            current = { resumed() && !isCovered() },
            readChoices = readChoices,
            resumed = resumed,
            back = back,
        )
        val read: () -> SettingsScreenFrame? = {
            val detail = visit.frame()
            if (isCovered() && resumed()) cover() else detail
        }
        read
    }
    content { back() }
    SideEffect {
        if (navController.currentBackStackEntry === entry) onRouteRendered(frame)
    }
}

private fun NavController.presents(entry: NavBackStackEntry): Boolean =
    currentBackStackEntry === entry && entry.lifecycle.currentState == Lifecycle.State.RESUMED
