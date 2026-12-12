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
import ai.alphacompute.os.settings.notifications.CrossAppNotificationsController
import ai.alphacompute.os.settings.notifications.CrossAppNotificationsUiState
import ai.alphacompute.os.settings.notifications.NotificationChange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import java.text.DateFormat
import java.util.Date
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.items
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
    crossAppState: CrossAppNotificationsUiState,
    notifications: CrossAppNotificationsController,
) {
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    crossAppState.review?.let { change ->
        val title = when (change) {
            is NotificationChange.Collection -> "Allow Alpha to read notifications from selected apps?"
            is NotificationChange.History -> "Keep app names and event times for 24 hours?"
            NotificationChange.Resume -> "Resume notification collection for selected apps?"
            NotificationChange.Clear -> "Clear saved notification history?"
            is NotificationChange.Preview -> "Show notification text from ${change.app.label}?"
            is NotificationChange.Add, is NotificationChange.Remove -> return@let
        }
        AlertDialog(
            onDismissRequest = { notifications.cancel(crossAppState) },
            title = { Text(title) },
            confirmButton = {
                TextButton(onClick = { notifications.confirm(crossAppState) }) {
                    Text(if (change == NotificationChange.Clear) "Clear" else "Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { notifications.cancel(crossAppState) }) { Text("Cancel") }
            },
        )
    }
    val bundles = VisibleSettingsChoices.Change.Select(!state.smartBundlesEnabled) { onSmartBundlesToggle(!state.smartBundlesEnabled) }
    AndroidSettingsScaffold(
        title = NativeSettingsScreen.Panel.NOTIFICATIONS.title,
        onNavigateBack = onBack,
        listState = choices.listState,
    ) {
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
                        onClick = { notifications.openNotificationAccessSettings() },
                    )
                }
                item {
                    val collectionSummary = when {
                        crossAppState.loading -> "Checking notification settings…"
                        !crossAppState.available -> "Notification settings unavailable"
                        crossAppState.enabled && !crossAppState.accessGranted -> "Allow notification access in Android Settings"
                        crossAppState.enabled && !crossAppState.connected -> "Waiting for Android to connect"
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
                        enabled = crossAppState.ready,
                        onCheckedChange = { notifications.choose(crossAppState, NotificationChange.Collection(it)) },
                    )
                }
                if (crossAppState.available && crossAppState.paused && crossAppState.enabled) {
                    item {
                        SettingsActionRow(
                            title = "Resume collection",
                            summary = "Resume listening for notifications from chosen apps",
                            leadingIcon = Icons.Rounded.PlayArrow,
                            enabled = crossAppState.ready,
                            onClick = { notifications.choose(crossAppState, NotificationChange.Resume) },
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
                        enabled = crossAppState.ready && (crossAppState.historyEnabled ||
                            crossAppState.enabled && !crossAppState.historyUnavailable),
                        onCheckedChange = { notifications.choose(crossAppState, NotificationChange.History(it)) },
                    )
                }
                if (crossAppState.available) {
                    item {
                        SettingsActionRow(
                            title = if (crossAppState.choices == null) "Choose apps" else "Close app list",
                            enabled = crossAppState.ready,
                            onClick = { notifications.toggleChoices(crossAppState) },
                        )
                    }
                    if (crossAppState.historyEnabled && !crossAppState.historyUnavailable) {
                        item {
                            SettingsActionRow(
                                title = if (crossAppState.history == null) "View history" else "Hide history",
                                enabled = crossAppState.ready,
                                onClick = { notifications.toggleHistory(crossAppState) },
                            )
                        }
                    }
                } else if (!crossAppState.loading) {
                    item { SettingsActionRow(title = "Refresh", onClick = notifications::refresh) }
                }
                if (crossAppState.available && (crossAppState.historyEnabled || crossAppState.historyUnavailable)) {
                    item {
                        SettingsActionRow(
                            title = "Clear notification history",
                            summary = "Forget all locally stored cross-app notifications now",
                            leadingIcon = Icons.Rounded.DeleteOutline,
                            enabled = crossAppState.ready,
                            onClick = { notifications.choose(crossAppState, NotificationChange.Clear) },
                        )
                    }
                }
            }
        }

        crossAppState.apps.forEach { app ->
            item(key = "selected_${app.packageName}") {
                SettingsCardGroup {
                    item {
                        SettingsSwitchRow(
                            title = "Show previews for ${app.label}",
                            summary = if (app.available) app.packageName else "Unavailable. Remove and choose the app again.",
                            checked = app.preview,
                            enabled = crossAppState.ready && (app.preview || app.available && crossAppState.enabled),
                            onCheckedChange = { notifications.choose(crossAppState, NotificationChange.Preview(app)) },
                        )
                    }
                    item {
                        SettingsActionRow(
                            title = "Remove ${app.label}",
                            enabled = crossAppState.ready,
                            onClick = { notifications.choose(crossAppState, NotificationChange.Remove(app)) },
                        )
                    }
                }
            }
        }
        crossAppState.choices?.let { apps ->
            item { SettingsSectionHeader(title = if (apps.isEmpty()) "No more apps available" else "Add an app") }
            apps.forEach { app ->
                item(key = "choice_${app.packageName}") {
                    SettingsActionRow(
                        title = app.label,
                        summary = app.packageName,
                        enabled = crossAppState.ready,
                        onClick = { notifications.choose(crossAppState, NotificationChange.Add(app)) },
                    )
                }
            }
        }
        crossAppState.history?.let { events ->
            item { SettingsSectionHeader(title = if (events.isEmpty()) "No saved events" else "Last 24 hours") }
            events.forEach { event ->
                item {
                    SettingsActionRow(title = event.appLabel, summary = "${event.event} · ${dateFormat.format(Date(event.at))}")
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

        if (state.appPolicies.isEmpty()) {
            item(key = "apps_unavailable") {
                SettingsInfoBanner(
                    icon = Icons.Rounded.Info,
                    text = "Installed apps are unavailable. Your saved choices still apply.",
                )
            }
        }
        items(state.appPolicies, key = { "summary_" + it.packageName }) { app ->
            SettingsCardGroup {
                item {
                    SettingsSwitchRow(
                        title = app.appName,
                        summary = listOfNotNull(app.privacyReason, app.packageName).joinToString(" · "),
                        checked = app.summarizeEnabled,
                        enabled = !app.lockedByPrivacyShield && state.shadeSummariesEnabled,
                        onCheckedChange = { checked -> onAppToggle(app.packageName, checked) },
                    )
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
