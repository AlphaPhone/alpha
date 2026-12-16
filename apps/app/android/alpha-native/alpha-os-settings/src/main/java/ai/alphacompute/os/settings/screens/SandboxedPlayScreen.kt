package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.PlayInstallPhase
import ai.alphacompute.nativeipc.PlayStepStatus
import ai.alphacompute.nativeipc.SandboxedPlayState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private const val PLAY_HERO = "play_hero"
private val PlayPrimaryBlue = Color(0xFF0000FF)

/**
 * Screen 4: Sandboxed Google Play - GrapheneOS / Seeker-grade native Material 3 screen with
 * 1-tap install, strict 2-step `GMS -> Play Store` sequence, and `/data/app` + `0 privileged grants`
 * verification card.
 */
@Composable
internal fun SandboxedPlayScreen(
    state: SandboxedPlayState,
    onBack: () -> Unit,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    choices: VisibleSettingsChoices,
) {
    val inspected = state.supportsChanges && state.hasInstalledComponents && !state.isBusy
    AndroidSettingsScaffold(
        title = NativeSettingsScreen.Panel.SANDBOXED_PLAY.title,
        onNavigateBack = onBack,
        listState = choices.listState,
    ) {
        item(key = PLAY_HERO) {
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
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Sandboxed Google Play",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Sandboxed compatibility layer",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Text(
                            text = if (state.supportsChanges) {
                                "Installs official Google apps in a user sandbox without privileged permissions."
                            } else {
                                "Installation requires a compatible OS and the Alpha Play installer."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        val progressDetail = state.progressDetail
                        if (state.isBusy && !progressDetail.isNullOrBlank()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = progressDetail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val fraction = state.downloadProgressFraction
                                if (fraction != null) {
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }

                        val failureMessage = state.failureMessage
                        if (!failureMessage.isNullOrBlank()) {
                            Text(
                                text = failureMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        val installLabel = when {
                            state.phase == PlayInstallPhase.UNINSTALLING -> NativeSettingsScreen.REMOVING_PLAY
                            state.isBusy -> NativeSettingsScreen.INSTALLING_PLAY
                            state.isFullyInstalled -> NativeSettingsScreen.INSTALLED_PLAY
                            else -> NativeSettingsScreen.INSTALL_PLAY
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = onInstall,
                                enabled = state.supportsChanges && !state.isBusy && !state.isFullyInstalled,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PlayPrimaryBlue,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (state.isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else if (state.isFullyInstalled) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(installLabel, modifier = with(choices) {
                                    Modifier.track(PLAY_HERO, installLabel, false)
                                })
                            }

                            if (inspected) {
                                OutlinedButton(onClick = onUninstall) {
                                    Text(NativeSettingsScreen.REMOVE_PLAY, modifier = with(choices) {
                                        Modifier.track(PLAY_HERO, NativeSettingsScreen.REMOVE_PLAY, false)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "steps_header") {
            SettingsSectionHeader(title = "Google Play components")
        }

        item(key = "steps_group") {
            SettingsCardGroup {
                state.steps.forEach { step ->
                    item {
                        val (pillLabel, pillTone) = when (step.status) {
                            PlayStepStatus.PENDING -> "Not installed" to StatusTone.Neutral
                            PlayStepStatus.IN_PROGRESS -> when (state.phase) {
                                PlayInstallPhase.DOWNLOADING -> "Downloading" to StatusTone.Active
                                PlayInstallPhase.VERIFYING -> "Verifying" to StatusTone.Active
                                else -> "Installing" to StatusTone.Active
                            }
                            PlayStepStatus.INSTALLED -> if (inspected && state.officialGoogleSignerVerified &&
                                state.privilegedGrantCount == 0 && state.installPartition == "/data/app"
                            ) "Verified" to StatusTone.Ok else "Installed" to StatusTone.Neutral
                            PlayStepStatus.FAILED -> "Failed" to StatusTone.Error
                        }
                        val leadingIcon = when (step.status) {
                            PlayStepStatus.INSTALLED -> Icons.Rounded.CheckCircle
                            else -> Icons.Rounded.RadioButtonUnchecked
                        }
                        val rawStatus = step.liveDeviceStatus.orEmpty()
                        val stepSummary = when {
                            rawStatus.contains("FLAG_SYSTEM=1", ignoreCase = true) ||
                                rawStatus.contains("Stock ROM", ignoreCase = true) ||
                                rawStatus.contains("/system", ignoreCase = true) ||
                                rawStatus.contains("/product", ignoreCase = true) ->
                                "Preinstalled by system"
                            rawStatus.contains("/data/app", ignoreCase = true) ->
                                "Installed in user sandbox"
                            rawStatus.isNotBlank() -> rawStatus
                            else -> step.roleSummary.ifBlank { "Sandboxed user component" }
                        }
                        SettingsActionRow(
                            title = "${step.stepIndex}. ${step.displayName}",
                            summary = stepSummary,
                            leadingIcon = leadingIcon,
                            trailingContent = {
                                if (step.status == PlayStepStatus.IN_PROGRESS) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    StatusPill(label = pillLabel, tone = pillTone)
                                }
                            },
                        )
                    }
                }
            }
        }

        item(key = "verify_header") {
            SettingsSectionHeader(title = "Sandbox verification")
        }

        item(key = "verify_group") {
            SettingsCardGroup {
                item {
                    val auditSummary = if (state.supportsChanges) state.liveDeviceAuditSummary
                        else "Sandboxed installation unavailable"
                    SettingsActionRow(
                        title = "Sandbox status",
                        summary = auditSummary,
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        trailingContent = {
                            StatusPill(
                                label = if (state.supportsChanges) "Supported" else "Unavailable",
                                tone = if (state.supportsChanges) StatusTone.Ok else StatusTone.Neutral,
                            )
                        },
                    )
                }
                if (inspected) {
                    item {
                        SettingsActionRow(
                            title = "App storage",
                            summary = if (state.installPartition == "/data/app") "Standard user app storage only"
                                else "Unexpected install location",
                            leadingIcon = Icons.Rounded.Folder,
                            trailingContent = {
                                StatusPill(
                                    label = if (state.installPartition == "/data/app") "User sandbox" else "Custom",
                                    tone = if (state.installPartition == "/data/app") StatusTone.Ok else StatusTone.Error,
                                )
                            },
                        )
                    }
                    item {
                        SettingsActionRow(
                            title = "Permissions",
                            summary = if (state.privilegedGrantCount == 0) "Standard app permissions only"
                                else "Privileged permissions detected",
                            leadingIcon = Icons.Rounded.Lock,
                            trailingContent = {
                                StatusPill(
                                    label = if (state.privilegedGrantCount == 0) "Standard only" else "${state.privilegedGrantCount} elevated",
                                    tone = if (state.privilegedGrantCount == 0) StatusTone.Ok else StatusTone.Error,
                                )
                            },
                        )
                    }
                    item {
                        SettingsActionRow(
                            title = "Google signing certificate",
                            summary = if (state.officialGoogleSignerVerified) {
                                "Verified against official Google signing keys"
                            } else {
                                "Signature check failed"
                            },
                            leadingIcon = Icons.Rounded.GppGood,
                            trailingContent = {
                                StatusPill(
                                    label = if (state.officialGoogleSignerVerified) "Verified" else "Mismatch",
                                    tone = if (state.officialGoogleSignerVerified) StatusTone.Ok else StatusTone.Error,
                                )
                            },
                        )
                    }
                }
            }
        }

        if (state.supportsChanges) item(key = "play_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Info,
                text = "Remove components one at a time. Confirm each removal in the Android dialog.",
            )
        }

        item(key = "play_bottom") {
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
