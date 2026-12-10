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
import ai.alphacompute.os.settings.device.DevicePrivacyUiState
import ai.alphacompute.os.settings.device.HardwareControlCapability
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UsbOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun DevicePrivacyScreen(
    state: DevicePrivacyUiState,
    onBack: () -> Unit,
    onSmoothDisplayToggle: (Boolean) -> Unit,
    onAdaptiveBrightnessToggle: (Boolean) -> Unit,
    onLockedUsbToggle: (Boolean) -> Unit,
    onBatteryLimitToggle: (Boolean) -> Unit,
    onSelectAutoReboot: (AutoRebootInterval) -> Unit,
    onOpenWriteSettingsPermission: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    onOpenUsbSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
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
                    val smoothSummary = when {
                        !state.supportsHighRefreshRate ->
                            "This display reports up to $maxHzInt Hz. On 120 Hz hardware, raises peak refresh rate for smoother motion."
                        state.smoothDisplayEnabled ->
                            "Raises peak refresh rate up to $maxHzInt Hz for smoother scrolling"
                        else ->
                            "Locked to 60 Hz to save battery"
                    }
                    SettingsSwitchRow(
                        title = "120 Hz smooth display",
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

        item(key = "autoreboot_header") {
            SettingsSectionHeader(title = "Auto-reboot")
        }

        item(key = "autoreboot_group") {
            SettingsCardGroup {
                item {
                    val statusSummary = when {
                        state.autoRebootInterval == AutoRebootInterval.OFF ->
                            "Disabled. Choose an inactivity timeout to return your phone to a locked encrypted state."
                        state.autoRebootEnforceable && state.isDeviceSecure ->
                            "Restarts automatically after ${state.autoRebootInterval.label} without unlocking."
                        state.autoRebootEnforceable ->
                            "Timer set to ${state.autoRebootInterval.label}. Set a screen lock to protect storage on restart."
                        else ->
                            "Saved as ${state.autoRebootInterval.label}. System privilege is required for OS firmware enforcement on this build."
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
                            summary = "Set a PIN, pattern, or password so auto-reboot protects your encrypted data",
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
                        val optionSummary = when (option) {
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
                text = "Hardware protections that require firmware privileges always report their true enforcement status on this device.",
            )
        }

        item(key = "privacy_bottom") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
