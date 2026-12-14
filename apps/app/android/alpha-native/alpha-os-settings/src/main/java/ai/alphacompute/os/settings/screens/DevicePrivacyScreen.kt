package ai.alphacompute.os.settings.screens

import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.device.AutoRebootInterval
import ai.alphacompute.os.settings.device.CellularSimStatus
import ai.alphacompute.os.settings.device.DevicePrivacyUiState
import ai.alphacompute.os.settings.device.HardwareControlCapability
import ai.alphacompute.os.settings.device.LocalPiiRow
import ai.alphacompute.os.settings.device.LocalPiiVisit
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UsbOff
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun DevicePrivacyScreen(
    state: DevicePrivacyUiState,
    pii: LocalPiiVisit,
    onBack: () -> Unit,
    onSmoothDisplayToggle: (Boolean) -> Unit,
    onAdaptiveBrightnessToggle: (Boolean) -> Unit,
    onLockedUsbToggle: (Boolean) -> Unit,
    onBatteryLimitToggle: (Boolean) -> Unit,
    onDisable2gToggle: (Boolean) -> Unit,
    onSelectAutoReboot: (AutoRebootInterval) -> Unit,
    onOpenWriteSettingsPermission: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    onOpenUsbSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenMobileNetworkSettings: () -> Unit,
    onOpenCellularSecuritySettings: () -> Unit,
    onOpenSimLockSettings: () -> Unit,
    onOpenSecurityLockSettings: () -> Unit,
) {
    val maxHzInt = state.maxRefreshRateHz.roundToInt()

    AndroidSettingsScaffold(
        title = "Device & privacy",
        onNavigateBack = onBack,
    ) {
        if (!state.statusNote.isNullOrBlank()) {
            item(key = "privacy_status_note") {
                SettingsInfoBanner(
                    icon = Icons.Rounded.Info,
                    text = state.statusNote,
                )
            }
        }

        // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
        item(key = "privacy_header") {
            SettingsSectionHeader(title = "Privacy")
        }

        item(key = "privacy_local_pii") {
            val shown = pii.row
            val label = "Local PII redaction"
            SettingsCardGroup(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                item {
                    when (shown) {
                        LocalPiiRow.Offline -> SettingsActionRow(
                            title = label, trailingText = "Check again",
                            summary = "Connect to Alpha to check this setting.",
                            onClick = { pii.refresh(shown) },
                        )
                        is LocalPiiRow.Saved -> if (!shown.known) SettingsActionRow(
                            title = label,
                            summary = "Alpha is offline. Choose what happens when it reconnects.",
                        ) else SettingsSwitchRow(
                            title = label,
                            leadingIcon = Icons.Rounded.Shield,
                            checked = shown.enabled,
                            summary = if (shown.pending) "Saved. Change pending until Alpha reconnects."
                                else "Saved preference. Alpha is offline.",
                            onCheckedChange = { pii.setEnabled(shown, it) },
                        )
                        is LocalPiiRow.Pending -> SettingsActionRow(
                            title = label,
                            summary = if (shown.writing) "Updating the setting…" else "Checking the setting…",
                        )
                        is LocalPiiRow.Unconfirmed -> SettingsActionRow(
                            title = label, trailingText = "Retry",
                            summary = if (shown.writing) "Change unconfirmed. Check the current setting."
                                else "Couldn’t read the current setting.",
                            onClick = { pii.refresh(shown) },
                        )
                        is LocalPiiRow.Status -> SettingsSwitchRow(
                            title = label,
                            leadingIcon = Icons.Rounded.Shield,
                            checked = shown.enabled,
                            summary = when {
                                !shown.available -> "The on-device model is unavailable. Secret protection stays on."
                                shown.loaded -> "Hides personal details on this phone before cloud requests."
                                shown.enabled -> "Local protection hasn’t been confirmed."
                                else -> "Local scanning is off. Secret protection stays on."
                            },
                            onCheckedChange = { pii.setEnabled(shown, it) },
                        )
                    }
                }
                if (shown is LocalPiiRow.Saved && !shown.known) {
                    item { SettingsActionRow(title = "Turn on local redaction", onClick = { pii.setEnabled(shown, true) }) }
                    item { SettingsActionRow(title = "Leave local redaction off", onClick = { pii.setEnabled(shown, false) }) }
                }
                if (shown is LocalPiiRow.Status && shown.unconfirmed) {
                    item {
                        SettingsActionRow(
                            title = if (shown.enabled) "Retry loading the model" else "Retry turning off local scanning",
                            onClick = { pii.retry(shown) },
                        )
                    }
                }
            }
        }

        // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
        item(key = "display_header") {
            SettingsSectionHeader(title = "Display")
        }

        item(key = "display_group") {
            SettingsCardGroup {
                if (!state.canWriteSystemSettings) {
                    item {
                        SettingsActionRow(
                            title = "Modify system settings",
                            summary = "Required to change refresh rate and adaptive brightness directly",
                            leadingIcon = Icons.Rounded.Tune,
                            showChevron = true,
                            onClick = onOpenWriteSettingsPermission,
                            trailingContent = {
                                StatusPill(label = "Required", tone = StatusTone.Warn)
                            },
                        )
                    }
                }
                item {
                    val peak = state.displayPeakHz
                    val smoothSummary = when {
                        !state.supportsHighRefreshRate -> "This display reports up to $maxHzInt Hz."
                        peak == null -> "Peak setting unavailable. This display supports up to $maxHzInt Hz."
                        else -> "Peak refresh rate set to $peak Hz"
                    }
                    SettingsSwitchRow(
                        title = "Smooth display",
                        enabled = state.supportsHighRefreshRate,
                        summary = smoothSummary,
                        checked = state.smoothDisplayEnabled,
                        onCheckedChange = onSmoothDisplayToggle,
                        leadingIcon = Icons.Rounded.Speed,
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = "Adaptive brightness",
                        summary = if (state.adaptiveBrightnessEnabled) {
                            "Automatically adjusts screen brightness for your environment"
                        } else {
                            "Brightness stays at your chosen manual level"
                        },
                        checked = state.adaptiveBrightnessEnabled,
                        onCheckedChange = onAdaptiveBrightnessToggle,
                        leadingIcon = Icons.Rounded.BrightnessAuto,
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Display settings",
                        summary = "Brightness level, screen timeout, and color calibration",
                        leadingIcon = Icons.Rounded.Tune,
                        showChevron = true,
                        onClick = onOpenDisplaySettings,
                    )
                }
            }
        }

        item(key = "hardware_header") {
            SettingsSectionHeader(title = "Hardware protection")
        }

        item(key = "hardware_group") {
            SettingsCardGroup {
                if (state.usbProtectionCapability == HardwareControlCapability.ENFORCED) {
                    item {
                        SettingsSwitchRow(
                            title = "Locked USB-C protection",
                            summary = if (state.usbProtectionEnabled) {
                                "Blocks new USB-C data connections while your phone is locked"
                            } else {
                                "Allows USB-C accessories while locked"
                            },
                            checked = state.usbProtectionEnabled,
                            onCheckedChange = onLockedUsbToggle,
                            leadingIcon = Icons.Rounded.UsbOff,
                        )
                    }
                } else {
                    item {
                        SettingsActionRow(
                            title = "Locked USB-C protection",
                            summary = "Manage USB data connections in Android settings",
                            leadingIcon = Icons.Rounded.UsbOff,
                            showChevron = true,
                            onClick = onOpenUsbSettings,
                            trailingContent = {
                                StatusPill(label = "System", tone = StatusTone.Neutral)
                            },
                        )
                    }
                }

                if (state.batteryLimitCapability == HardwareControlCapability.ENFORCED) {
                    item {
                        val batteryDetail = buildString {
                            if (state.batteryLevelPercent in 0..100) {
                                append("Battery at ${state.batteryLevelPercent}%")
                                if (state.isCharging) append(" (charging)")
                                append(" - ")
                            }
                            if (state.batteryLimitEnabled) {
                                append("Pauses charging at 80% to preserve battery lifespan")
                            } else {
                                append("Charges normally to 100%")
                            }
                        }
                        SettingsSwitchRow(
                            title = "80% battery health limit",
                            summary = batteryDetail,
                            checked = state.batteryLimitEnabled,
                            onCheckedChange = onBatteryLimitToggle,
                            leadingIcon = Icons.Rounded.BatteryChargingFull,
                        )
                    }
                } else {
                    item {
                        val batteryDetail = buildString {
                            if (state.batteryLevelPercent in 0..100) {
                                append("Battery at ${state.batteryLevelPercent}% - ")
                            }
                            append("Manage charging limit in Android Battery settings")
                        }
                        SettingsActionRow(
                            title = "80% battery health limit",
                            summary = batteryDetail,
                            leadingIcon = Icons.Rounded.BatteryChargingFull,
                            showChevron = true,
                            onClick = onOpenBatterySettings,
                            trailingContent = {
                                StatusPill(label = "System", tone = StatusTone.Neutral)
                            },
                        )
                    }
                }
            }
        }

        item(key = "cellular_header") {
            SettingsSectionHeader(title = "Cellular & network protection")
        }

        item(key = "cellular_group") {
            SettingsCardGroup {
                if (state.disable2gCapability == HardwareControlCapability.ENFORCED) {
                    item {
                        SettingsSwitchRow(
                            title = "Block 2G connectivity",
                            summary = if (state.disable2gEnabled) {
                                "Legacy 2G cellular networks are disabled to prevent downgrade attacks"
                            } else {
                                "Allows fallback to legacy 2G cellular networks"
                            },
                            checked = state.disable2gEnabled,
                            onCheckedChange = onDisable2gToggle,
                            leadingIcon = Icons.Rounded.SignalCellularAlt,
                        )
                    }
                } else {
                    item {
                        val twoGSummary = if (state.hasTelephonyHardware) {
                            "Disable legacy 2G radio in Android Mobile Network settings"
                        } else {
                            "No cellular radio detected on this device"
                        }
                        SettingsActionRow(
                            title = "Block 2G connectivity",
                            summary = twoGSummary,
                            leadingIcon = Icons.Rounded.SignalCellularAlt,
                            showChevron = state.hasTelephonyHardware,
                            onClick = onOpenMobileNetworkSettings,
                            trailingContent = {
                                StatusPill(
                                    label = if (state.hasTelephonyHardware) "System" else "No radio",
                                    tone = StatusTone.Neutral,
                                )
                            },
                        )
                    }
                }

                item {
                    val securitySummary = if (state.cellularSecuritySupported) {
                        "Manage null-cipher encryption alerts and unencrypted cell-tower warnings in Android settings"
                    } else if (state.hasTelephonyHardware) {
                        "Open Android Mobile Network settings to review carrier encryption and radio controls"
                    } else {
                        "Cellular modem security controls require a cellular radio"
                    }
                    SettingsActionRow(
                        title = "Cellular network security",
                        summary = securitySummary,
                        leadingIcon = Icons.Rounded.Shield,
                        showChevron = true,
                        onClick = onOpenCellularSecuritySettings,
                        trailingContent = {
                            StatusPill(
                                label = if (state.cellularSecuritySupported) "System" else "Android",
                                tone = StatusTone.Neutral,
                            )
                        },
                    )
                }

                item {
                    val (simPillLabel, simPillTone, simSummary) = when {
                        !state.isDeviceSecure -> Triple(
                            "Lock needed",
                            StatusTone.Warn,
                            "Set a screen lock to enable SIM lock and theft protection in Android Security settings",
                        )
                        state.simStatus == CellularSimStatus.PIN_LOCKED ||
                            state.simStatus == CellularSimStatus.PUK_LOCKED -> Triple(
                            "SIM locked",
                            StatusTone.Ok,
                            "SIM PIN lock is active. Manage SIM lock and theft protection in Android Security settings",
                        )
                        state.simStatus == CellularSimStatus.READY -> Triple(
                            "Device lock",
                            StatusTone.Ok,
                            "SIM ready with screen lock enabled. Manage SIM PIN and theft protection in Android Security settings",
                        )
                        state.simStatus == CellularSimStatus.ABSENT -> Triple(
                            "No SIM",
                            StatusTone.Neutral,
                            "No physical SIM inserted. Manage eSIM and theft protection in Android Security settings",
                        )
                        else -> Triple(
                            "System",
                            StatusTone.Neutral,
                            "Manage SIM PIN lock and theft protection in Android Security settings",
                        )
                    }
                    SettingsActionRow(
                        title = "SIM lock & theft protection",
                        summary = simSummary,
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        showChevron = true,
                        onClick = onOpenSimLockSettings,
                        trailingContent = {
                            StatusPill(label = simPillLabel, tone = simPillTone)
                        },
                    )
                }
            }
        }

        // spec/app/settings/preferences.md, "Story: Check which device settings took effect"
        item(key = "autoreboot_header") {
            SettingsSectionHeader(title = "Auto-reboot")
        }

        item(key = "autoreboot_group") {
            SettingsCardGroup {
                item {
                    val statusSummary = when {
                        !state.autoRebootEnforceable ->
                            "Preference only. This build does not restart your phone after inactivity."
                        state.autoRebootInterval == AutoRebootInterval.OFF ->
                            "Disabled. Choose an inactivity timeout to return your phone to a locked encrypted state."
                        state.isDeviceSecure ->
                            "Restarts automatically after ${state.autoRebootInterval.label} without unlocking."
                        else ->
                            "Timer set to ${state.autoRebootInterval.label}. Set a screen lock to protect storage on restart."
                    }
                    val (pillLabel, pillTone) = when {
                        state.autoRebootInterval == AutoRebootInterval.OFF -> "Off" to StatusTone.Neutral
                        state.autoRebootEnforceable && state.isDeviceSecure -> state.autoRebootInterval.shortLabel to StatusTone.Ok
                        state.autoRebootEnforceable -> "No lock" to StatusTone.Warn
                        else -> "Saved" to StatusTone.Neutral
                    }
                    SettingsActionRow(
                        title = "Inactivity reboot timer",
                        summary = statusSummary,
                        leadingIcon = Icons.Rounded.RestartAlt,
                        trailingContent = {
                            StatusPill(label = pillLabel, tone = pillTone)
                        },
                    )
                }

                if (!state.isDeviceSecure) {
                    item {
                        SettingsActionRow(
                            title = "Screen lock",
                            summary = "Protect access to your phone with a PIN, pattern, or password.",
                            leadingIcon = Icons.Rounded.Lock,
                            showChevron = true,
                            onClick = onOpenSecurityLockSettings,
                            trailingContent = {
                                StatusPill(label = "Not set", tone = StatusTone.Warn)
                            },
                        )
                    }
                }

                AutoRebootInterval.entries.forEach { option ->
                    item {
                        val optionSummary = if (!state.autoRebootEnforceable) null else when (option) {
                            AutoRebootInterval.OFF -> "Never restart automatically for inactivity"
                            AutoRebootInterval.HOURS_12 -> "Strongest protection for high-risk travel"
                            AutoRebootInterval.HOURS_18 -> "Recommended daily balance"
                            AutoRebootInterval.HOURS_24 -> "Restarts after a full day locked"
                            AutoRebootInterval.HOURS_72 -> "Restarts after three days locked"
                        }
                        SettingsRadioRow(
                            title = option.label,
                            summary = optionSummary,
                            selected = state.autoRebootInterval == option,
                            onClick = { onSelectAutoReboot(option) },
                        )
                    }
                }
            }
        }

        item(key = "privacy_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Security,
                text = "Open controls marked System in Android settings to check their current status.",
            )
        }

        item(key = "privacy_bottom") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
