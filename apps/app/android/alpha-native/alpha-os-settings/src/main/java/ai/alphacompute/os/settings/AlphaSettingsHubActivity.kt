package ai.alphacompute.os.settings

import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeui.theme.AlphaNativeTheme
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.resolveIsDarkTheme
import ai.alphacompute.os.settings.screens.HubScreen
import ai.alphacompute.os.settings.screens.NotificationsScreen
import ai.alphacompute.os.settings.screens.PhoneUseScreen
import ai.alphacompute.os.settings.screens.SandboxedPlayScreen
import ai.alphacompute.os.settings.screens.ThemesScreen
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
class AlphaSettingsHubActivity : ScreenActionActivity<SettingsHubFrame>() {
    companion object {
        const val EXTRA_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val EXTRA_THEME = "ai.alphacompute.os.settings.EXTRA_THEME"
    }

    private val viewModel: AlphaOsSettingsViewModel by viewModels()
    private var requestedRoute by mutableStateOf<String?>(null)
    private var routeRequestNonce by mutableStateOf(0)
    private var hubVisit: SettingsHubVisit? = null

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
                    onHubRendered = ::hubRendered,
                    onRouteChanged = { screenRendered(null) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchIntent(intent)
    }

    override fun currentScreen() = hubVisit?.frame().also(::screenRendered)

    override fun describeScreen(state: SettingsHubFrame) = state.describe()

    private fun hubRendered(visit: SettingsHubVisit) {
        hubVisit = visit
        screenRendered(visit.frame())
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
    onHubRendered: (SettingsHubVisit) -> Unit,
    onRouteChanged: () -> Unit,
) {
    val navController = rememberNavController()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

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
                onNavigate = { navigate(it) },
                onSectionPlaced = { section, coordinates ->
                    visit.placed(section) { coordinates.isAttached && !coordinates.boundsInRoot().isEmpty }
                    if (navController.currentBackStackEntry === entry) onHubRendered(visit)
                },
            )
            SideEffect {
                if (navController.currentBackStackEntry === entry) onHubRendered(visit)
            }
        }

        composable(AlphaSettingsRoute.PHONE_USE) {
            PhoneUseScreen(
                state = state.phoneUse,
                onBack = { navController.popBackStack() },
                onExecutionModeChange = viewModel::setExecutionMode,
                onAccessibilityToggle = viewModel::setAccessibilityEnabled,
                onPreviewProfile = viewModel::previewProfile,
                onDismissPreview = viewModel::dismissProfilePreview,
                onApplyProfile = viewModel::applyProfile,
                onSimulateManualEdit = viewModel::simulateManualProfileEdit,
                onRestoreProfile = viewModel::restoreActiveProfile,
            )
        }

        composable(AlphaSettingsRoute.NOTIFICATIONS) {
            NotificationsScreen(
                state = state.notifications,
                onBack = { navController.popBackStack() },
                onShadeSummariesToggle = viewModel::setShadeSummariesEnabled,
                onSmartBundlesToggle = viewModel::setSmartBundlesEnabled,
                onModeChange = viewModel::setNotificationSummaryMode,
                onAppToggle = viewModel::setAppNotificationSummarize,
            )
        }

        composable(AlphaSettingsRoute.SANDBOXED_PLAY) {
            SandboxedPlayScreen(
                state = state.sandboxedPlay,
                onBack = { navController.popBackStack() },
                onInstall = viewModel::startSandboxedPlayInstall,
                onUninstall = viewModel::uninstallSandboxedPlay,
            )
        }

        composable(AlphaSettingsRoute.THEMES) {
            ThemesScreen(
                state = state.themes,
                onBack = { navController.popBackStack() },
                onSelectTheme = viewModel::selectThemeMode,
                onSelectNavMode = viewModel::selectNavPolicyMode,
            )
        }
    }
}
