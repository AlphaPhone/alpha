package ai.alphacompute.os.settings

import ai.alphacompute.nativeui.theme.AlphaNativeTheme
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.resolveIsDarkTheme
import ai.alphacompute.os.settings.screens.HubScreen
import ai.alphacompute.os.settings.screens.LinuxTerminalScreen
import ai.alphacompute.os.settings.screens.NotificationsScreen
import ai.alphacompute.os.settings.screens.PhoneUseScreen
import ai.alphacompute.os.settings.screens.SandboxedPlayScreen
import ai.alphacompute.os.settings.screens.ThemesScreen
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

/**
 * Pure native Android 16 Material 3 Expressive entry activity for Alpha OS Settings.
 *
 * Registered for stock Android Settings homepage injection (`com.android.settings.action.IA_SETTINGS`,
 * category `com.android.settings.category.ia.homepage`) and direct launcher access (`Alpha Settings`).
 */
class AlphaSettingsHubActivity : ComponentActivity() {
    companion object {
        const val EXTRA_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE"
        const val EXTRA_THEME = "ai.alphacompute.os.settings.EXTRA_THEME"
    }

    private val viewModel: AlphaOsSettingsViewModel by viewModels()
    private var requestedRoute by mutableStateOf<String?>(null)
    private var routeRequestNonce by mutableStateOf(0)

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
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchIntent(intent)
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
) {
    val navController = rememberNavController()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val linuxClipboardFeedback by viewModel.linuxClipboardFeedback.collectAsStateWithLifecycle()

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
        composable(AlphaSettingsRoute.HUB) {
            HubScreen(
                state = state,
                onNavigate = { route ->
                    navController.navigate(route) {
                        launchSingleTop = true
                    }
                },
            )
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
