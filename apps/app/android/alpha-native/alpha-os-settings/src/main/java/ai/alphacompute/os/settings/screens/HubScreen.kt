package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.AlphaOsUiState
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeipc.PlayInstallPhase
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.MountedSettingsHubLink
import ai.alphacompute.os.settings.SettingsHubLink
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.account.AgentRecoveryStatus
import ai.alphacompute.os.settings.byok.ProviderKeysUiState
import ai.alphacompute.os.settings.device.DevicePrivacyUiState
import ai.alphacompute.os.settings.updates.SystemUpdatesUiState
import ai.alphacompute.os.settings.vault.PasswordVaultUiState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhonelinkSetup
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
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

internal fun residentAgentSummary(serving: Boolean, mode: LocalAiMode?, account: AccountBillingUiState): String = when {
    mode == LocalAiMode.CLOUD && !account.loaded -> "Checking account…"
    mode == LocalAiMode.CLOUD && !account.isSignedIn -> "Sign in under Account for Alpha Cloud"
    account.agentRecoveryStatus == AgentRecoveryStatus.RECONNECTING -> "Reconnecting…"
    serving -> "Connected"
    account.agentStartReview?.restartRequired == true -> account.agentStartReview.label
    account.agentStartReview?.records == true -> "Review kept records in Account"
    account.agentStartReview != null -> "Start agent in Account"
    mode == LocalAiMode.OWN_KEY -> "Check AI engine & API keys"
    mode == LocalAiMode.LOCAL -> "Check Local AI"
    account.isSignedIn && account.agentRecoveryStatus == AgentRecoveryStatus.NEEDS_RETRY -> "Reconnect in Account"
    else -> "Waiting for Alpha Core"
}

/**
 * Screen 1: Alpha OS Hub - clean native Android 16 Settings homepage organized around Account,
 * AI & security, Device controls, and System shortcuts.
 */
