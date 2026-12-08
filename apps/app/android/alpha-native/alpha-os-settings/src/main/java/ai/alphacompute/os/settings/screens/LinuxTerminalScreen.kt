package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.AvfTerminalState
import ai.alphacompute.nativeipc.LinuxCliBridgeState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

internal fun resolveAvfStatusBadgeLabel(avfState: AvfTerminalState): String = when (avfState.availability) {
    "ready" -> "Ready"
    "needs_enable" -> "Setup needed"
    "not_installed" -> "Not installed"
    "unsupported" -> "Unsupported"
    else -> avfState.statusLabel.trim().ifEmpty { "Unavailable" }
}

/**
 * Screen 6: Linux Terminal (AVF) & Opt-In Linux CLI Bridge (`alpha` CLI).
 *
 * Preserves the AVF capability probe + 8 GB local-LLM eviction launch path and exposes opt-in
 * loopback bridge Start/Stop, live `http://127.0.0.1:<port>` URL, token rotation, and sensitive
 * clipboard copy for one-shot Debian setup.
 */
@Composable
fun LinuxTerminalScreen(
    avfState: AvfTerminalState,
    bridgeState: LinuxCliBridgeState,
    clipboardFeedback: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLaunchLinuxTerminal: () -> Unit,
    onToggleLinuxBridge: (Boolean) -> Unit,
    onRotateToken: () -> Unit,
    onCopySetupCommand: () -> Unit,
    refreshModifier: Modifier = Modifier,
) {
    val avfTone = when (avfState.availability) {
        "ready" -> StatusTone.Ok
        "needs_enable" -> StatusTone.Active
        else -> StatusTone.Neutral
    }
    val avfLaunchable = avfState.availability == "ready" || avfState.availability == "needs_enable"
    val avfActionLabel = when (avfState.availability) {
        "ready" -> "Launch Linux Terminal"
        "needs_enable" -> "Open Developer Options"
        else -> "Linux Terminal unavailable"
    }

    val bridgeTone = when {
        !bridgeState.brokerConnected -> StatusTone.Warn
        bridgeState.running -> StatusTone.Ok
        else -> StatusTone.Neutral
    }
    val bridgePillLabel = when {
        !bridgeState.brokerConnected -> "Disconnected"
        bridgeState.busy -> "Updating..."
        bridgeState.running -> "Running"
        else -> "Off"
    }

    AndroidSettingsScaffold(
        title = NativeSettingsScreen.LINUX_TERMINAL_TITLE,
        onNavigateBack = onBack,
        actions = {
            IconButton(onClick = onRefresh, modifier = refreshModifier) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = NativeSettingsScreen.REFRESH_LINUX_TERMINAL_STATUS,
                )
            }
        },
    ) {
        item(key = "avf_hero") {
            SettingsCardGroup {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Terminal,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Linux Terminal (AVF)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                StatusPill(
                                    label = resolveAvfStatusBadgeLabel(avfState),
                                    tone = avfTone,
                                )
                            }
                        }

                        Text(
                            text = avfState.summaryLine,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (!avfState.lastLaunchMessage.isNullOrBlank()) {
                            Text(
                                text = avfState.lastLaunchMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Button(
                            onClick = onLaunchLinuxTerminal,
                            enabled = avfLaunchable,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(avfActionLabel)
                        }
                    }
                }
                item {
                    SettingsActionRow(
                        title = "8 GB RAM local-model guard",
                        summary = if (avfState.requiresLocalLlmEviction) {
                            "Releases local Gemma weights before launching Debian VM."
                        } else {
                            "Sufficient free RAM detected; eviction not required."
                        },
                        leadingIcon = Icons.Rounded.Memory,
                        trailingContent = {
                            StatusPill(
                                label = if (avfState.requiresLocalLlmEviction) "Evict first" else "Ready",
                                tone = if (avfState.requiresLocalLlmEviction) StatusTone.Active else StatusTone.Ok,
                            )
                        },
                    )
                }
            }
        }

        item(key = "cli_bridge_header") {
            SettingsSectionHeader(title = "Linux CLI bridge (alpha CLI)")
        }

        item(key = "cli_bridge_group") {
            SettingsCardGroup {
                item {
                    SettingsSwitchRow(
                        title = "Enable loopback CLI bridge",
                        summary = if (bridgeState.brokerConnected) {
                            "Opt-in 127.0.0.1 bridge for Debian agents (Claude Code, Codex). Disabled by default."
                        } else {
                            "Connect to Alpha Core to control the Linux CLI bridge."
                        },
                        checked = bridgeState.running,
                        enabled = bridgeState.brokerConnected && !bridgeState.busy,
                        leadingIcon = Icons.Rounded.Lan,
                        onCheckedChange = onToggleLinuxBridge,
                    )
                }
                item {
                    val endpointSummary = if (bridgeState.running && !bridgeState.baseUrl.isNullOrBlank()) {
                        bridgeState.baseUrl.orEmpty()
                    } else if (!bridgeState.brokerConnected) {
                        "Resident agent broker disconnected"
                    } else {
                        "Stopped (off by default)"
                    }
                    SettingsActionRow(
                        title = "Loopback endpoint",
                        summary = endpointSummary,
                        leadingIcon = Icons.Rounded.Lock,
                        trailingContent = {
                            if (bridgeState.busy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                StatusPill(label = bridgePillLabel, tone = bridgeTone)
                            }
                        },
                    )
                }
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!bridgeState.errorMessage.isNullOrBlank()) {
                            Text(
                                text = bridgeState.errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (!clipboardFeedback.isNullOrBlank()) {
                            Text(
                                text = clipboardFeedback,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else if (!bridgeState.statusMessage.isNullOrBlank()) {
                            Text(
                                text = bridgeState.statusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (bridgeState.running && !bridgeState.hasSessionToken) {
                            Text(
                                text = "Bridge was already running before this screen opened. Tap Rotate token to issue a fresh bearer credential for Debian setup.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onRotateToken,
                                enabled = bridgeState.brokerConnected && bridgeState.running && !bridgeState.busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Rotate token")
                            }

                            Button(
                                onClick = onCopySetupCommand,
                                enabled = bridgeState.brokerConnected &&
                                    bridgeState.running &&
                                    bridgeState.hasSessionToken &&
                                    !bridgeState.busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy setup")
                            }
                        }
                    }
                }
            }
        }

        item(key = "cli_security_banner") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = "Loopback only (127.0.0.1). Requires per-session bearer token, strict Host validation, and 0600 bridge.env permissions. Copy setup marks clipboard data sensitive so tokens stay hidden from clipboard UI and are never written to Logcat.",
            )
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
