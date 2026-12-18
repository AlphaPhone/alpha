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
import ai.alphacompute.os.settings.R
import androidx.compose.ui.res.stringResource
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

@Composable
private fun avfStatusBadgeLabel(avfState: AvfTerminalState): String = when (avfState.availability) {
    "ready" -> stringResource(R.string.linux_terminal_status_ready)
    "needs_enable" -> stringResource(R.string.linux_terminal_status_setup_needed)
    "not_installed" -> stringResource(R.string.linux_terminal_status_not_installed)
    "unsupported" -> stringResource(R.string.linux_terminal_status_unsupported)
    else -> avfState.statusLabel.trim().ifEmpty { stringResource(R.string.linux_terminal_status_unavailable) }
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
    modifier: Modifier = Modifier,
    refreshModifier: Modifier = Modifier,
) {
    val avfTone = when (avfState.availability) {
        "ready" -> StatusTone.Ok
        "needs_enable" -> StatusTone.Active
        else -> StatusTone.Neutral
    }
    val avfLaunchable = avfState.availability == "ready" || avfState.availability == "needs_enable"
    val avfActionLabel = stringResource(
        when (avfState.availability) {
            "ready" -> R.string.linux_terminal_action_launch
            "needs_enable" -> R.string.linux_terminal_action_dev_options
            else -> R.string.linux_terminal_action_unavailable
        },
    )

    val bridgeTone = when {
        !bridgeState.brokerConnected -> StatusTone.Warn
        bridgeState.running -> StatusTone.Ok
        else -> StatusTone.Neutral
    }
    val bridgePillLabel = stringResource(
        when {
            !bridgeState.brokerConnected -> R.string.linux_bridge_status_disconnected
            bridgeState.busy -> R.string.linux_bridge_status_updating
            bridgeState.running -> R.string.linux_bridge_status_running
            else -> R.string.linux_bridge_status_off
        },
    )

    AndroidSettingsScaffold(
        title = NativeSettingsScreen.LINUX_TERMINAL_TITLE,
        modifier = modifier,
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
                                    text = stringResource(R.string.linux_terminal_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                StatusPill(
                                    label = avfStatusBadgeLabel(avfState),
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
            }
        }

        item(key = "cli_bridge_header") {
            SettingsSectionHeader(title = stringResource(R.string.linux_bridge_section_header))
        }

        item(key = "cli_bridge_group") {
            SettingsCardGroup {
                item {
                    SettingsSwitchRow(
                        title = stringResource(R.string.linux_bridge_enable_title),
                        summary = stringResource(
                            if (bridgeState.brokerConnected) {
                                R.string.linux_bridge_enable_summary_connected
                            } else {
                                R.string.linux_bridge_enable_summary_disconnected
                            },
                        ),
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
                        stringResource(R.string.linux_bridge_endpoint_disconnected)
                    } else {
                        stringResource(R.string.linux_bridge_endpoint_stopped)
                    }
                    SettingsActionRow(
                        title = stringResource(R.string.linux_bridge_endpoint_title),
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
                                text = stringResource(R.string.linux_bridge_already_running_hint),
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
                                Text(stringResource(R.string.linux_bridge_action_rotate_token))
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
                                Text(stringResource(R.string.linux_bridge_action_copy_setup))
                            }
                        }
                    }
                }
            }
        }

        item(key = "cli_security_banner") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = stringResource(R.string.linux_bridge_security_banner),
            )
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
