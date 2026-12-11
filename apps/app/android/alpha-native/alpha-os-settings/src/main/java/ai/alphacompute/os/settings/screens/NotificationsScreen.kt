package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.NotificationSummaryMode
import ai.alphacompute.nativeipc.NotificationSummaryState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.notifications.CrossAppNotificationsUiState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val SHADE_CHOICES = "shade_group"

/**
 * Screen 3: Notification Summaries - native Notification Settings with cross-app collection,
 * shade summaries, smart bundles, fail-closed Privacy Shield, and per-app toggle list.
 */
@Composable
internal fun NotificationsScreen(
    state: NotificationSummaryState,
    onBack: () -> Unit,
    onShadeSummariesToggle: (Boolean) -> Unit,
    onSmartBundlesToggle: (Boolean) -> Boolean,
    @Suppress("UNUSED_PARAMETER") onModeChange: (NotificationSummaryMode) -> Unit,
    onAppToggle: (String, Boolean) -> Unit,
    choices: VisibleSettingsChoices,
    crossAppState: CrossAppNotificationsUiState? = null,
    onCrossAppCollectionToggle: (Boolean) -> Unit = {},
    onCrossAppHistoryToggle: (Boolean) -> Unit = {},
    onResumeCrossAppCollection: () -> Unit = {},
    onClearCrossAppHistory: () -> Unit = {},
    onOpenNotificationAccess: () -> Unit = {},
) {
    val bundles = VisibleSettingsChoices.Change.Select(!state.smartBundlesEnabled) { onSmartBundlesToggle(!state.smartBundlesEnabled) }
    AndroidSettingsScaffold(
        title = NativeSettingsScreen.Panel.NOTIFICATIONS.title,
        onNavigateBack = onBack,
        listState = choices.listState,
    ) {
        if (crossAppState != null) {
            item(key = "cross_app_header") {
                SettingsSectionHeader(title = "Cross-app collection")
            }

            item(key = "cross_app_group") {
                SettingsCardGroup {
                    item {
                        val accessLabel = when {
                            !crossAppState.available -> "Sign in"
                            crossAppState.accessGranted && crossAppState.connected -> "Connected"
                            crossAppState.accessGranted -> "Allowed"
                            else -> "Grant"
                        }
                        val accessTone = when {
                            crossAppState.available && crossAppState.accessGranted -> StatusTone.Ok
                            crossAppState.available -> StatusTone.Warn
                            else -> StatusTone.Neutral
                        }
                        val accessSummary = when {
                            !crossAppState.available -> "Sign in to Alpha to manage notification access"
                            crossAppState.accessGranted && crossAppState.connected -> "Android notification listener is active"
                            crossAppState.accessGranted -> "Granted in Android Settings"
                            else -> "Allow Alpha in Android Notification access"
                        }
                        SettingsActionRow(
                            title = "Notification access",
                            summary = accessSummary,
                            leadingIcon = Icons.Rounded.Security,
                            trailingContent = {
                                StatusPill(label = accessLabel, tone = accessTone)
                            },
                            onClick = onOpenNotificationAccess,
                        )
                    }
                    item {
                        val collectionSummary = when {
                            !crossAppState.available -> "Available once signed in to Alpha"
                            crossAppState.paused -> "Paused until resumed"
                            crossAppState.enabled && crossAppState.selectedAppsCount > 0 ->
                                "Collecting from ${crossAppState.selectedAppsCount} selected apps"
                            crossAppState.enabled -> "Collection enabled on this device"
                            else -> "Let Alpha read notifications from chosen apps"
                        }
                        SettingsSwitchRow(
                            title = "Cross-app notifications",
                            summary = collectionSummary,
                            leadingIcon = Icons.Rounded.NotificationsActive,
                            checked = crossAppState.enabled,
                            enabled = crossAppState.available && !crossAppState.loading,
                            onCheckedChange = onCrossAppCollectionToggle,
                        )
                    }
                    if (crossAppState.available && crossAppState.paused && crossAppState.enabled) {
                        item {
                            SettingsActionRow(
                                title = "Resume collection",
                                summary = "Resume listening for notifications from chosen apps",
                                leadingIcon = Icons.Rounded.PlayArrow,
                                onClick = onResumeCrossAppCollection,
                            )
                        }
                    }
                    item {
                        val historySummary = when {
                            !crossAppState.available -> "Requires active collection"
                            crossAppState.historyUnavailable -> "Encrypted history store unavailable"
                            !crossAppState.enabled -> "Turn on cross-app notifications first"
                            crossAppState.historyEnabled -> "Keeping a short encrypted local history"
                            else -> "Off by default; cleared whenever collection stops"
                        }
                        SettingsSwitchRow(
                            title = "Keep short history",
                            summary = historySummary,
                            leadingIcon = Icons.Rounded.History,
                            checked = crossAppState.historyEnabled,
                            enabled = crossAppState.available
                                && crossAppState.enabled
                                && !crossAppState.historyUnavailable
                                && !crossAppState.loading,
                            onCheckedChange = onCrossAppHistoryToggle,
                        )
                    }
                    if (crossAppState.available && crossAppState.historyEnabled) {
                        item {
                            SettingsActionRow(
                                title = "Clear notification history",
                                summary = "Forget all locally stored cross-app notifications now",
                                leadingIcon = Icons.Rounded.DeleteOutline,
                                onClick = onClearCrossAppHistory,
                            )
                        }
                    }
                }
            }

            crossAppState.statusMessage?.let { message ->
                item(key = "cross_app_status") {
                    SettingsInfoBanner(
                        icon = Icons.Rounded.Info,
                        text = message,
                    )
                }
            }
        }

        item(key = "shade_header") {
            SettingsSectionHeader(title = "Notification summaries")
        }

        item(key = SHADE_CHOICES) {
            SettingsCardGroup {
                item {
                    SettingsSwitchRow(
                        title = NativeSettingsScreen.NOTIFICATION_SUMMARIES,
                        summary = "Summarize active conversation threads in the shade",
                        leadingIcon = Icons.AutoMirrored.Rounded.ShortText,
                        checked = state.shadeSummariesEnabled,
                        onCheckedChange = onShadeSummariesToggle,
                        titleModifier = choices.track(SHADE_CHOICES, NativeSettingsScreen.NOTIFICATION_SUMMARIES, state.shadeSummariesEnabled),
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = NativeSettingsScreen.SMART_BUNDLES,
                        summary = "Group promotions, news, social, and priority alerts locally",
                        leadingIcon = Icons.Rounded.Layers,
                        checked = state.smartBundlesEnabled,
                        onCheckedChange = { onSmartBundlesToggle(it) },
                        titleModifier = choices.track(SHADE_CHOICES, NativeSettingsScreen.SMART_BUNDLES, state.smartBundlesEnabled, bundles),
                    )
                }
            }
        }

        item(key = "privacy_header") {
            SettingsSectionHeader(title = "Privacy")
        }

        item(key = "privacy_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Sensitive alerts excluded automatically",
                        summary = state.privacyShieldBlockedCategories.joinToString(" · "),
                        leadingIcon = Icons.Rounded.Shield,
                        trailingContent = {
                            StatusPill(label = "Enforced", tone = StatusTone.Ok)
                        },
                    )
                }
            }
        }

        item(key = "apps_header") {
            val appsTitle = if (state.livePackagesDiscovered && state.installedUserAppsCount > 0) {
                "Installed apps (${state.installedUserAppsCount})"
            } else {
                "App summarization"
            }
            SettingsSectionHeader(title = appsTitle)
        }

        item(key = "apps_group") {
            SettingsCardGroup {
                state.appPolicies.forEach { app ->
                    item {
                        val appSummary = app.privacyReason
                            ?: if (app.categoryLabel.equals("System app", ignoreCase = true)) "System" else null
                        SettingsSwitchRow(
                            title = app.appName,
                            summary = appSummary,
                            checked = app.summarizeEnabled,
                            enabled = !app.lockedByPrivacyShield && state.shadeSummariesEnabled,
                            onCheckedChange = { checked -> onAppToggle(app.packageName, checked) },
                        )
                    }
                }
            }
        }

        item(key = "notif_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Info,
                text = "OTP codes, 2FA prompts, banking alerts, and password managers are filtered on-device before summarization.",
            )
        }

        item(key = "notif_bottom") {
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
