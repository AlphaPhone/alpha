package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Train
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

private fun passKindIcon(kind: PassKind): ImageVector = when (kind) {
    PassKind.BOARDING_PASS -> Icons.Rounded.Flight
    PassKind.EVENT_TICKET -> Icons.Rounded.ConfirmationNumber
    PassKind.LOYALTY_CARD -> Icons.Rounded.Badge
    PassKind.MEMBERSHIP_CARD -> Icons.Rounded.Badge
    PassKind.TRANSIT_PASS -> Icons.Rounded.Train
    PassKind.BANK_LINK -> Icons.Rounded.AccountBalance
}

private fun resolvePassCardColors(pass: WalletPassRecord, palette: WalletOgPalette): Pair<Color, Color> {
    val bgArgb = WalletPassSecurity.parseColorArgb(pass.backgroundColor)
    if (bgArgb == null) {
        return palette.secondary to palette.fg
    }
    val cardBg = Color(bgArgb)
    val explicitFgArgb = WalletPassSecurity.parseColorArgb(pass.foregroundColor)
    val explicitFg = explicitFgArgb?.let(::Color)
    val fallbackFg = if (cardBg.luminance() > 0.45f) Color(0xFF0B0B0B) else Color.White
    val cardFg = if (explicitFg != null && kotlin.math.abs(explicitFg.luminance() - cardBg.luminance()) >= 0.25f) {
        explicitFg
    } else {
        fallbackFg
    }
    return cardBg to cardFg
}

