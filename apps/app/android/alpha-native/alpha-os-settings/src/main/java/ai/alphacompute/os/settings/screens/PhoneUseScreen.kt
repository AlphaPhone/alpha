package ai.alphacompute.os.settings.screens

import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeipc.PhoneUseState
import ai.alphacompute.nativeipc.ReversibleProfileManager
import ai.alphacompute.nativeipc.ProfileApplication
import ai.alphacompute.nativeipc.ProfilePreviewState
import ai.alphacompute.nativeipc.ProfileRestoreSummary
import ai.alphacompute.os.settings.AlphaThemeProvider
import ai.alphacompute.os.settings.OverlayChatReset
import ai.alphacompute.os.settings.PhoneControlActivityState
import ai.alphacompute.os.settings.PhoneControlReview
import ai.alphacompute.os.settings.rememberClearChat
import ai.alphacompute.os.settings.SettingsProfilePreviewVisit
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.SettingsSwitchRow
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

internal fun PhoneUseState.controlSummary(): String = when {
    accessibilityActive && controlBridgeV2Connected -> "Accessibility enabled and control bridge connected"
    accessibilityActive -> "Accessibility enabled"
    controlBridgeV2Connected -> "Control bridge connected"
    else -> "Open Android accessibility settings to check Alpha access"
}

private const val CONTROL_TIER = "tier_group"
private const val EXECUTION_DISPLAY = "surface_group"
private const val PROFILES = "profiles_group"

private enum class ProfilePreview(val id: String, val title: String, val label: String, val summary: String) {
    FOCUS("focus", "Focus Mode", NativeSettingsScreen.PREVIEW_FOCUS, "Priority Do Not Disturb and silenced notification banners"),
    RECORDING("recording", "Recording Mode", NativeSettingsScreen.PREVIEW_RECORDING, "Alarms only, 10 min screen timeout, and recording shortcuts"),
}

/**
 * Screen 2: Phone Use & APK Control - control tier status, Foreground vs VirtualDisplay switch,
 * interactive Reversible OS Profiles (Preview / Apply / Manual edit preservation / Restore),
 * discovered Android 17 AppFunctions, and mandatory human-takeover guards.
 */
