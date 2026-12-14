package ai.alphacompute.os.settings.screens

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeipc.LocalAiJsonParser
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.LocalAiModelItem
import ai.alphacompute.nativeipc.LocalAiState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.LocalAiMeteredConfirmationVisit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Native Alpha OS Local AI management screen backed strictly by Alpha Core's
 * {@code AlphaPlatformBrokerService} ({@code AlphaLocalLlm} plugin dispatch).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalAiScreen(
    state: LocalAiState,
    confirmation: LocalAiMeteredConfirmationVisit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectMode: (LocalAiMode) -> Unit,
    onDownloadModel: (modelId: String, allowMetered: Boolean) -> Unit,
    onCancelDownload: (modelId: String) -> Unit,
    onActivateModel: (modelId: String) -> Unit,
    onDeleteModel: (modelId: String) -> Unit,
    onUnload: () -> Unit,
    onAdoptPreStaged: () -> Unit,
    modifier: Modifier = Modifier,
    refreshModifier: Modifier = Modifier,
) {
    val list = rememberLazyListState()
    val prompt = state.meteredPrompt
    SideEffect { confirmation.drawnPrompt = prompt }
    AndroidSettingsScaffold(
        title = NativeSettingsScreen.LOCAL_AI_TITLE,
        modifier = modifier,
        onNavigateBack = onBack,
        listState = list,
        actions = {
            IconButton(onClick = onRefresh, enabled = !state.busy, modifier = refreshModifier) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = NativeSettingsScreen.REFRESH_LOCAL_AI_STATUS,
                )
            }
        },
    ) {
        if (!state.brokerConnected || (!state.loaded && !state.busy)) {
            item(key = "local_ai_unavailable") {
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
                                        imageVector = Icons.Rounded.CloudOff,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Alpha Core unavailable",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = state.errorMessage
                                            ?: "Connect to Alpha Core to view device RAM fit and manage on-device models.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(
                                    label = if (state.busy) "Connecting" else "Offline",
                                    tone = if (state.busy) StatusTone.Active else StatusTone.Warn,
                                )
                            }
                            Button(
                                onClick = onRefresh,
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.busy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Connecting...")
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Retry connection")
                                }
                            }
                        }
                    }
                }
            }
            item(key = "local_ai_offline_banner") {
                SettingsInfoBanner(
                    icon = Icons.Rounded.Shield,
                    text = "Local AI model downloads, SHA-256 verification, and native llama.cpp inference are hosted by signature-verified Alpha Core.",
                )
            }
            return@AndroidSettingsScaffold
        }

        if (!state.loaded && state.busy) {
            item(key = "local_ai_loading") {
                SettingsCardGroup {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                            )
                            Text(
                                text = "Loading local AI status from Alpha Core...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            return@AndroidSettingsScaffold
        }

        val engineTone = if (state.engineAvailable) StatusTone.Ok else StatusTone.Warn
        val engineLabel = if (state.engineAvailable) "Engine ready" else "Engine unavailable"
        val ramSummary = buildString {
            if (state.availableRamMb >= 0L) {
                append("${LocalAiJsonParser.formatMegabytes(state.availableRamMb)} free of ")
            }
            append(LocalAiJsonParser.formatMegabytes(state.deviceRamMb))
            if (state.ramTier.isNotBlank()) {
                append(" (${state.ramTier} tier)")
            }
        }
        val activeSummary = buildString {
            val activeName = state.activeModel?.displayName ?: state.activeModelId ?: "None selected"
            append(activeName)
            append(" - ")
            append(state.activeStatus)
        }

        item(key = "local_ai_hero") {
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
                                    imageVector = Icons.Rounded.Memory,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "On-device inference",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = activeSummary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            StatusPill(label = engineLabel, tone = engineTone)
                        }

                        if (!state.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state.errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (!state.statusMessage.isNullOrBlank()) {
                            Text(
                                text = state.statusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onUnload,
                                enabled = !state.busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CleaningServices,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Release RAM")
                            }
                            OutlinedButton(
                                onClick = onAdoptPreStaged,
                                enabled = !state.busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Scan staged")
                            }
                        }
                    }
                }
                item {
                    SettingsActionRow(
                        title = "Device memory",
                        summary = ramSummary,
                        leadingIcon = Icons.Rounded.Memory,
                        trailingContent = {
                            StatusPill(
                                label = when {
                                    state.lowMemory -> "Low RAM"
                                    state.constrainedRamDevice -> "8 GB guard"
                                    else -> "Headroom"
                                },
                                tone = when {
                                    state.lowMemory -> StatusTone.Error
                                    state.constrainedRamDevice -> StatusTone.Active
                                    else -> StatusTone.Ok
                                },
                            )
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Available storage",
                        summary = "${LocalAiJsonParser.formatMegabytes(state.freeDiskMb)} free for GGUF bundles",
                        leadingIcon = Icons.Rounded.Storage,
                        trailingContent = {
                            StatusPill(
                                label = "${state.installedCount}/${state.models.size} installed",
                                tone = if (state.installedCount > 0) StatusTone.Ok else StatusTone.Neutral,
                            )
                        },
                    )
                }
                item {
                    SettingsActionRow(
                        title = "Download network",
                        summary = if (state.metered) {
                            "Metered link active - large downloads ask before using cellular data"
                        } else {
                            "Unmetered Wi-Fi detected - resumable Range downloads ready"
                        },
                        leadingIcon = if (state.metered) Icons.Rounded.SignalCellularAlt else Icons.Rounded.Wifi,
                        trailingContent = {
                            StatusPill(
                                label = if (state.metered) "Metered" else "Wi-Fi",
                                tone = if (state.metered) StatusTone.Warn else StatusTone.Ok,
                            )
                        },
                    )
                }
                if (!state.lastEvictionReason.isNullOrBlank()) {
                    item {
                        SettingsActionRow(
                            title = "Last memory release",
                            summary = "Weights evicted (${state.lastEvictionReason})",
                            leadingIcon = Icons.Rounded.Warning,
                            trailingContent = {
                                StatusPill(label = "Released", tone = StatusTone.Neutral)
                            },
                        )
                    }
                }
            }
        }

        if (prompt != null) {
            val pendingId = prompt.modelId
            val pending = state.models.firstOrNull { it.id == pendingId }
            val pendingName = pending?.displayName ?: pendingId
            item(key = METERED_HEADER) {
                val heading = remember(confirmation, prompt) { LocalAiMeteredConfirmationVisit.Placement(prompt) }
                DisposableEffect(heading) {
                    confirmation.heading = heading
                    onDispose { if (confirmation.heading === heading) confirmation.heading = null }
                }
                SettingsSectionHeader(
                    title = NativeSettingsScreen.LOCAL_AI_METERED_TITLE,
                    modifier = Modifier.onGloballyPositioned { coordinates ->
                        heading.visible = { coordinates.isFullyVisibleIn(list, METERED_HEADER) }
                    },
                )
            }
            item(key = METERED_CARD) {
                val card = remember(confirmation, prompt) { confirmation.Card(prompt) }
                DisposableEffect(card) {
                    confirmation.card = card
                    onDispose { if (confirmation.card === card) confirmation.card = null }
                }
                SettingsCardGroup {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "Download $pendingName over cellular?",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "You are on a metered network. Downloading a multi-gigabyte model may use cellular data.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { confirmation.dismiss(prompt) },
                                    enabled = !state.busy,
                                    modifier = Modifier.weight(1f).onGloballyPositioned { coordinates ->
                                        card.visible = { coordinates.isFullyVisibleIn(list, METERED_CARD) }
                                    },
                                ) {
                                    Text(NativeSettingsScreen.LOCAL_AI_METERED_CANCEL)
                                }
                                Button(
                                    onClick = { onDownloadModel(pendingId, true) },
                                    enabled = !state.busy && pending != null && !pending.installed &&
                                        !pending.isDownloading && pending.fit.fitsRam && pending.fit.fitsDisk,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Use cellular")
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "mode_header") {
            SettingsSectionHeader(title = "AI routing mode")
        }

        item(key = "mode_group") {
            SettingsCardGroup {
                LocalAiMode.entries.forEach { mode ->
                    item {
                        SettingsRadioRow(
                            title = mode.title,
                            summary = mode.summary,
                            selected = state.mode == mode,
                            enabled = !state.busy,
                            onClick = { onSelectMode(mode) },
                        )
                    }
                }
            }
        }

        item(key = "models_header") {
            SettingsSectionHeader(title = "Curated on-device models")
        }

        if (state.models.isEmpty()) {
            item(key = "models_empty") {
                SettingsCardGroup {
                    item {
                        SettingsActionRow(
                            title = "No curated models reported",
                            summary = "Alpha Core returned an empty model catalog. Tap refresh to query again.",
                            leadingIcon = Icons.Rounded.Memory,
                            onClick = onRefresh,
                        )
                    }
                }
            }
        } else {
            item(key = "models_group") {
                SettingsCardGroup {
                    state.models.forEach { model ->
                        item {
                            LocalAiModelRow(
                                model = model,
                                isBusy = state.busy && (state.busyModelId == null || state.busyModelId == model.id),
                                anyActionBusy = state.busy,
                                onDownload = { onDownloadModel(model.id, false) },
                                onCancel = { onCancelDownload(model.id) },
                                onActivate = { onActivateModel(model.id) },
                                onDelete = { onDeleteModel(model.id) },
                                onUnload = onUnload,
                            )
                        }
                    }
                }
            }
        }

        item(key = "local_ai_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = "Models are downloaded over resumable HTTP Range transfers, verified against pinned SHA-256 digests before activation, and stored in no-backup device storage.",
            )
        }

        item(key = "local_ai_bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private const val METERED_HEADER = "metered_confirm_header"
private const val METERED_CARD = "metered_confirm_card"

private fun LayoutCoordinates.isFullyVisibleIn(list: LazyListState, itemKey: String): Boolean {
    if (!isAttached || list.layoutInfo.visibleItemsInfo.none { it.key == itemKey }) return false
    val bounds = boundsInWindow()
    return !bounds.isEmpty && bounds.width + 1 >= size.width && bounds.height + 1 >= size.height
}

// spec/app/account/provider.md, "Story: See where my requests go"
internal val LocalAiModelItem.deviceFitLabel: String
    get() = when {
        !fit.fitsRam -> "Needs more RAM"
        !fit.fitsDisk -> "Hardware limit"
        else -> "Fits device"
    }

internal val LocalAiModelItem.recommendedForDevice: Boolean
    get() = recommended && fit.fitsRam && fit.fitsDisk

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalAiModelRow(
    model: LocalAiModelItem,
    isBusy: Boolean,
    anyActionBusy: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onActivate: () -> Unit,
    onDelete: () -> Unit,
    onUnload: () -> Unit,
) {
    val phaseLabel = when {
        model.active -> "Active"
        model.installPhase == "downloading" -> "Downloading ${model.percent}%"
        model.installPhase == "verifying" -> "Verifying SHA-256"
        model.installed -> "Installed"
        model.isPartial -> "Paused ${model.percent}%"
        model.installPhase == "failed" -> "Failed"
        else -> "Not installed"
    }
    val phaseTone = when {
        model.active -> StatusTone.Ok
        model.isDownloading -> StatusTone.Active
        model.installed -> StatusTone.Active
        model.installPhase == "failed" -> StatusTone.Error
        model.isPartial -> StatusTone.Warn
        else -> StatusTone.Neutral
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaParts = buildList {
                    add(LocalAiJsonParser.formatBytes(model.sizeBytes))
                    if (model.minRamMb > 0L) {
                        add("Min ${LocalAiJsonParser.formatMegabytes(model.minRamMb)} RAM")
                    }
                    if (model.fit.recommendedContextTokens > 0) {
                        add("${model.fit.recommendedContextTokens} ctx")
                    }
                    add(if (model.isChatModel) "Chat" else model.role)
                }
                Text(
                    text = metaParts.joinToString(" - "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                StatusPill(label = phaseLabel, tone = phaseTone)
            }
        }

        if (model.description.isNotBlank() && (!model.recommended || model.recommendedForDevice)) {
            Text(
                text = model.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (model.recommendedForDevice) {
                StatusPill(label = "Recommended", tone = StatusTone.Active)
            }
            StatusPill(
                label = model.deviceFitLabel,
                tone = if (model.fit.fitsRam && model.fit.fitsDisk) StatusTone.Ok else StatusTone.Warn,
            )
            model.installedOptionalArtifacts.forEach { artifact ->
                StatusPill(label = artifact, tone = StatusTone.Neutral)
            }
        }

        if (model.fit.reason.isNotBlank()) {
            Text(
                text = model.fit.reason,
                style = MaterialTheme.typography.bodySmall,
                color = if (model.fit.fits) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }

        if (model.isDownloading || model.isPartial) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (model.installPhase == "verifying") {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { (model.percent.coerceIn(0, 100)) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    text = "${LocalAiJsonParser.formatBytes(model.downloadedBytes)} / ${LocalAiJsonParser.formatBytes(model.sizeBytes)} (${model.percent}%)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (!model.lastError.isNullOrBlank()) {
            Text(
                text = "Last error: ${model.lastError}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                model.isDownloading -> {
                    OutlinedButton(
                        onClick = onCancel,
                        enabled = !anyActionBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Cancel download")
                    }
                }
                model.installed -> {
                    if (model.isChatModel && !model.active) {
                        Button(
                            onClick = onActivate,
                            enabled = !anyActionBusy && model.fit.fitsRam,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Activate")
                        }
                    } else if (model.active) {
                        OutlinedButton(
                            onClick = onUnload,
                            enabled = !anyActionBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CleaningServices,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Unload")
                        }
                    }
                    OutlinedButton(
                        onClick = onDelete,
                        enabled = !anyActionBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Delete")
                    }
                }
                else -> {
                    Button(
                        onClick = onDownload,
                        enabled = !anyActionBusy && model.fit.fitsRam && model.fit.fitsDisk,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (model.isPartial) "Resume download" else "Download")
                    }
                    if (model.isPartial) {
                        OutlinedButton(
                            onClick = onDelete,
                            enabled = !anyActionBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Discard")
                        }
                    }
                }
            }
        }
    }
}