@Composable
internal fun HubScreen(
    state: AlphaOsUiState,
    serving: Boolean,
    accountState: AccountBillingUiState = AccountBillingUiState(),
    updatesState: SystemUpdatesUiState = SystemUpdatesUiState(),
    vaultState: PasswordVaultUiState = PasswordVaultUiState(),
    providerKeysState: ProviderKeysUiState = ProviderKeysUiState(),
    devicePrivacyState: DevicePrivacyUiState = DevicePrivacyUiState(),
    onNavigate: (SettingsHubLink) -> Unit,
    onLinkPlaced: (MountedSettingsHubLink, LayoutCoordinates) -> Unit,
    onLinkRemoved: (MountedSettingsHubLink) -> Unit,
    onOpenCarrierSetup: () -> Unit,
    onOpenWelcomeSetup: () -> Unit = {},
    onOpenAndroidSettings: () -> Unit = {},
) {
    val phoneUseSummary = buildString {
        val activeProfile = state.phoneUse.activeProfile
        if (activeProfile != null) {
            val change = state.phoneUse.profileChange
            append(activeProfile.displayName)
            append(when {
                change is ai.alphacompute.nativeipc.ProfileRestoreSummary -> " restore pending"
                change?.failedKeys?.isNotEmpty() == true -> " partially applied"
                else -> " active"
            })
        } else if (state.phoneUse.executionMode == PhoneUseExecutionMode.VIRTUAL_DISPLAY) {
            append("Background sandbox")
        } else {
            append("On-screen control")
        }
    }

    val notificationsSummary = if (state.notifications.shadeSummariesEnabled) {
        "Summaries on - Sensitive alerts excluded"
    } else {
        "Summaries paused"
    }

    val playSummary = when {
        !state.sandboxedPlay.supportsChanges -> "Sandboxed Play unavailable"
        state.sandboxedPlay.phase == PlayInstallPhase.UNINSTALLING -> "Removing Google Play…"
        state.sandboxedPlay.isFullyInstalled -> "Installed in user sandbox"
        state.sandboxedPlay.isBusy -> "Installing Google Play..."
        else -> "Optional sandboxed Google services"
    }

    val themesSummary = "${state.themes.activeThemeMode.displayName} - ${state.themes.activeNavMode.title}"

    val accountTone = when {
        !accountState.loaded && accountState.loading -> StatusTone.Active
        accountState.isSignedIn -> StatusTone.Ok
        else -> StatusTone.Neutral
    }
    val vaultTone = when {
        !vaultState.autofill.deviceSecure -> StatusTone.Warn
        vaultState.autofill.autofillSelection == "this-app" ||
            (vaultState.protonPass.selection == "proton" && vaultState.protonPass.isVerifiedInstalled) -> StatusTone.Ok
        else -> StatusTone.Neutral
    }
    val updatesTone = when {
        updatesState.coordinatorState.pending || updatesState.availableOffer != null -> StatusTone.Active
        updatesState.rebootRecommended -> StatusTone.Warn
        else -> StatusTone.Ok
    }
    val byokTone = when {
        providerKeysState.activeMode == LocalAiMode.OWN_KEY && providerKeysState.hasSavedLlmKey && providerKeysState.coreBridgeSynced -> StatusTone.Ok
        providerKeysState.activeMode == LocalAiMode.OWN_KEY -> StatusTone.Warn
        else -> StatusTone.Active
    }

    AndroidSettingsScaffold(title = NativeSettingsScreen.HUB_TITLE) {
        item(key = "account_card") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.ACCOUNT.label,
                        modifier = Modifier.trackLink(SettingsHubLink.ACCOUNT, onLinkPlaced, onLinkRemoved),
                        summary = accountState.agentStartReview?.takeUnless { serving }?.label ?: accountState.hubSummaryLine,
                        leadingIcon = Icons.Rounded.AccountCircle,
                        iconTint = MaterialTheme.colorScheme.onSurface,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.ACCOUNT) },
                        trailingContent = {
                            StatusPill(
                                label = accountState.hubStatusPill,
                                tone = accountTone,
                            )
                        },
                    )
                }
            }
        }

        item(key = "resident_agent") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.RESIDENT_AGENT.label,
                        modifier = Modifier.trackLink(SettingsHubLink.RESIDENT_AGENT, onLinkPlaced, onLinkRemoved),
                        summary = residentAgentSummary(serving, state.localAi.mode, accountState),
                        leadingIcon = Icons.Rounded.Settings,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.RESIDENT_AGENT) },
                    )
                }
            }
        }

        item(key = "ai_security_header") {
            SettingsSectionHeader(title = "AI & security")
        }

        item(key = "ai_security_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.LOCAL_AI.label,
                        modifier = Modifier.trackLink(SettingsHubLink.LOCAL_AI, onLinkPlaced, onLinkRemoved),
                        summary = "Manage on-device models",
                        leadingIcon = Icons.Rounded.Tune,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.LOCAL_AI) },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.PROVIDER_KEYS.label,
                        modifier = Modifier.trackLink(SettingsHubLink.PROVIDER_KEYS, onLinkPlaced, onLinkRemoved),
                        summary = providerKeysState.hubSummaryLine,
                        leadingIcon = Icons.Rounded.Tune,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.PROVIDER_KEYS) },
                        trailingContent = {
                            StatusPill(
                                label = providerKeysState.hubStatusPill,
                                tone = byokTone,
                            )
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.PASSWORDS.label,
                        modifier = Modifier.trackLink(SettingsHubLink.PASSWORDS, onLinkPlaced, onLinkRemoved),
                        summary = vaultState.hubSummaryLine,
                        leadingIcon = Icons.Rounded.Key,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.PASSWORDS) },
                        trailingContent = {
                            StatusPill(
                                label = vaultState.hubStatusPill,
                                tone = vaultTone,
                            )
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.UPDATES.label,
                        modifier = Modifier.trackLink(SettingsHubLink.UPDATES, onLinkPlaced, onLinkRemoved),
                        summary = updatesState.hubSummaryLine,
                        leadingIcon = Icons.Rounded.SystemUpdate,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.UPDATES) },
                        trailingContent = {
                            StatusPill(
                                label = updatesState.hubStatusPill,
                                tone = updatesTone,
                            )
                        },
                    )
                }
            }
        }

        item(key = "device_header") {
            SettingsSectionHeader(title = "Device")
        }

        item(key = "device_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.PHONE_USE.label,
                        modifier = Modifier.trackLink(SettingsHubLink.PHONE_USE, onLinkPlaced, onLinkRemoved),
                        summary = phoneUseSummary,
                        leadingIcon = Icons.Rounded.TouchApp,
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
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.NOTIFICATIONS) },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.THEMES.label,
                        modifier = Modifier.trackLink(SettingsHubLink.THEMES, onLinkPlaced, onLinkRemoved),
                        summary = themesSummary,
                        leadingIcon = Icons.Rounded.Palette,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.THEMES) },
                    )
                }
                item {
                    val privacyPill = devicePrivacyState.hubStatusPill
                    SettingsActionRow(
                        title = SettingsHubLink.DEVICE_PRIVACY.label,
                        modifier = Modifier.trackLink(SettingsHubLink.DEVICE_PRIVACY, onLinkPlaced, onLinkRemoved),
                        summary = devicePrivacyState.hubSummaryLine.ifBlank { "Display, USB-C, battery limit, and auto-reboot" },
                        leadingIcon = Icons.Rounded.Security,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.DEVICE_PRIVACY) },
                        trailingContent = if (privacyPill != null) {
                            { StatusPill(label = privacyPill, tone = StatusTone.Ok) }
                        } else {
                            null
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = SettingsHubLink.SANDBOXED_PLAY.label,
                        modifier = Modifier.trackLink(SettingsHubLink.SANDBOXED_PLAY, onLinkPlaced, onLinkRemoved),
                        summary = playSummary,
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        showChevron = true,
                        onClick = { onNavigate(SettingsHubLink.SANDBOXED_PLAY) },
                    )
                }
            }
        }

        item(key = "system_header") {
            SettingsSectionHeader(title = "System")
        }

        item(key = "system_group") {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Android Settings",
                        summary = "Wi-Fi, Bluetooth, Display, and Security",
                        leadingIcon = Icons.Rounded.Settings,
                        showChevron = true,
                        onClick = onOpenAndroidSettings,
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Carrier & SIM setup",
                        summary = "Find the IMEI or SIM details your carrier needs",
                        leadingIcon = Icons.Rounded.PhonelinkSetup,
                        showChevron = true,
                        onClick = onOpenCarrierSetup,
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
                        "Active"
                    } else {
                        resolveAvfStatusBadgeLabel(state.avfTerminal)
                    }
                    val avfSummary = when {
                        bridgeRunning -> "CLI bridge active on port ${state.linuxBridge.port}"
                        state.avfTerminal.availability == "ready" -> "Debian terminal ready"
                        state.avfTerminal.availability == "needs_enable" -> "Enable in Developer options"
                        else -> "Debian terminal environment"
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
                item {
                    SettingsActionRow(
                        title = "Welcome Setup",
                        summary = "Revisit initial Alpha setup",
                        leadingIcon = Icons.Rounded.PhonelinkSetup,
                        showChevron = true,
                        onClick = onOpenWelcomeSetup,
                    )
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
