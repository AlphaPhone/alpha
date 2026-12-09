package ai.alphacompute.os.settings.screens

import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.updates.SystemUpdatesUiState
import ai.alphacompute.os.settings.updates.UpdateCheckStatus
import ai.alphacompute.os.settings.updates.formatCheckTime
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
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

@Composable
fun SystemUpdatesScreen(
    state: SystemUpdatesUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onInstallUpdate: () -> Unit,
    onContinueUpdate: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onOpenAndroidSystemUpdate: () -> Unit,
    onRequestReboot: () -> Unit,
    onDismissReboot: () -> Unit,
    onConfirmReboot: () -> Unit,
) {
    val isChecking = state.checkStatus == UpdateCheckStatus.CHECKING
    val anyBusy = state.loading || isChecking || state.installing

    if (state.rebootDialogVisible) {
        AlertDialog(
            onDismissRequest = onDismissReboot,
            title = { Text("Restart device now?") },
            text = {
                Text(
                    "Active background tasks and calls will close while Android restarts to finish applying system and Alpha Core updates.",
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmReboot) {
                    Text("Restart now")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissReboot) {
                    Text("Later")
                }
            },
        )
    }

    val heroTitle = when {
        state.coordinatorState.pending -> "Update in progress"
        state.checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE -> "Update available"
        state.rebootRecommended -> "Restart to finish update"
        state.checkStatus == UpdateCheckStatus.NO_OFFER_FOR_VARIANT -> "No update for this build"
        state.checkStatus == UpdateCheckStatus.UP_TO_DATE || state.checkStatus == UpdateCheckStatus.WITHDRAWN ->
            "Alpha Core is up to date"
        !state.brokerConnected -> "Alpha Core offline"
        else -> "System & app updates"
    }

    val heroPillLabel = when {
        state.coordinatorState.pending -> state.coordinatorState.phase.ifBlank { "Staging" }.replaceFirstChar { it.uppercase() }
        isChecking -> "Checking"
        state.checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE -> "Available"
        state.rebootRecommended -> "Restart ready"
        state.checkStatus == UpdateCheckStatus.NO_OFFER_FOR_VARIANT -> "No offer"
        state.checkStatus == UpdateCheckStatus.UP_TO_DATE || state.checkStatus == UpdateCheckStatus.WITHDRAWN -> "Up to date"
        !state.brokerConnected -> "Offline"
        else -> "Idle"
    }

    val heroPillTone = when {
        state.coordinatorState.pending || isChecking -> StatusTone.Active
        state.checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE -> StatusTone.Active
        state.rebootRecommended -> StatusTone.Warn
        state.checkStatus == UpdateCheckStatus.UP_TO_DATE || state.checkStatus == UpdateCheckStatus.WITHDRAWN -> StatusTone.Ok
        !state.brokerConnected -> StatusTone.Warn
        else -> StatusTone.Neutral
    }

    AndroidSettingsScaffold(
        title = "System & app updates",
        onNavigateBack = onBack,
        actions = {
            IconButton(onClick = onRefresh, enabled = !anyBusy) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh update status",
                )
            }
        },
    ) {
        item(key = "updates_hero") {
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
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = heroTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${state.coreDiagnostics.channelLabel} - v${state.effectiveVersionLabel}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            StatusPill(label = heroPillLabel, tone = heroPillTone)
                        }

                        if (isChecking || state.installing || state.coordinatorState.pending) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        Text(
                            text = "Last check: ${formatCheckTime(state.lastCheckedAtMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (!state.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (!state.statusMessage.isNullOrBlank()) {
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (state.coordinatorState.canContinue) {
                            Button(
                                onClick = onContinueUpdate,
                                enabled = !anyBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Continue update")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = onCheckForUpdates,
                                enabled = !anyBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (isChecking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Checking...")
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Check for updates")
                                }
                            }
                            if (state.rebootRecommended) {
                                OutlinedButton(
                                    onClick = onRequestReboot,
                                    enabled = !anyBusy,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Restart")
                                }
                            }
                        }
                    }
                }
            }
        }

        state.availableOffer?.let { offer ->
            item(key = "offer_header") {
                SettingsSectionHeader(title = "Available release")
            }
            item(key = "offer_card") {
                SettingsCardGroup {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (offer.versionName.isNotBlank()) {
                                            "Version ${offer.versionName} (${offer.versionCode})"
                                        } else {
                                            "Build ${offer.versionCode}"
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${offer.formattedSize} - SHA-256 ${offer.shortDigest}...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(label = "Signed", tone = StatusTone.Ok)
                            }
                            if (offer.notes.isNotBlank()) {
                                Text(
                                    text = offer.notes,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = onInstallUpdate,
                                enabled = !anyBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(if (state.installing) "Preparing install..." else "Download & install")
                            }
                        }
                    }
                }
            }
        }

        item(key = "software_header") {
            SettingsSectionHeader(title = "Installed software & channel")
        }

        item(key = "software_group") {
            SettingsCardGroup {
                item {
                    val coreSummary = if (state.coreDiagnostics.appVersion.isNotBlank()) {
                        "v${state.coreDiagnostics.appVersion} (code ${state.coreDiagnostics.versionCode}) - ${state.coreDiagnostics.channelLabel}"
                    } else {
                        "Connect to Alpha Core to read signed runtime build info"
                    }
                    SettingsActionRow(
                        title = "Alpha Core runtime",
                        summary = coreSummary,
                        leadingIcon = Icons.Rounded.Verified,
                        trailingContent = {
                            StatusPill(
                                label = if (state.brokerConnected) "Connected" else "Offline",
                                tone = if (state.brokerConnected) StatusTone.Ok else StatusTone.Warn,
                            )
                        },
                    )
                }
                item {
                    val coordSummary = when {
                        state.coordinatorState.pending ->
                            "Phase: ${state.coordinatorState.phase.ifBlank { "preparing" }} (${state.coordinatorState.activationId.take(12)})"
                        state.coordinatorState.outcome.isNotBlank() ->
                            "Last coordinator outcome: ${state.coordinatorState.outcome}"
                        else ->
                            "LauncherUpdateCoordinator idle - verified background OTA ready"
                    }
                    SettingsActionRow(
                        title = "App OTA coordinator",
                        summary = coordSummary,
                        leadingIcon = Icons.Rounded.InstallMobile,
                        trailingContent = {
                            StatusPill(
                                label = if (state.coordinatorState.pending) "Active" else "Idle",
                                tone = if (state.coordinatorState.pending) StatusTone.Active else StatusTone.Ok,
                            )
                        },
                    )
                }
                item {
                    val patch = state.coreDiagnostics.securityPatch.ifBlank { state.localBuild.securityPatch }
                    val androidRel = state.coreDiagnostics.androidRelease.ifBlank { state.localBuild.androidRelease }
                    val osSummary = buildList {
                        if (androidRel.isNotBlank()) add("Android $androidRel (API ${state.localBuild.sdkInt})")
                        if (patch.isNotBlank()) add("Security patch $patch")
                        if (state.localBuild.buildDisplay.isNotBlank()) add(state.localBuild.buildDisplay)
                    }.joinToString(" - ")
                    SettingsActionRow(
                        title = "Android OS & security patch",
                        summary = osSummary.ifBlank { "Build metadata unavailable" },
                        leadingIcon = Icons.Rounded.Android,
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Alpha OS Settings",
                        summary = "v${state.localBuild.settingsVersionName} (code ${state.localBuild.settingsVersionCode})",
                        leadingIcon = Icons.Rounded.Security,
                    )
                }
            }
        }

        item(key = "controls_header") {
            SettingsSectionHeader(title = "Update controls")
        }

        item(key = "controls_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Install-source permission",
                        summary = if (state.installPermissionRequired) {
                            "Required so Alpha Core can stage and commit verified APK updates"
                        } else {
                            "Manage automatic self-update install permission for Alpha Core"
                        },
                        leadingIcon = Icons.Rounded.Shield,
                        showChevron = true,
                        enabled = !anyBusy,
                        onClick = onOpenInstallPermission,
                        trailingContent = if (state.installPermissionRequired) {
                            { StatusPill(label = "Required", tone = StatusTone.Warn) }
                        } else {
                            null
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Android System Update",
                        summary = if (state.coreDiagnostics.systemUpdaterAvailable) {
                            "Check for AOSP OS image and security OTA packages"
                        } else {
                            "Open Android device update & build settings"
                        },
                        leadingIcon = Icons.Rounded.SystemUpdate,
                        showChevron = true,
                        enabled = !anyBusy,
                        onClick = onOpenAndroidSystemUpdate,
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Restart device",
                        summary = if (state.rebootRecommended) {
                            "A staged update is ready for restart confirmation"
                        } else {
                            "Confirm restart to apply pending system or runtime updates"
                        },
                        leadingIcon = Icons.Rounded.RestartAlt,
                        showChevron = true,
                        enabled = !anyBusy,
                        onClick = onRequestReboot,
                        trailingContent = if (state.rebootRecommended) {
                            { StatusPill(label = "Recommended", tone = StatusTone.Warn) }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        item(key = "updates_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = "Every OTA package is downloaded over HTTPS, checked against pinned SHA-256 digests and signing certificate roots by LauncherUpdateCoordinator, and committed via PackageInstaller with AlphaUpdateStatusReceiver.",
            )
        }

        item(key = "updates_bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