@Composable
internal fun PhoneUseScreen(
    state: PhoneUseState,
    reset: OverlayChatReset,
    controls: PhoneControlReview,
    activity: PhoneControlActivityState = remember { PhoneControlActivityState() },
    seeScreenEnabled: Boolean = AlphaThemeProvider.DEFAULT_SEE_SCREEN_ENABLED,
    askBeforeActingEnabled: Boolean = true,
    onBack: () -> Unit,
    onOpenActivity: () -> Unit = {},
    onSeeScreenToggle: (Boolean) -> Unit = {},
    onAskBeforeActingToggle: (Boolean) -> Unit = {},
    onExecutionModeChange: (PhoneUseExecutionMode) -> Unit,
    onAccessibilityToggle: (Boolean) -> Unit,
    onPreviewProfile: (String, Boolean) -> ProfilePreviewState?,
    onDismissPreview: (Long) -> Boolean,
    onApplyProfile: (String) -> Unit,
    onRestoreProfile: () -> Unit,
    choices: VisibleSettingsChoices,
    previewChoices: VisibleSettingsChoices,
    previewVisit: SettingsProfilePreviewVisit,
    current: () -> Boolean,
) {
    val context = LocalContext.current
    val currentState by rememberUpdatedState(state)
    val clearChat = rememberClearChat(reset) { current() && currentState.previewingProfile == null }
    val openPreview: suspend (ProfilePreview) -> Boolean? = { preset ->
        val expected = onPreviewProfile(preset.id, true)
        if (expected == null) false else {
            val (heading, opened) = snapshotFlow { previewVisit.heading to currentState.previewingProfile }
                .first { (heading, opened) -> (opened?.visit ?: 0L) >= expected.visit &&
                    (opened?.visit != expected.visit || heading == expected.visit) }
            true.takeIf { current() && opened?.visit == expected.visit && heading == expected.visit }
        }
    }
    val cancelPreview: suspend (Long) -> Boolean? = { visit ->
        val before = currentState
        if (!current() || before.previewingProfile?.visit != visit || !onDismissPreview(visit)) false else {
            val (heading, after) = snapshotFlow { previewVisit.heading to currentState }
                .first { (heading, after) -> heading != visit && after.previewingProfile?.visit != visit }
            true.takeIf {
                current() && heading == null && after.previewingProfile == null &&
                    before.activeProfile == after.activeProfile && before.currentSettingValues == after.currentSettingValues
            }
        }
    }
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
            SettingsSectionHeader(title = "Control")
        }

        item(key = CONTROL_TIER) {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Control status",
                        summary = state.controlSummary(),
                        leadingIcon = Icons.Rounded.Layers,
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = "See screen",
                        summary = "Let Alpha read the current screen when you ask for help",
                        leadingIcon = Icons.Rounded.Visibility,
                        checked = seeScreenEnabled,
                        onCheckedChange = onSeeScreenToggle,
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = "Ask before Alpha acts",
                        summary = "Ask before deleting items or acting on screen. Messages and wallet transfers always ask.",
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        checked = askBeforeActingEnabled,
                        onCheckedChange = onAskBeforeActingToggle,
                    )
                }
                controls.offer?.let { offer ->
                    item {
                        SettingsActionRow(
                            title = "Restore phone controls",
                            leadingIcon = Icons.Rounded.Tune,
                            enabled = !reset.active && !controls.active && !controls.busyNotice && !activity.active,
                            onClick = { if (current()) controls.open(offer) },
                        )
                    }
                }
                item {
                    SettingsActionRow(
                        title = "Phone actions",
                        summary = "Review pending or unconfirmed phone actions",
                        leadingIcon = Icons.Rounded.VerifiedUser,
                        enabled = !reset.active && !controls.active && !controls.busyNotice && !activity.active,
                        onClick = { if (current()) onOpenActivity() },
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Clear chat",
                        leadingIcon = Icons.Rounded.ChatBubbleOutline,
                        enabled = !reset.active && !controls.active && !controls.busyNotice && !activity.active,
                        onClick = clearChat,
                    )
                }
                item {
                    SettingsSwitchRow(
                        title = NativeSettingsScreen.ACCESSIBILITY_FALLBACK,
                        summary = if (state.controlBridgeV2Connected) {
                            "Inspect the screen when direct app actions are unavailable"
                        } else {
                            "Manage this access in Android settings"
                        },
                        leadingIcon = Icons.Rounded.AccessibilityNew,
                        checked = state.accessibilityActive,
                        enabled = state.controlBridgeV2Connected,
                        onCheckedChange = onAccessibilityToggle,
                        titleModifier = if (state.controlBridgeV2Connected) {
                            with(choices) {
                                Modifier.track(CONTROL_TIER, NativeSettingsScreen.ACCESSIBILITY_FALLBACK, state.accessibilityActive)
                            }
                        } else Modifier,
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Android accessibility settings",
                        showChevron = true,
                        onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                                .onFailure {
                                    Toast.makeText(context, "Could not open Android accessibility settings.", Toast.LENGTH_SHORT).show()
                                }
                        },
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
                            titleModifier = with(choices) {
                                Modifier.track(EXECUTION_DISPLAY, mode.label, state.executionMode == mode)
                            },
                        )
                    }
                }
            }
        }

        item(key = "profiles_header") {
            SettingsSectionHeader(title = "Reversible OS profiles")
        }

        item(key = PROFILES) {
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Live device settings",
                        summary = liveSettingsSummary,
                        leadingIcon = Icons.Rounded.Tune,
                        trailingContent = {
                            val active = state.activeProfile
                            StatusPill(
                                label = when {
                                    state.profileChange is ProfileRestoreSummary && active != null -> "Restore pending"
                                    active != null && state.profileChange?.failedKeys?.isNotEmpty() == true -> "Partial"
                                    else -> active?.displayName ?: "No profile"
                                },
                                tone = StatusTone.Neutral,
                            )
                        },
                    )
                }

                val active = state.activeProfile
                val change = state.profileChange
                if (active == null) ProfilePreview.entries.forEach { preset ->
                    item {
                        ProfilePresetRow(
                            preset = preset,
                            showApply = state.previewingProfile == null,
                            onPreview = { onPreviewProfile(preset.id, false) },
                            onApply = {
                                if (current() && currentState.previewingProfile == null) onApplyProfile(preset.id)
                            },
                            previewModifier = with(choices) {
                                Modifier.track(PROFILES, preset.label, false, VisibleSettingsChoices.Change.Open { openPreview(preset) })
                            },
                        )
                    }
                }

                val preview = state.previewingProfile
                if (preview != null) {
                    item {
                        val previewAnchor = remember(preview.visit) { BringIntoViewRequester() }
                        val headingAnchor = remember(preview.visit) { BringIntoViewRequester() }
                        var previewHeight by remember(preview.visit) { mutableIntStateOf(0) }
                        DisposableEffect(preview.visit) {
                            onDispose { if (previewVisit.heading == preview.visit) previewVisit.heading = null }
                        }
                        LaunchedEffect(preview.visit) {
                            snapshotFlow {
                                val viewportHeight = choices.listState.layoutInfo.viewportSize.height
                                when {
                                    previewHeight == 0 || viewportHeight == 0 -> null
                                    previewHeight <= viewportHeight -> previewAnchor
                                    else -> headingAnchor
                                }
                            }.filterNotNull().first().bringIntoView()
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(previewAnchor)
                                .onGloballyPositioned { previewHeight = it.size.height }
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
                                    modifier = Modifier.bringIntoViewRequester(headingAnchor).onGloballyPositioned { heading ->
                                        val bounds = heading.boundsInWindow()
                                        if (currentState.previewingProfile?.visit == preview.visit) {
                                            previewVisit.heading = preview.visit.takeIf {
                                                heading.isAttached && !bounds.isEmpty && bounds.width + 1 >= heading.size.width &&
                                                    bounds.height + 1 >= heading.size.height
                                            }
                                        }
                                    },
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
                                if (preview.changes.isNotEmpty()) {
                                    Button(
                                        onClick = {
                                            if (current() && currentState.previewingProfile?.visit == preview.visit) {
                                                onApplyProfile(preview.profileId)
                                            }
                                        },
                                        modifier = Modifier.semantics { contentDescription = "Apply ${preview.displayName}" },
                                    ) {
                                        Text("Apply")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { onDismissPreview(preview.visit) },
                                    modifier = with(previewChoices) {
                                        Modifier.track(
                                            PROFILES, NativeSettingsScreen.CANCEL_PREVIEW, false,
                                            VisibleSettingsChoices.Change.Open { cancelPreview(preview.visit) }, preview.visit,
                                        )
                                    },
                                ) {
                                    Text(NativeSettingsScreen.CANCEL_PREVIEW)
                                }
                            }
                        }
                    }
                }

                if (change != null && preview == null) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val result = when (change) {
                                is ProfileApplication -> when {
                                    active != null -> "${active.displayName} receipt (${active.receiptId})"
                                    change.failedKeys.isNotEmpty() -> "Profile could not be applied"
                                    else -> "Settings already match"
                                }
                                is ProfileRestoreSummary -> if (active == null) "Restore complete" else "Restore incomplete"
                            }
                            Column(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                                Text(text = result, style = MaterialTheme.typography.titleMedium)
                                if (change.failedKeys.isNotEmpty()) {
                                    val failed = change.failedKeys.joinToString(", ") { ReversibleProfileManager.humanLabel(it) }
                                    Text(
                                        text = if (change is ProfileApplication) "Could not apply $failed" else "Could not restore $failed",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                if (change is ProfileRestoreSummary) {
                                    if (change.restoredLabels.isNotEmpty()) {
                                        Text("Restored ${change.restoredLabels.joinToString(", ")}")
                                    }
                                    change.preservedEditDescriptions.forEach { Text(it) }
                                }
                            }
                            if (active != null) {
                                Text(
                                    text = "Restore keeps your manual changes.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(onClick = {
                                    if (current() && currentState.activeProfile?.receiptId == active.receiptId) onRestoreProfile()
                                }) {
                                    Text(if (change is ProfileRestoreSummary) "Retry restore" else "Restore baseline")
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "appfunctions_header") {
            SettingsSectionHeader(title = "Supported app actions")
        }

        item(key = "appfunctions_group") {
            SettingsCardGroup {
                if (state.discoveredFunctions.isEmpty()) {
                    item {
                        SettingsActionRow(
                            title = if (state.appFunctionsAvailable) {
                                "No enabled app actions found"
                            } else {
                                "App action discovery unavailable"
                            },
                        )
                    }
                }
                state.discoveredFunctions.forEach { fn ->
                    item {
                        SettingsActionRow(
                            title = fn.displayName,
                            summary = fn.appLabel,
                            leadingIcon = Icons.Rounded.Extension,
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
    preset: ProfilePreview,
    showApply: Boolean,
    onPreview: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
    previewModifier: Modifier,
) {
    Column(
        modifier = modifier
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
                    text = preset.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = preset.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = onPreview,
                modifier = previewModifier.semantics { contentDescription = preset.label },
            ) {
                Text("Preview diff")
            }
            if (showApply) {
                OutlinedButton(
                    onClick = onApply,
                    modifier = Modifier.semantics { contentDescription = "Apply ${preset.title}" },
                ) {
                    Text("Apply")
                }
            }
        }
    }
}
