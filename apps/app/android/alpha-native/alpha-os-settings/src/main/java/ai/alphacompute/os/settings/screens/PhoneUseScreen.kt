package ai.alphacompute.os.settings.screens

import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeipc.PhoneUseState
import ai.alphacompute.nativeipc.ReversibleProfileManager
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Screen 2: Phone Use & APK Control - control tier status, Foreground vs VirtualDisplay switch,
 * interactive Reversible OS Profiles (Preview / Apply / Manual edit preservation / Restore),
 * discovered Android 17 AppFunctions, and mandatory human-takeover guards.
 */
private const val CONTROL_TIER = "tier_group"
private const val EXECUTION_DISPLAY = "surface_group"

@Composable
internal fun PhoneUseScreen(
    state: PhoneUseState,
    onBack: () -> Unit,
    onExecutionModeChange: (PhoneUseExecutionMode) -> Unit,
    onAccessibilityToggle: (Boolean) -> Unit,
    onPreviewProfile: (String) -> Unit,
    onDismissPreview: () -> Unit,
    onApplyProfile: (String) -> Unit,
    onSimulateManualEdit: () -> Unit,
    onRestoreProfile: () -> Unit,
    choices: VisibleSettingsChoices,
) {
    val dndLive = ReversibleProfileManager.formatValue(
        ReversibleProfileController.SettingKey.DO_NOT_DISTURB,
        state.currentSettingValues[ReversibleProfileController.SettingKey.DO_NOT_DISTURB],
    )
    val timeoutLive = ReversibleProfileManager.formatValue(
        ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS,
        state.currentSettingValues[ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS],
    )
    val volumeRaw = state.currentSettingValues[ReversibleProfileController.SettingKey.MEDIA_VOLUME]
    val liveSettingsSummary = buildString {
        append("Do Not Disturb: $dndLive · Screen timeout: $timeoutLive")
        if (!volumeRaw.isNullOrBlank()) {
            append(" · Media vol: $volumeRaw")
        }
    }

    AndroidSettingsScaffold(
        title = NativeSettingsScreen.Panel.PHONE_USE.title,
        onNavigateBack = onBack,
        listState = choices.listState,
    ) {
        item(key = "tier_header") {
            SettingsSectionHeader(title = "Control tier")
        }

        item(key = CONTROL_TIER) {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Active control stack",
                        summary = state.controlTierLabel,
                        leadingIcon = Icons.Rounded.Layers,
                        trailingContent = {
                            StatusPill(
                                label = if (state.controlBridgeV2Connected) "Bridge v2" else "Tier 1 + 2",
                                tone = StatusTone.Active,
                            )
                        },
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = NativeSettingsScreen.ACCESSIBILITY_FALLBACK,
                        summary = "Inspect app view hierarchy when AppFunctions are unavailable",
                        leadingIcon = Icons.Rounded.AccessibilityNew,
                        checked = state.accessibilityActive,
                        onCheckedChange = onAccessibilityToggle,
                        titleModifier = choices.track(CONTROL_TIER, NativeSettingsScreen.ACCESSIBILITY_FALLBACK, state.accessibilityActive),
                    )
                }
            }
        }

        item(key = "surface_header") {
            SettingsSectionHeader(title = "Execution display")
        }

        item(key = EXECUTION_DISPLAY) {
            SettingsCardGroup {
                PhoneUseExecutionMode.entries.forEach { mode ->
                    item {
                        SettingsRadioRow(
                            title = mode.label,
                            summary = mode.summary,
                            selected = state.executionMode == mode,
                            onClick = { onExecutionModeChange(mode) },
                            titleModifier = choices.track(EXECUTION_DISPLAY, mode.label, state.executionMode == mode),
                        )
                    }
                }
            }
        }

        item(key = "profiles_header") {
            SettingsSectionHeader(title = "Reversible OS profiles")
        }

        item(key = "profiles_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Live device settings",
                        summary = liveSettingsSummary,
                        leadingIcon = Icons.Rounded.Tune,
                        trailingContent = {
                            val active = state.activeProfile
                            StatusPill(
                                label = active?.displayName ?: "Baseline",
                                tone = if (active != null) StatusTone.Ok else StatusTone.Neutral,
                            )
                        },
                    )
                }

                item {
                    ProfilePresetRow(
                        title = "Focus Mode",
                        summary = "Priority Do Not Disturb and silenced notification banners",
                        isActive = state.activeProfile?.profileId == "focus",
                        onPreview = { onPreviewProfile("focus") },
                        onApply = { onApplyProfile("focus") },
                    )
                }

                item {
                    ProfilePresetRow(
                        title = "Recording Mode",
                        summary = "Alarms only, 10 min screen timeout, and recording shortcuts",
                        isActive = state.activeProfile?.profileId == "recording",
                        onPreview = { onPreviewProfile("recording") },
                        onApply = { onApplyProfile("recording") },
                    )
                }

                val preview = state.previewingProfile
                if (preview != null) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Preview: ${preview.displayName}",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                StatusPill(
                                    label = "${preview.changes.size} changes",
                                    tone = StatusTone.Active,
                                )
                            }
                            if (preview.changes.isEmpty()) {
                                Text(
                                    text = "All target settings already match this profile.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                preview.changes.forEach { diff ->
                                    Text(
                                        text = "${diff.label}: ${diff.beforeValue} → ${diff.targetValue}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(onClick = { onApplyProfile(preview.profileId) }) {
                                    Text("Apply")
                                }
                                OutlinedButton(onClick = onDismissPreview) {
                                    Text("Cancel")
                                }
                            }
                        }
                    }
                }

                val active = state.activeProfile
                if (active != null) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "${active.displayName} receipt (${active.receiptId})",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = active.manualEditSummary
                                    ?: "Restore reverts only profile-owned keys and preserves manual edits.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(onClick = onRestoreProfile) {
                                    Text("Restore baseline")
                                }
                                if (active.manualEditSimulatedKey == null) {
                                    FilledTonalButton(onClick = onSimulateManualEdit) {
                                        Text("Edit DND manually")
                                    }
                                }
                            }
                        }
                    }
                }

                val restored = state.lastRestoreSummary
                if (restored != null) {
                    item {
                        val details = buildString {
                            if (restored.restoredLabels.isNotEmpty()) {
                                append("Restored: ${restored.restoredLabels.joinToString(", ")}")
                            }
                            if (restored.preservedEditDescriptions.isNotEmpty()) {
                                if (isNotEmpty()) append("\n")
                                append("Preserved manual edit: ${restored.preservedEditDescriptions.joinToString(", ")}")
                            }
                        }
                        SettingsActionRow(
                            title = "Baseline restored",
                            summary = details.ifBlank { "No settings required restoration." },
                            trailingContent = {
                                StatusPill(label = "Verified", tone = StatusTone.Ok)
                            },
                        )
                    }
                }
            }
        }

        item(key = "appfunctions_header") {
            SettingsSectionHeader(title = "Discovered Android 17 AppFunctions")
        }

        item(key = "appfunctions_group") {
            SettingsCardGroup {
                state.discoveredFunctions.forEach { fn ->
                    item {
                        SettingsActionRow(
                            title = fn.displayName,
                            summary = "${fn.appLabel} (${fn.packageName}) · ${fn.parameters.size} params",
                            leadingIcon = Icons.Rounded.Extension,
                            trailingContent = {
                                StatusPill(label = "Schema", tone = StatusTone.Neutral)
                            },
                        )
                    }
                }
            }
        }

        item(key = "guards_header") {
            SettingsSectionHeader(title = "Mandatory human takeover")
        }

        item(key = "guards_group") {
            SettingsCardGroup {
                state.takeoverGuards.forEach { guard ->
                    item {
                        SettingsActionRow(
                            title = guard.title,
                            summary = guard.summary,
                            leadingIcon = Icons.Rounded.GppGood,
                            trailingContent = {
                                StatusPill(label = "Locked", tone = StatusTone.Ok)
                            },
                        )
                    }
                }
            }
        }

        item(key = "phone_use_bottom") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ProfilePresetRow(
    title: String,
    summary: String,
    isActive: Boolean,
    onPreview: () -> Unit,
    onApply: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isActive) {
                StatusPill(label = "Active", tone = StatusTone.Ok)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onPreview) {
                Text("Preview diff")
            }
            if (!isActive) {
                OutlinedButton(onClick = onApply) {
                    Text("Apply")
                }
            }
        }
    }
}