@Composable
internal fun WalletPassesDeck(
    placements: ScreenPlacements<WalletSheet>,
    uiState: WalletUiState,
    palette: WalletOgPalette,
    onImportPkpassClick: () -> Unit,
    onOpenAddPass: (AddPassMode) -> Unit,
    onSelectPass: (String) -> Unit,
    onOpenBankLink: (String) -> Unit,
    onDismissPassNotice: () -> Unit,
) {
    var selectedFilter by remember { mutableStateOf<PassKind?>(null) }
    var showArchived by remember { mutableStateOf(false) }

    val filtered = remember(uiState.passes, selectedFilter) {
        if (selectedFilter == null) uiState.passes else uiState.passes.filter { it.kind == selectedFilter }
    }
    val activePasses = remember(filtered) { filtered.filter { !it.archived && it.kind != PassKind.BANK_LINK } }
    val pinnedPasses = remember(activePasses) { activePasses.filter { it.pinned } }
    val regularPasses = remember(activePasses) { activePasses.filter { !it.pinned } }
    val bankLinks = remember(filtered) { filtered.filter { !it.archived && it.kind == PassKind.BANK_LINK } }
    val archivedPasses = remember(filtered) { filtered.filter { it.archived } }

    val list = rememberLazyListState()
    LazyColumn(
        state = list,
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 4.dp,
            bottom = WalletDockClearance + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val bannerText = uiState.passErrorMessage ?: uiState.passNoticeMessage
        if (!bannerText.isNullOrBlank()) {
            val isError = uiState.passErrorMessage != null
            item(key = "passes-banner") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = palette.secondary,
                    border = if (isError) BorderStroke(1.dp, WalletErrorRed.copy(alpha = 0.55f)) else null,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = bannerText,
                            color = if (isError) WalletErrorRed else palette.fg,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismissPassNotice, modifier = Modifier.size(28.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss",
                                tint = palette.muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        item(key = "passes-actions") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onImportPkpassClick,
                    enabled = !uiState.isImportingPass,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WalletAlphaBlue,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    if (uiState.isImportingPass) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.UploadFile,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import .pkpass", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                PassSecondaryActionPill(
                    icon = Icons.Rounded.Add,
                    label = WALLET_ADD_PASS,
                    modifier = Modifier.screenPlacement(placements, WalletSheet.NONE, WALLET_ADD_PASS) { list.showsGroup("passes-actions") },
                    palette = palette,
                    onClick = { onOpenAddPass(AddPassMode.MANUAL) },
                )

                PassSecondaryActionPill(
                    icon = Icons.Rounded.AccountBalance,
                    label = "Add bank",
                    palette = palette,
                    onClick = { onOpenAddPass(AddPassMode.BANK) },
                )
            }
        }

        if (uiState.passes.isNotEmpty()) {
            item(key = "passes-filters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PassFilterChip(
                        label = "All",
                        selected = selectedFilter == null,
                        palette = palette,
                        onClick = { selectedFilter = null },
                    )
                    PassKind.entries.forEach { kind ->
                        PassFilterChip(
                            label = kind.filterLabel,
                            selected = selectedFilter == kind,
                            palette = palette,
                            onClick = { selectedFilter = kind },
                        )
                    }
                }
            }
        }

        if (uiState.passes.isEmpty()) {
            item(key = "passes-empty") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = palette.secondary,
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ConfirmationNumber,
                            contentDescription = null,
                            tint = palette.muted,
                            modifier = Modifier.size(38.dp),
                        )
                        Text(
                            text = "No passes yet",
                            color = palette.fg,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "Keep boarding passes, tickets, loyalty cards, and safe bank web links on this device. No credit card numbers are ever stored.",
                            color = palette.muted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = onImportPkpassClick,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = WalletAlphaBlue,
                                    contentColor = Color.White,
                                ),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            ) {
                                Text("Import .pkpass", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Surface(
                                onClick = { onOpenAddPass(AddPassMode.MANUAL) },
                                modifier = Modifier.screenPlacement(placements, WalletSheet.NONE, WALLET_ADD_PASS_EMPTY) { list.showsGroup("passes-empty") },
                                shape = CircleShape,
                                color = palette.bg,
                                border = BorderStroke(1.dp, palette.border),
                            ) {
                                Text(
                                    text = "Add pass",
                                    color = palette.fg,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                                )
                            }
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            item(key = "passes-filter-empty") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = palette.secondary,
                ) {
                    Text(
                        text = "No matching passes in this category.",
                        color = palette.muted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                    )
                }
            }
        }

        if (pinnedPasses.isNotEmpty()) {
            item(key = "pinned-heading") {
                PassSectionHeading("PINNED", palette)
            }
            items(pinnedPasses, key = { "pinned-${it.id}" }) { pass ->
                PassDeckCard(
                    pass = pass,
                    palette = palette,
                    onClick = { onSelectPass(pass.id) },
                )
            }
        }

        if (regularPasses.isNotEmpty()) {
            if (pinnedPasses.isNotEmpty()) {
                item(key = "regular-heading") {
                    PassSectionHeading("PASSES", palette)
                }
            }
            items(regularPasses, key = { "pass-${it.id}" }) { pass ->
                PassDeckCard(
                    pass = pass,
                    palette = palette,
                    onClick = { onSelectPass(pass.id) },
                )
            }
        }

        if (bankLinks.isNotEmpty()) {
            item(key = "bank-links-group") {
                WalletOgListGroup(heading = "Bank quick-links", palette = palette) {
                    bankLinks.forEachIndexed { idx, link ->
                        if (idx > 0) {
                            HorizontalDivider(
                                color = palette.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectPass(link.id) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AccountBalance,
                                contentDescription = null,
                                tint = palette.fg,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = link.title,
                                    color = palette.fg,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (link.subtitle.isNotBlank()) {
                                    Text(
                                        text = link.subtitle,
                                        color = palette.muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Surface(
                                onClick = { onOpenBankLink(link.bankUrl) },
                                shape = CircleShape,
                                color = palette.bg,
                                border = BorderStroke(1.dp, palette.border),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Public,
                                        contentDescription = null,
                                        tint = palette.fg,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "Open",
                                        color = palette.fg,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (archivedPasses.isNotEmpty()) {
            item(key = "archived-toggle") {
                TextButton(
                    onClick = { showArchived = !showArchived },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (showArchived) {
                            "Hide archived (${archivedPasses.size})"
                        } else {
                            "Show archived (${archivedPasses.size})"
                        },
                        color = palette.muted,
                        fontSize = 13.sp,
                    )
                }
            }
            if (showArchived) {
                items(archivedPasses, key = { "archived-${it.id}" }) { pass ->
                    PassDeckCard(
                        pass = pass,
                        palette = palette,
                        dimmed = true,
                        onClick = { onSelectPass(pass.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PassSecondaryActionPill(
    icon: ImageVector,
    label: String,
    palette: WalletOgPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = palette.secondary,
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier.height(40.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.fg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                color = palette.fg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun PassFilterChip(
    label: String,
    selected: Boolean,
    palette: WalletOgPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) palette.fg else palette.secondary,
        modifier = modifier,
        border = if (selected) null else BorderStroke(1.dp, palette.border),
    ) {
        Text(
            text = label,
            color = if (selected) palette.bg else palette.muted,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun PassSectionHeading(text: String, palette: WalletOgPalette) {
    Text(
        text = text,
        color = palette.muted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp),
    )
}

@Composable
private fun PassDeckCard(
    pass: WalletPassRecord,
    palette: WalletOgPalette,
    dimmed: Boolean = false,
    onClick: () -> Unit,
) {
    val (cardBg, cardFg) = resolvePassCardColors(pass, palette)
    val contentAlpha = if (dimmed) 0.72f else 1f
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = cardBg.copy(alpha = contentAlpha),
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = passKindIcon(pass.kind),
                        contentDescription = null,
                        tint = cardFg.copy(alpha = 0.8f),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = pass.organization.ifBlank { pass.kind.label },
                        color = cardFg.copy(alpha = 0.8f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (pass.pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "Pinned",
                            tint = cardFg.copy(alpha = 0.8f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (pass.hasBarcode) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = "Scannable code",
                            tint = cardFg.copy(alpha = 0.8f),
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = pass.title,
                    color = cardFg,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (pass.subtitle.isNotBlank()) {
                    Text(
                        text = pass.subtitle,
                        color = cardFg.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val quickFields = pass.quickFields
            if (quickFields.isNotEmpty()) {
                HorizontalDivider(
                    color = cardFg.copy(alpha = 0.16f),
                    thickness = 1.dp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    quickFields.forEach { field ->
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                        ) {
                            if (field.label.isNotBlank()) {
                                Text(
                                    text = field.label.uppercase(),
                                    color = cardFg.copy(alpha = 0.65f),
                                    fontSize = 10.sp,
                                    letterSpacing = 0.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = field.value,
                                color = cardFg,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun walletAddPassSheetContentModifier(scrollState: ScrollState): Modifier =
    Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .verticalScroll(scrollState)
        .padding(horizontal = 20.dp)
        .padding(bottom = 28.dp)

@Composable
internal fun AddPassSheetContent(
    placements: ScreenPlacements<WalletSheet>,
    initialMode: AddPassMode,
    editor: PassEditor,
    isSaving: Boolean,
    onUpdate: ((PassEditor) -> PassEditor) -> Unit,
    onClose: () -> Unit,
    isImporting: Boolean,
    errorMessage: String?,
    palette: WalletOgPalette,
    onSelectMode: (AddPassMode) -> Unit,
    onChoosePkpassFile: () -> Unit,
    onSaveManualPass: (ManualPassDraft) -> Unit,
    onSaveBankLink: (String, String, String) -> Unit,
) {
    val draft = editor.manual
    fun changeDraft(change: (ManualPassDraft) -> ManualPassDraft) =
        onUpdate { it.copy(manual = change(it.manual)) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = palette.fg,
        unfocusedTextColor = palette.fg,
        focusedBorderColor = WalletAlphaBlue,
        unfocusedBorderColor = palette.border,
        focusedLabelColor = palette.muted,
        unfocusedLabelColor = palette.muted,
        cursorColor = WalletAlphaBlue,
    )

    Column(
        modifier = walletAddPassSheetContentModifier(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Add to Passes",
                style = WalletSheetTitleStyle,
                color = palette.fg,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier.screenPlacement(placements, WalletSheet.ADD_PASS, "Close add pass"),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close add pass", tint = palette.fg)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AddPassMode.entries.forEach { mode ->
                PassFilterChip(
                    label = mode.label,
                    selected = initialMode == mode,
                    palette = palette,
                    onClick = { onSelectMode(mode) },
                )
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = palette.secondary,
                border = BorderStroke(1.dp, WalletErrorRed.copy(alpha = 0.6f)),
            ) {
                Text(
                    text = errorMessage,
                    color = WalletErrorRed,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        when (initialMode) {
            AddPassMode.IMPORT -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = palette.secondary,
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Import an open Apple Wallet .pkpass boarding pass, event ticket, loyalty card, coupon, or transit pass.",
                            color = palette.fg,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                        )
                        Text(
                            text = "Files up to 2 MB are read on this device. Issuer signatures are not verified. Only import passes you trust. NFC tap is unavailable.",
                            color = palette.muted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                        Button(
                            onClick = onChoosePkpassFile,
                            enabled = !isImporting,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = WalletAlphaBlue,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                        ) {
                            if (isImporting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.UploadFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Choose .pkpass file", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            AddPassMode.MANUAL -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PassKind.manualKinds.forEach { candidate ->
                        PassFilterChip(
                            label = candidate.label,
                            selected = draft.kind == candidate,
                            modifier = Modifier.screenPlacement(placements, WalletSheet.ADD_PASS, candidate.label),
                            palette = palette,
                            onClick = { changeDraft { it.copy(kind = candidate) } },
                        )
                    }
                }

                OutlinedTextField(
                    value = draft.title,
                    onValueChange = { value -> changeDraft { it.copy(title = value.take(WalletPassSecurity.MAX_TITLE_LENGTH)) } },
                    label = { Text("Pass title") },
                    placeholder = { Text("e.g. Blue Bottle Rewards or SFO to NRT") },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().screenPlacement(placements, WalletSheet.ADD_PASS, "Pass title"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = draft.organization,
                        onValueChange = { value -> changeDraft { it.copy(organization = value.take(WalletPassSecurity.MAX_ORG_LENGTH)) } },
                        label = { Text("Issuer") },
                        placeholder = { Text("e.g. United") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).screenPlacement(placements, WalletSheet.ADD_PASS, "Issuer"),
                    )
                    OutlinedTextField(
                        value = draft.subtitle,
                        onValueChange = { value -> changeDraft { it.copy(subtitle = value.take(WalletPassSecurity.MAX_SUBTITLE_LENGTH)) } },
                        label = { Text("Subtitle") },
                        placeholder = { Text("Gate G12 / Seat 4A") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).screenPlacement(placements, WalletSheet.ADD_PASS, "Subtitle"),
                    )
                }

                Text(
                    text = "Barcode format",
                    color = palette.muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PassBarcodeFormat.selectableFormats.forEach { format ->
                        PassFilterChip(
                            label = format.label,
                            selected = draft.barcodeFormat == format,
                            palette = palette,
                            onClick = { changeDraft { it.copy(barcodeFormat = format) } },
                        )
                    }
                }

                if (draft.barcodeFormat != PassBarcodeFormat.NONE) {
                    OutlinedTextField(
                        value = draft.barcodeValue,
                        onValueChange = { value -> changeDraft { it.copy(barcodeValue = value.take(WalletPassSecurity.MAX_BARCODE_LENGTH + 1)) } },
                        label = { Text("Barcode or member code") },
                        placeholder = { Text("Member ID, ticket code, or boarding payload") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = draft.detailLabel,
                        onValueChange = { value -> changeDraft { it.copy(detailLabel = value.take(48)) } },
                        label = { Text("Detail label") },
                        placeholder = { Text("Seat / Points") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = draft.detailValue,
                        onValueChange = { value -> changeDraft { it.copy(detailValue = value.take(80)) } },
                        label = { Text("Detail value") },
                        placeholder = { Text("14A / 2,450") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    )
                }

                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { value -> changeDraft { it.copy(notes = value.take(WalletPassSecurity.MAX_NOTES_LENGTH)) } },
                    label = { Text("Notes (optional)") },
                    maxLines = 3,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = { onSaveManualPass(draft) },
                    enabled = draft.title.isNotBlank() && !isSaving && !isImporting,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WalletAlphaBlue,
                        contentColor = Color.White,
                        disabledContainerColor = palette.secondary,
                        disabledContentColor = palette.muted,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Save pass", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            AddPassMode.BANK -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = palette.secondary,
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = palette.muted,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Bank quick-links open in Alpha Browser. Alpha Wallet never stores raw credit or debit card numbers or CVVs.",
                            color = palette.muted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }

                OutlinedTextField(
                    value = editor.bankName,
                    onValueChange = { value -> onUpdate { it.copy(bankName = value.take(WalletPassSecurity.MAX_TITLE_LENGTH)) } },
                    label = { Text("Bank name") },
                    placeholder = { Text("e.g. Mercury") },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = editor.bankUrl,
                    onValueChange = { value -> onUpdate { it.copy(bankUrl = value.take(512 + 1)) } },
                    label = { Text("HTTPS portal URL") },
                    placeholder = { Text("https://app.mercury.com") },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = { onSaveBankLink(editor.bankName, editor.bankUrl, "") },
                    enabled = editor.bankUrl.isNotBlank() && !isSaving && !isImporting,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WalletAlphaBlue,
                        contentColor = Color.White,
                        disabledContainerColor = palette.secondary,
                        disabledContentColor = palette.muted,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Save bank quick-link", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }

                WalletOgListGroup(heading = "Popular banks", palette = palette) {
                    WALLET_BANK_PRESETS.forEachIndexed { idx, preset ->
                        if (idx > 0) {
                            HorizontalDivider(
                                color = palette.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = preset.name,
                                    color = palette.fg,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = preset.host,
                                    color = palette.muted,
                                    fontSize = 12.sp,
                                )
                            }
                            Surface(
                                onClick = { onSaveBankLink(preset.name, preset.url, preset.accent) },
                                enabled = !isSaving && !isImporting,
                                shape = CircleShape,
                                color = palette.bg,
                                border = BorderStroke(1.dp, palette.border),
                            ) {
                                Text(
                                    text = "Add",
                                    color = palette.fg,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PassDetailSheetContent(
    placements: ScreenPlacements<WalletSheet>,
    pass: WalletPassRecord,
    brightnessBoosted: Boolean,
    onClose: () -> Unit,
    errorMessage: String?,
    onCoverChanged: (Any, Boolean) -> Unit,
    copyStatus: WalletCopy,
    palette: WalletOgPalette,
    onToggleBrightness: () -> Unit,
    onCopyCode: (String) -> Unit,
    onOpenBankLink: (String) -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onDeletePass: () -> Unit,
) {
    var confirmDelete by remember(pass.id) { mutableStateOf(false) }
    val (cardBg, cardFg) = resolvePassCardColors(pass, palette)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pass details", style = WalletSheetTitleStyle, color = palette.fg, modifier = Modifier.weight(1f))
            IconButton(
                onClick = onClose,
                modifier = Modifier.screenPlacement(placements, WalletSheet.PASS_DETAIL, "Close pass"),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close pass", tint = palette.fg)
            }
        }
        if (!errorMessage.isNullOrBlank()) Text(errorMessage, color = WalletErrorRed)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = cardBg,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = passKindIcon(pass.kind),
                            contentDescription = null,
                            tint = cardFg.copy(alpha = 0.8f),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = pass.organization.ifBlank { pass.kind.label },
                            color = cardFg.copy(alpha = 0.8f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (pass.pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "Pinned",
                            tint = cardFg.copy(alpha = 0.85f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = pass.title,
                    color = cardFg,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (pass.subtitle.isNotBlank()) {
                    Text(
                        text = pass.subtitle,
                        color = cardFg.copy(alpha = 0.82f),
                        fontSize = 14.sp,
                    )
                }
            }
        }

        if (pass.kind == PassKind.BANK_LINK) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = palette.secondary,
                border = BorderStroke(1.dp, palette.border),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Opens ${pass.subtitle.ifBlank { pass.bankUrl }} in Alpha Browser. Alpha Wallet never stores credit or debit card numbers.",
                        color = palette.muted,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    Button(
                        onClick = { onOpenBankLink(pass.bankUrl) },
                        enabled = !pass.archived,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WalletAlphaBlue,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Open bank portal", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else if (pass.hasBarcode) {
            val vector = remember(pass.barcodeFormat, pass.barcodeValue) {
                WalletPassBarcodes.encode(pass.barcodeFormat, pass.barcodeValue)
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = Color.White,
                border = BorderStroke(1.dp, palette.border),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (vector != null) {
                        PassBarcodeVectorCanvas(
                            vector = vector,
                            modifier = if (vector.isSquare) {
                                Modifier
                                    .size(208.dp)
                                    .aspectRatio(1f)
                            } else {
                                Modifier
                                    .fillMaxWidth()
                                    .height(104.dp)
                            },
                        )
                    } else {
                        Text(
                            text = "${pass.barcodeFormat.label} code",
                            color = Color(0xFF555555),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = pass.altText.ifBlank { pass.barcodeValue },
                            color = Color(0xFF111111),
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = if (vector == null) 18.sp else 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.6.sp,
                            ),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        val isCopied = copyStatus == WalletCopy.COPIED
                        IconButton(
                            onClick = { onCopyCode(pass.barcodeValue) },
                            modifier = Modifier.size(32.dp).semantics {
                                if (isCopied) stateDescription = "Code copied"
                            },
                        ) {
                            Icon(
                                imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = "Copy code",
                                tint = if (isCopied) WalletOkGreen else Color(0xFF444444),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (copyStatus == WalletCopy.FAILED) Text("Couldn’t copy code. Try again.", color = WalletErrorRed)

            Surface(
                onClick = onToggleBrightness,
                shape = CircleShape,
                color = if (brightnessBoosted) WalletAlphaBlue else palette.secondary,
                border = if (brightnessBoosted) null else BorderStroke(1.dp, palette.border),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BrightnessHigh,
                        contentDescription = null,
                        tint = if (brightnessBoosted) Color.White else palette.fg,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = if (brightnessBoosted) "Max brightness on" else "Boost brightness",
                        color = if (brightnessBoosted) Color.White else palette.fg,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        val faceFields = pass.faceFields
        if (faceFields.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = palette.secondary,
                border = BorderStroke(1.dp, palette.border),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    faceFields.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            pair.forEach { field ->
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (field.label.isNotBlank()) {
                                        Text(
                                            text = field.label.uppercase(),
                                            color = palette.muted,
                                            fontSize = 11.sp,
                                            letterSpacing = 0.6.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = field.value,
                                        color = palette.fg,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        if (pass.notes.isNotBlank() || pass.backFields.isNotEmpty() || pass.serialNumber.isNotBlank()) {
            WalletOgListGroup(heading = "Details", palette = palette) {
                var rowCount = 0
                if (pass.notes.isNotBlank()) {
                    PassInfoRow(label = "Notes", value = pass.notes, palette = palette)
                    rowCount += 1
                }
                pass.backFields.forEach { field ->
                    if (rowCount > 0) {
                        HorizontalDivider(
                            color = palette.border,
                            thickness = 1.dp,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    PassInfoRow(label = field.label.ifBlank { field.key }, value = field.value, palette = palette)
                    rowCount += 1
                }
                if (pass.serialNumber.isNotBlank()) {
                    if (rowCount > 0) {
                        HorizontalDivider(
                            color = palette.border,
                            thickness = 1.dp,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    PassInfoRow(label = "Serial number", value = pass.serialNumber, palette = palette)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!pass.archived) {
                PassSecondaryActionPill(
                    icon = Icons.Rounded.PushPin,
                    label = if (pass.pinned) "Unpin" else "Pin",
                    palette = palette,
                    onClick = onTogglePin,
                )
            }
            PassSecondaryActionPill(
                icon = if (pass.archived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                label = if (pass.archived) "Unarchive" else "Archive",
                palette = palette,
                onClick = onToggleArchive,
            )
            Surface(
                onClick = { confirmDelete = true },
                shape = CircleShape,
                color = palette.secondary,
                border = BorderStroke(1.dp, WalletErrorRed.copy(alpha = 0.5f)),
                modifier = Modifier.height(40.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = WalletErrorRed,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Delete",
                        color = WalletErrorRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        DisposableEffect(pass.id) {
            val token = Any()
            onCoverChanged(token, true)
            onDispose { onCoverChanged(token, false) }
        }
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { confirmDelete = false },
            containerColor = palette.sheetBg,
            titleContentColor = palette.fg,
            textContentColor = palette.muted,
            title = { Text("Delete pass?", fontWeight = FontWeight.SemiBold) },
            text = { Text("Remove ${pass.title} from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDeletePass()
                    },
                ) {
                    Text("Delete", color = WalletErrorRed, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel", color = palette.muted)
                }
            },
        )
    }
}

@Composable
private fun PassInfoRow(
    label: String,
    value: String,
    palette: WalletOgPalette,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            color = palette.muted,
            fontSize = 12.sp,
        )
        Text(
            text = value,
            color = palette.fg,
            fontSize = 14.sp,
        )
    }
}

@Composable
internal fun PassBarcodeVectorCanvas(
    vector: BarcodeVector,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        if (vector.width <= 0f || vector.height <= 0f) return@Canvas
        val scale = minOf(size.width / vector.width, size.height / vector.height)
        val drawW = vector.width * scale
        val drawH = vector.height * scale
        val offsetX = (size.width - drawW) / 2f
        val offsetY = (size.height - drawH) / 2f
        for (rect in vector.rects) {
            drawRect(
                color = Color.Black,
                topLeft = Offset(offsetX + rect.x * scale, offsetY + rect.y * scale),
                size = Size(rect.w * scale + 0.35f, rect.h * scale + 0.35f),
            )
        }
    }
}
