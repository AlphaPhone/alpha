package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.AlphaOsUiState
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.MountedSettingsHubLink
import ai.alphacompute.os.settings.SettingsHubLink
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SettingsSuggest
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

@Composable
private fun Modifier.trackLink(
    link: SettingsHubLink,
    placed: (MountedSettingsHubLink, LayoutCoordinates) -> Unit,
    removed: (MountedSettingsHubLink) -> Unit,
): Modifier {
    val mounted = remember(link) { MountedSettingsHubLink(link) }
    DisposableEffect(mounted) { onDispose { removed(mounted) } }
    return onGloballyPositioned { placed(mounted, it) }
}

/**
 * Screen 1: Alpha OS Hub - Seeker / GrapheneOS-grade native Android 16 Settings homepage showing
 * the Resident Agent status and the 4 core OS subsystem entries.
 */
@Composable
internal fun HubScreen(
    state: AlphaOsUiState,
    onNavigate: (SettingsHubLink) -> Unit,
    onLinkPlaced: (MountedSettingsHubLink, LayoutCoordinates) -> Unit,
    onLinkRemoved: (MountedSettingsHubLink) -> Unit,
) {
    val phoneUseSummary = buildString {
        val activeProfile = state.phoneUse.activeProfile
        if (activeProfile != null) {
            append("${activeProfile.displayName} active")
        } else if (state.phoneUse.executionMode == PhoneUseExecutionMode.VIRTUAL_DISPLAY) {
            append("VirtualDisplay sandbox")
        } else {
            append("Foreground display")
        }
        append(" · AppFunctions & profiles")
    }

    val notificationsSummary = if (state.notifications.shadeSummariesEnabled) {
        "Shade summaries on · Zero-GMS Privacy Shield"
    } else {
        "Shade summaries paused · Privacy Shield enforced"
    }

    val playSummary = when {
        state.sandboxedPlay.isFullyInstalled -> "Installed in /data/app · 0 privileged grants"
        state.sandboxedPlay.isBusy -> "Installing sandboxed Google Play packages…"
        else -> "GmsCompat ready · /data/app · 0 privileged grants"
    }

    val themesSummary = "${state.themes.activeThemeMode.displayName} · ${state.themes.activeNavMode.title}"

    val localAiTone = when {
        !state.localAi.brokerConnected -> StatusTone.Warn
        state.localAi.loaded && state.localAi.mode == LocalAiMode.LOCAL && state.localAi.activeStatus == "ready" -> StatusTone.Ok
        state.localAi.loaded -> StatusTone.Active
        else -> StatusTone.Neutral
    }
    val localAiPill = when {
        !state.localAi.brokerConnected -> "Offline"
        !state.localAi.loaded && state.localAi.busy -> "Loading"
        !state.localAi.loaded -> "Retry"
        state.localAi.mode == LocalAiMode.LOCAL -> "Local"
        state.localAi.mode == LocalAiMode.CLOUD -> "Cloud"
        state.localAi.mode == LocalAiMode.OWN_KEY -> "Your key"
        else -> "Standby"
    }

    AndroidSettingsScaffold(title = NativeSettingsScreen.HUB_TITLE) {
        item(key = "agent_card") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.RESIDENT_AGENT.label,
                        modifier = Modifier.trackLink(SettingsHubLink.RESIDENT_AGENT, onLinkPlaced, onLinkRemoved),
                        summary = state.agent.summaryLine,
                        leadingIcon = Icons.Rounded.Memory,
                        useTonalIconBadge = true,
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.RESIDENT_AGENT) },
                        trailingContent = {
                            StatusPill(
                                label = state.agent.runtimeStatusLabel,
                                tone = StatusTone.Ok,
                            )
                        },
                    )
                }
            }
        }

        item(key = "subsystems_header") {
            SettingsSectionHeader(title = "OS controls")
        }

        item(key = "subsystems_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.LOCAL_AI.label,
                        modifier = Modifier.trackLink(SettingsHubLink.LOCAL_AI, onLinkPlaced, onLinkRemoved),
                        summary = state.localAi.summaryLine,
                        leadingIcon = Icons.Rounded.Memory,
                        useTonalIconBadge = true,
                        iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.LOCAL_AI) },
                        trailingContent = {
                            StatusPill(
                                label = localAiPill,
                                tone = localAiTone,
                            )
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.PHONE_USE.label,
                        modifier = Modifier.trackLink(SettingsHubLink.PHONE_USE, onLinkPlaced, onLinkRemoved),
                        summary = phoneUseSummary,
                        leadingIcon = Icons.Rounded.TouchApp,
                        useTonalIconBadge = true,
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.PHONE_USE) },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.NOTIFICATIONS.label,
                        modifier = Modifier.trackLink(SettingsHubLink.NOTIFICATIONS, onLinkPlaced, onLinkRemoved),
                        summary = notificationsSummary,
                        leadingIcon = Icons.Rounded.NotificationsActive,
                        useTonalIconBadge = true,
                        iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.NOTIFICATIONS) },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.SANDBOXED_PLAY.label,
                        modifier = Modifier.trackLink(SettingsHubLink.SANDBOXED_PLAY, onLinkPlaced, onLinkRemoved),
                        summary = playSummary,
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        useTonalIconBadge = true,
                        iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.SANDBOXED_PLAY) },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.THEMES.label,
                        modifier = Modifier.trackLink(SettingsHubLink.THEMES, onLinkPlaced, onLinkRemoved),
                        summary = themesSummary,
                        leadingIcon = Icons.Rounded.Palette,
                        useTonalIconBadge = true,
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.THEMES) },
                    )
                }
            }
        }

        item(key = "system_header") {
            SettingsSectionHeader(title = "System integration")
        }

        item(key = "system_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Android Settings homepage",
                        summary = "Injected via IA_SETTINGS into com.android.settings",
                        leadingIcon = Icons.Rounded.SettingsSuggest,
                        trailingContent = {
                            StatusPill(label = "IA_SETTINGS", tone = StatusTone.Neutral)
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = "On-device memory",
                        summary = "${state.agent.deviceRamGb} GB detected · 8 GB local model guardrail",
                        leadingIcon = Icons.Rounded.Smartphone,
                        trailingContent = {
                            StatusPill(
                                label = if (state.agent.meetsLocalRamGuardrail) "Local ready" else "Hybrid",
                                tone = if (state.agent.meetsLocalRamGuardrail) StatusTone.Ok else StatusTone.Active,
                            )
                        },
                    )
                }
                item {
                    val bridgeRunning = state.linuxBridge.running && state.linuxBridge.port > 0
                    val avfTone = when {
                        bridgeRunning -> StatusTone.Ok
                        state.avfTerminal.availability == "ready" -> StatusTone.Ok
                        state.avfTerminal.availability == "needs_enable" -> StatusTone.Active
                        else -> StatusTone.Neutral
                    }
                    val avfPill = if (bridgeRunning) {
                        "CLI :${state.linuxBridge.port}"
                    } else {
                        resolveAvfStatusBadgeLabel(state.avfTerminal)
                    }
                    val avfSummary = if (bridgeRunning) {
                        "${state.avfTerminal.statusLabel} - alpha CLI bridge on 127.0.0.1:${state.linuxBridge.port}"
                    } else {
                        state.avfTerminal.lastLaunchMessage ?: state.avfTerminal.summaryLine
                    }
                    SettingsActionRow(
                        title = SettingsHubLink.LINUX_TERMINAL.label,
                        modifier = Modifier.trackLink(SettingsHubLink.LINUX_TERMINAL, onLinkPlaced, onLinkRemoved),
                        summary = avfSummary,
                        leadingIcon = Icons.Rounded.Terminal,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.LINUX_TERMINAL) },
                        trailingContent = {
                            StatusPill(
                                label = avfPill,
                                tone = avfTone,
                            )
                        },
                    )
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
