package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.NotificationSummaryMode
import ai.alphacompute.nativeipc.NotificationSummaryState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val SHADE_CHOICES = "shade_group"
private const val ROUTING_CHOICES = "routing_group"

/**
 * Screen 3: Notification Summaries - authentic Android 16/17 Notification Settings mirroring
 * `KEY_SUMMARIZATION` and `KEY_TYPE`, hybrid Local Gemma / Eliza Cloud mode, 8 GB RAM guardrail,
 * fail-closed Privacy Shield, and per-app toggle list.
 */
@Composable
internal fun NotificationsScreen(
    state: NotificationSummaryState,
    onBack: () -> Unit,
    onShadeSummariesToggle: (Boolean) -> Unit,
    onSmartBundlesToggle: (Boolean) -> Boolean,
    onModeChange: (NotificationSummaryMode) -> Unit,
    onAppToggle: (String, Boolean) -> Unit,
    choices: VisibleSettingsChoices,
) {
    val bundles = VisibleSettingsChoices.Change.Select(!state.smartBundlesEnabled) { onSmartBundlesToggle(!state.smartBundlesEnabled) }
    AndroidSettingsScaffold(
        title = NativeSettingsScreen.Panel.NOTIFICATIONS.title,
        onNavigateBack = onBack,
        listState = choices.listState,
    ) {
        item(key = "shade_header") {
            SettingsSectionHeader(title = "Shade intelligence (Zero GMS)")
        }

        item(key = SHADE_CHOICES) {
            SettingsCardGroup {
                item {
                    SettingsSwitchRow(
                        title = NativeSettingsScreen.NOTIFICATION_SUMMARIES,
                        summary = "Condense active conversation threads in the shade (KEY_SUMMARIZATION)",
                        leadingIcon = Icons.AutoMirrored.Rounded.ShortText,
                        checked = state.shadeSummariesEnabled,
                        onCheckedChange = onShadeSummariesToggle,
                        titleModifier = choices.track(SHADE_CHOICES, NativeSettingsScreen.NOTIFICATION_SUMMARIES, state.shadeSummariesEnabled),
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = NativeSettingsScreen.SMART_BUNDLES,
                        summary = "Classify promotions, news, social, and priority alerts locally (KEY_TYPE)",
                        leadingIcon = Icons.Rounded.AutoAwesomeMotion,
                        checked = state.smartBundlesEnabled,
                        onCheckedChange = { onSmartBundlesToggle(it) },
                        titleModifier = choices.track(SHADE_CHOICES, NativeSettingsScreen.SMART_BUNDLES, state.smartBundlesEnabled, bundles),
                    )
                }
            }
        }

        item(key = "routing_header") {
            SettingsSectionHeader(title = "Summarization model")
        }

        item(key = ROUTING_CHOICES) {
            SettingsCardGroup {
                NotificationSummaryMode.entries.forEach { mode ->
                    item {
                        SettingsRadioRow(
                            title = mode.title,
                            summary = mode.summary,
                            selected = state.mode == mode,
                            onClick = { onModeChange(mode) },
                            titleModifier = choices.track(ROUTING_CHOICES, mode.title, state.mode == mode),
                        )
                    }
                }
                item {
                    SettingsActionRow(
                        title = "8 GB RAM guardrail",
                        summary = if (state.meetsLocalModelRamGuardrail) {
                            "${state.deviceRamGb} GB RAM verified for on-device Gemma 4 E2B"
                        } else {
                            "${state.deviceRamGb} GB detected · Local Gemma activates on 8 GB+ devices; hybrid fallback ready"
                        },
                        leadingIcon = Icons.Rounded.Memory,
                        trailingContent = {
                            StatusPill(
                                label = if (state.meetsLocalModelRamGuardrail) "8 GB+ OK" else "8 GB rule",
                                tone = if (state.meetsLocalModelRamGuardrail) StatusTone.Ok else StatusTone.Warn,
                            )
                        },
                    )
                }
            }
        }

        item(key = "privacy_header") {
            SettingsSectionHeader(title = "Fail-closed Privacy Shield")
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
                        SettingsSwitchRow(
                            title = app.appName,
                            summary = app.privacyReason ?: "${app.categoryLabel} · ${app.packageName}",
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
                text = "OTP codes, 2FA prompts, banking alerts, and password managers are filtered locally before any inference or Eliza Cloud fallback.",
            )
        }

        item(key = "notif_bottom") {
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
