package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.ui.alphaSheetInsets
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.SecureFlagPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val WalletAlphaBlue = Color(0xFF0000FF)
internal val WalletOkGreen = Color(0xFF22C55E)
internal val WalletWarnAmber = Color(0xFFF59E0B)
internal val WalletErrorRed = Color(0xFFE5484D)
internal val WalletDockClearance = 104.dp

enum class WalletSectionTab(val label: String) {
    CRYPTO("Crypto"),
    PASSES("Passes & Cards"),
}

internal fun shouldShowWalletBanner(
    activeTab: WalletSectionTab,
    uiState: WalletUiState,
): Boolean = activeTab == WalletSectionTab.CRYPTO && uiState.bannerMessage != null

internal data class WalletPalette(
    val bg: Color,
    val fg: Color,
    val secondary: Color,
    val muted: Color,
    val border: Color,
    val sheetBg: Color,
)

@Composable
private fun rememberWalletPalette(): WalletPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return remember(isDark) {
        if (isDark) {
            WalletPalette(
                bg = Color(0xFF000000),
                fg = Color(0xFFFFFFFF),
                secondary = Color(0xFF161616),
                muted = Color(0xFF9A9A9A),
                border = Color(0xFF262626),
                sheetBg = Color(0xFF141414),
            )
        } else {
            WalletPalette(
                bg = Color(0xFFFFFFFF),
                fg = Color(0xFF000000),
                secondary = Color(0xFFF3F3F3),
                muted = Color(0xFF666666),
                border = Color(0xFFE5E5E5),
                sheetBg = Color(0xFFFFFFFF),
            )
        }
    }
}

internal val WalletSheetTitleStyle = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.SemiBold,
    fontSize = 19.sp,
    lineHeight = 24.sp,
    letterSpacing = (-0.2).sp,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WalletScreen(
    placements: ScreenPlacements<WalletSheet>,
    uiState: WalletUiState,
    onSelectTab: (WalletSectionTab) -> Unit,
    onRefresh: () -> Unit,
    onCreateWallet: () -> Unit,
    onSwitchWallet: (Boolean) -> Unit,
    onOpenReceive: () -> Unit,
    onSelectReceiveFamily: (WalletFamily) -> Unit,
    onCopyAddress: (String) -> Unit,
    onOpenSend: () -> Unit,
    onSelectSendHolding: (WalletHolding) -> Unit,
    onUpdateSendRecipient: (String) -> Unit,
    onUpdateSendAmount: (String) -> Unit,
    onFillMaxAmount: () -> Unit,
    onSubmitSendForReview: () -> Unit,
    onOpenTransferReview: (Long) -> Unit,
    onApproveActiveReview: () -> Unit,
    onDeclineTransferRequest: (Long) -> Unit,
    onResolveAgentApproval: (AgentApprovalItem, Boolean) -> Unit,
    onImportPkpassClick: () -> Unit,
    onOpenAddPass: (AddPassMode) -> Unit,
    onSelectAddPassMode: (AddPassMode) -> Unit,
    onUpdatePassEditor: ((PassEditor) -> PassEditor) -> Unit,
    onSaveManualPass: (ManualPassDraft) -> Unit,
    onSaveBankLink: (String, String, String) -> Unit,
    onSelectPass: (String) -> Unit,
    onTogglePassBrightness: () -> Unit,
    onCopyPassCode: (String) -> Unit,
    onOpenBankLink: (String) -> Unit,
    onTogglePinPass: (String) -> Unit,
    onToggleArchivePass: (String) -> Unit,
    onDeletePass: (String) -> Unit,
    onDismissPassNotice: () -> Unit,
    onCloseSheet: () -> Unit,
    onDismissNotice: () -> Unit,
    onCoverChanged: (Any, Boolean) -> Unit,
) {
    val palette = rememberWalletPalette()
    val activeTab = uiState.activeTab

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WalletSegmentedTabs(
                selected = activeTab,
                palette = palette,
                onSelect = onSelectTab,
                placements = placements,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onRefresh,
                enabled = activeTab == WalletSectionTab.PASSES || !uiState.isCryptoBusy,
                modifier = Modifier.size(44.dp),
            ) {
                if (activeTab == WalletSectionTab.CRYPTO && uiState.isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = palette.fg,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh wallet",
                        tint = palette.fg,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }

        val showBanner = shouldShowWalletBanner(activeTab, uiState)
        if (showBanner) {
            val isError = uiState.errorMessage != null
            val message = uiState.bannerMessage.orEmpty()
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
                shape = RoundedCornerShape(16.dp),
                color = palette.secondary,
                border = if (isError) BorderStroke(1.dp, WalletErrorRed.copy(alpha = 0.55f)) else null,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        color = if (isError) WalletErrorRed else palette.fg,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismissNotice, modifier = Modifier.size(28.dp)) {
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

        when (activeTab) {
            WalletSectionTab.PASSES -> {
                WalletPassesDeck(
                    placements = placements,
                    uiState = uiState,
                    palette = palette,
                    onImportPkpassClick = onImportPkpassClick,
                    onOpenAddPass = onOpenAddPass,
                    onSelectPass = onSelectPass,
                    onOpenBankLink = onOpenBankLink,
                    onDismissPassNotice = onDismissPassNotice,
                )
            }
            WalletSectionTab.CRYPTO -> {
                when (uiState.custody) {
                    WalletCustody.UNLINKED -> {
                        WalletEmptyState(
                            icon = Icons.Rounded.AccountBalanceWallet,
                            title = "Sign in to open your wallet",
                            subtitle = null,
                            primaryLabel = "Try again",
                            isBusy = uiState.isCryptoBusy,
                            palette = palette,
                            onPrimary = onRefresh,
                        )
                    }
                    WalletCustody.NONE -> {
                        WalletEmptyState(
                            icon = Icons.Rounded.AccountBalanceWallet,
                            title = if (uiState.canHold) "No wallet yet" else "Wallet unavailable on this phone",
                            subtitle = null,
                            primaryLabel = if (uiState.canHold) "Make wallet" else "Check again",
                            isBusy = uiState.isCryptoBusy,
                            palette = palette,
                            onPrimary = if (uiState.canHold) onCreateWallet else onRefresh,
                        )
                    }
                    WalletCustody.OFF -> {
                        WalletEmptyState(
                            icon = Icons.Rounded.AccountBalanceWallet,
                            title = "Wallet is off",
                            subtitle = null,
                            primaryLabel = "Turn on",
                            isBusy = uiState.isCryptoBusy,
                            palette = palette,
                            onPrimary = { onSwitchWallet(true) },
                        )
                    }
                    WalletCustody.READY, WalletCustody.UNAVAILABLE -> {
                        WalletReadyContent(
                            placements = placements,
                            uiState = uiState,
                            palette = palette,
                            onOpenReceive = onOpenReceive,
                            onOpenSend = onOpenSend,
                            onOpenTransferReview = onOpenTransferReview,
                            onDeclineTransferRequest = onDeclineTransferRequest,
                            onResolveAgentApproval = onResolveAgentApproval,
                            onTurnOff = { onSwitchWallet(false) },
                        )
                    }
                }
            }
        }
    }

    if (uiState.activeSheet == WalletSheet.REVIEW_TRANSFER) {
        val coverToken = remember { Any() }
        DisposableEffect(coverToken) {
            onCoverChanged(coverToken, true)
            onDispose { onCoverChanged(coverToken, false) }
        }
    }

    when (uiState.activeSheet) {
        WalletSheet.NONE -> Unit
        WalletSheet.RECEIVE -> {
            ModalBottomSheet(
                contentWindowInsets = { alphaSheetInsets() },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                onDismissRequest = onCloseSheet,
                containerColor = palette.sheetBg,
                contentColor = palette.fg,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                ReceiveSheetContent(
                    placements = placements,
                    onClose = onCloseSheet,
                    accounts = uiState.accounts,
                    activeAccount = uiState.receiveAccount,
                    copyStatus = uiState.copyStatus,
                    canCopy = uiState.canReceive,
                    palette = palette,
                    onSelectFamily = onSelectReceiveFamily,
                    onCopyAddress = onCopyAddress,
                )
            }
        }
        WalletSheet.SEND -> {
            ModalBottomSheet(
                contentWindowInsets = { alphaSheetInsets() },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                properties = ModalBottomSheetProperties(
                    securePolicy = if (uiState.requiresSecureWindow) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
                ),
                onDismissRequest = onCloseSheet,
                containerColor = palette.sheetBg,
                contentColor = palette.fg,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                SendSheetContent(
                    placements = placements,
                    onClose = onCloseSheet,
                    uiState = uiState,
                    palette = palette,
                    onSelectHolding = onSelectSendHolding,
                    onRecipientChange = onUpdateSendRecipient,
                    onAmountChange = onUpdateSendAmount,
                    onFillMax = onFillMaxAmount,
                    onSubmitForReview = onSubmitSendForReview,
                )
            }
        }
        WalletSheet.REVIEW_TRANSFER -> {
            ModalBottomSheet(
                contentWindowInsets = { alphaSheetInsets() },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
                onDismissRequest = onCloseSheet,
                containerColor = palette.sheetBg,
                contentColor = palette.fg,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                ReviewTransferSheetContent(
                    terms = uiState.activeReview,
                    isLoading = uiState.isReviewLoading,
                    isDeciding = uiState.isDeciding,
                    isBusy = uiState.isCryptoBusy,
                    biometricAvailable = uiState.biometricAvailable,
                    palette = palette,
                    onApprove = onApproveActiveReview,
                    onDecline = { id -> onDeclineTransferRequest(id) },
                )
            }
        }
        WalletSheet.ADD_PASS -> {
            ModalBottomSheet(
                contentWindowInsets = { alphaSheetInsets() },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                onDismissRequest = onCloseSheet,
                containerColor = palette.sheetBg,
                contentColor = palette.fg,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                AddPassSheetContent(
                    placements = placements,
                    initialMode = uiState.addPassMode,
                    editor = uiState.passEditor,
                    onUpdate = onUpdatePassEditor,
                    isSaving = uiState.isSavingPass,
                    onClose = onCloseSheet,
                    isImporting = uiState.isImportingPass,
                    errorMessage = uiState.passErrorMessage,
                    palette = palette,
                    onSelectMode = onSelectAddPassMode,
                    onChoosePkpassFile = onImportPkpassClick,
                    onSaveManualPass = onSaveManualPass,
                    onSaveBankLink = onSaveBankLink,
                )
            }
        }
        WalletSheet.PASS_DETAIL -> {
            val selected = uiState.selectedPass
            if (selected != null) {
                ModalBottomSheet(
                    contentWindowInsets = { alphaSheetInsets() },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    onDismissRequest = onCloseSheet,
                    containerColor = palette.sheetBg,
                    contentColor = palette.fg,
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                ) {
                    PassDetailSheetContent(
                        placements = placements,
                        pass = selected,
                        onClose = onCloseSheet,
                        onCoverChanged = onCoverChanged,
                        errorMessage = uiState.passErrorMessage,
                        brightnessBoosted = uiState.passBrightnessBoosted,
                        copyStatus = uiState.copyStatus,
                        palette = palette,
                        onToggleBrightness = onTogglePassBrightness,
                        onCopyCode = onCopyPassCode,
                        onOpenBankLink = onOpenBankLink,
                        onTogglePin = { onTogglePinPass(selected.id) },
                        onToggleArchive = { onToggleArchivePass(selected.id) },
                        onDeletePass = { onDeletePass(selected.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WalletSegmentedTabs(
    placements: ScreenPlacements<WalletSheet>,
    selected: WalletSectionTab,
    palette: WalletPalette,
    onSelect: (WalletSectionTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = palette.secondary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in WalletSectionTab.entries) {
                val active = tab == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(CircleShape)
                        .background(if (active) palette.fg else Color.Transparent)
                        .clickable { onSelect(tab) }
                        .screenPlacement(placements, WalletSheet.NONE, tab.label)
                        .semantics {
                            role = Role.Tab
                            this.selected = active
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        color = if (active) palette.bg else palette.muted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun WalletEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    primaryLabel: String?,
    isBusy: Boolean,
    palette: WalletPalette,
    onPrimary: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(bottom = WalletDockClearance)
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(bottom = 48.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.muted,
                modifier = Modifier.size(38.dp),
            )
            Text(
                text = title,
                color = palette.muted,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = palette.muted.copy(alpha = 0.85f),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                )
            }
            if (primaryLabel != null && onPrimary != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = onPrimary,
                    enabled = !isBusy,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WalletAlphaBlue,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Text(
                            text = primaryLabel,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun WalletListGroup(
    heading: String?,
    palette: WalletPalette,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!heading.isNullOrBlank()) {
            Text(
                text = heading,
                color = palette.muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.padding(start = 14.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = palette.secondary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun WalletAmount(
    amount: String,
    symbol: String,
    palette: WalletPalette,
    large: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = amount,
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.SemiBold,
                fontSize = if (large) 34.sp else 22.sp,
                lineHeight = if (large) 38.sp else 26.sp,
                letterSpacing = (-0.4).sp,
                fontFeatureSettings = "tnum",
            ),
            color = palette.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = symbol,
            fontSize = if (large) 16.sp else 14.sp,
            color = palette.muted,
            modifier = Modifier.padding(bottom = if (large) 5.dp else 2.dp),
        )
    }
}

@Composable
private fun WalletReadyContent(
    placements: ScreenPlacements<WalletSheet>,
    uiState: WalletUiState,
    palette: WalletPalette,
    onOpenReceive: () -> Unit,
    onOpenSend: () -> Unit,
    onOpenTransferReview: (Long) -> Unit,
    onDeclineTransferRequest: (Long) -> Unit,
    onResolveAgentApproval: (AgentApprovalItem, Boolean) -> Unit,
    onTurnOff: () -> Unit,
) {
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
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (uiState.custody == WalletCustody.UNAVAILABLE) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = palette.secondary,
                    border = BorderStroke(1.dp, WalletWarnAmber.copy(alpha = 0.5f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = WalletWarnAmber,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Sending is temporarily unavailable on this launch.",
                            color = palette.fg,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }

        item(key = "wallet-balance") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val primaryHolding = uiState.holdings.firstOrNull()
                val balanceNotice = uiState.balanceNotice
                if (balanceNotice != null) {
                    Text(text = balanceNotice, color = palette.muted, fontSize = 22.sp)
                } else if (primaryHolding != null) {
                    WalletAmount(
                        amount = primaryHolding.formattedAmount,
                        symbol = primaryHolding.symbol,
                        palette = palette,
                        large = true,
                    )
                } else {
                    val primarySymbol = uiState.accounts.firstOrNull()?.nativeSymbol ?: "ETH"
                    WalletAmount(
                        amount = "0",
                        symbol = primarySymbol,
                        palette = palette,
                        large = true,
                    )
                }

                if (uiState.secondaryHeroSummary.isNotBlank()) {
                    Text(
                        text = uiState.secondaryHeroSummary,
                        color = palette.muted,
                        style = TextStyle(fontSize = 13.sp, fontFeatureSettings = "tnum"),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onOpenSend,
                        enabled = uiState.canSend,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WalletAlphaBlue,
                            contentColor = Color.White,
                            disabledContainerColor = palette.secondary,
                            disabledContentColor = palette.muted,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Send", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Surface(
                        onClick = onOpenReceive,
                        enabled = uiState.canReceive,
                        shape = CircleShape,
                        color = palette.secondary,
                        modifier = Modifier
                            .weight(1f)
                            .screenPlacement(placements, WalletSheet.NONE, WALLET_RECEIVE) { list.showsGroup("wallet-balance") }
                            .height(48.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowDownward,
                                contentDescription = null,
                                tint = if (uiState.canReceive) palette.fg else palette.muted,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = WALLET_RECEIVE,
                                color = if (uiState.canReceive) palette.fg else palette.muted,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        if (uiState.pendingRequests.isNotEmpty() || uiState.pendingAgentApprovals.isNotEmpty()) {
            item {
                WalletListGroup(
                    heading = "Pending (${uiState.totalPendingApprovalsCount})",
                    palette = palette,
                ) {
                    val totalItems = uiState.pendingRequests.size + uiState.pendingAgentApprovals.size
                    var rendered = 0
                    uiState.pendingRequests.forEach { req ->
                        if (rendered > 0) {
                            HorizontalDivider(
                                color = palette.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                        PendingWalletRequestRow(
                            request = req,
                            isSpent = req.id in uiState.spentRequests,
                            isBusy = uiState.isCryptoBusy,
                            palette = palette,
                            onReview = { onOpenTransferReview(req.id) },
                            onDecline = { onDeclineTransferRequest(req.id) },
                        )
                        rendered += 1
                    }
                    uiState.pendingAgentApprovals.forEach { approval ->
                        if (rendered > 0 && rendered < totalItems) {
                            HorizontalDivider(
                                color = palette.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                        PendingAgentApprovalRow(
                            item = approval,
                            isBusy = uiState.isCryptoBusy,
                            palette = palette,
                            onApprove = { onResolveAgentApproval(approval, true) },
                            onDecline = { onResolveAgentApproval(approval, false) },
                        )
                        rendered += 1
                    }
                }
            }
        }

        item {
            WalletListGroup(heading = "Holdings", palette = palette) {
                if (uiState.accounts.isEmpty() && uiState.holdings.isEmpty()) {
                    Text(
                        text = uiState.balanceNotice ?: "Nothing held yet",
                        color = palette.muted,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    )
                } else {
                    var rowIndex = 0
                    uiState.accounts.forEach { account ->
                        val isUnread = account.family in uiState.unreadFamilies
                        val accountHoldings = uiState.holdings.filter { it.family == account.family }
                        if (isUnread) {
                            if (rowIndex > 0) {
                                HorizontalDivider(
                                    color = palette.border,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                )
                            }
                            HoldingGroupRow(
                                amount = null,
                                symbol = null,
                                fallbackTitle = account.network,
                                detail = WalletUnits.abbreviateAddress(account.address),
                                statusText = "Unread",
                                statusColor = WalletWarnAmber,
                                palette = palette,
                            )
                            rowIndex += 1
                        } else if (accountHoldings.isEmpty()) {
                            if (rowIndex > 0) {
                                HorizontalDivider(
                                    color = palette.border,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                )
                            }
                            HoldingGroupRow(
                                amount = "0",
                                symbol = account.nativeSymbol,
                                fallbackTitle = null,
                                detail = account.network,
                                statusText = if (account.connected) null else "Offline",
                                statusColor = WalletWarnAmber,
                                palette = palette,
                            )
                            rowIndex += 1
                        } else {
                            accountHoldings.forEach { holding ->
                                if (rowIndex > 0) {
                                    HorizontalDivider(
                                        color = palette.border,
                                        thickness = 1.dp,
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                    )
                                }
                                HoldingGroupRow(
                                    amount = holding.formattedAmount,
                                    symbol = holding.symbol,
                                    fallbackTitle = null,
                                    detail = account.network,
                                    statusText = null,
                                    statusColor = palette.muted,
                                    palette = palette,
                                )
                                rowIndex += 1
                            }
                        }
                    }
                }
            }
        }

        item {
            WalletListGroup(heading = "Past transfers", palette = palette) {
                val operationsNotice = uiState.operationsNotice
                if (operationsNotice != null) {
                    Text(
                        text = operationsNotice,
                        color = palette.muted,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    )
                } else {
                    uiState.operations.forEachIndexed { idx, op ->
                        if (idx > 0) {
                            HorizontalDivider(
                                color = palette.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                        TransactionGroupRow(operation = op, palette = palette)
                    }
                }
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(
                    onClick = onTurnOff,
                    enabled = !uiState.isCryptoBusy,
                ) {
                    Text(
                        text = "Turn wallet off",
                        color = palette.muted,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun PendingWalletRequestRow(
    request: WalletPendingRequest,
    isSpent: Boolean,
    isBusy: Boolean,
    palette: WalletPalette,
    onReview: () -> Unit,
    onDecline: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (request.isAgentAsked) {
                Text(text = "Asked by your agent", color = palette.muted, fontSize = 13.sp)
            }
            WalletAmount(
                amount = request.amount,
                symbol = request.symbol,
                palette = palette,
            )
            Text(
                text = "To ${WalletUnits.abbreviateAddress(request.recipient)}",
                color = palette.muted,
                style = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Button(
            onClick = onReview,
            enabled = !isBusy && !isSpent,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = WalletAlphaBlue,
                contentColor = Color.White,
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Text(if (isSpent) "Pending" else "Review", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        IconButton(
            onClick = onDecline,
            enabled = !isBusy,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Decline",
                tint = palette.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun PendingAgentApprovalRow(
    item: AgentApprovalItem,
    isBusy: Boolean,
    palette: WalletPalette,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = item.summary,
            color = palette.fg,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = onApprove,
            enabled = !isBusy,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = WalletAlphaBlue,
                contentColor = Color.White,
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Text("Approve", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        IconButton(
            onClick = onDecline,
            enabled = !isBusy,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Decline",
                tint = palette.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun HoldingGroupRow(
    amount: String?,
    symbol: String?,
    fallbackTitle: String?,
    detail: String,
    statusText: String?,
    statusColor: Color,
    palette: WalletPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (amount != null && symbol != null) {
                WalletAmount(amount = amount, symbol = symbol, palette = palette)
            } else {
                Text(
                    text = fallbackTitle.orEmpty(),
                    color = palette.fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                text = detail,
                color = palette.muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (statusText != null) {
            Text(
                text = statusText,
                color = statusColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun TransactionGroupRow(
    operation: WalletOperation,
    palette: WalletPalette,
) {
    val dateLabel = remember(operation.reservedAtMs) {
        if (operation.reservedAtMs <= 0L) "" else SimpleDateFormat("MMM d", Locale.US).format(Date(operation.reservedAtMs))
    }
    val dotColor = when (operation.fate) {
        TransferFate.CONFIRMED -> WalletOkGreen
        TransferFate.PENDING -> WalletAlphaBlue
        TransferFate.FAILED -> WalletErrorRed
        TransferFate.NOT_SENT -> palette.muted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            WalletAmount(
                amount = operation.formattedAmount,
                symbol = operation.symbol,
                palette = palette,
            )
            val detail = buildString {
                append(WalletUnits.abbreviateAddress(operation.recipient))
                if (dateLabel.isNotBlank()) {
                    append("  |  ")
                    append(dateLabel)
                }
            }
            Text(
                text = detail,
                color = palette.muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = operation.fate.label,
                color = palette.muted,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun WalletSheetHeading(
    title: String,
    sheet: WalletSheet,
    closeLabel: String,
    placements: ScreenPlacements<WalletSheet>,
    palette: WalletPalette,
    onClose: () -> Unit,
    enabled: Boolean = true,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = WalletSheetTitleStyle, color = palette.fg, modifier = Modifier.weight(1f))
        IconButton(
            enabled = enabled,
            onClick = onClose,
            modifier = Modifier.screenPlacement(placements, sheet, closeLabel),
        ) {
            Icon(Icons.Rounded.Close, contentDescription = closeLabel, tint = palette.fg)
        }
    }
}

@Composable
private fun ReceiveSheetContent(
    placements: ScreenPlacements<WalletSheet>,
    onClose: () -> Unit,
    accounts: List<WalletAccount>,
    activeAccount: WalletAccount?,
    copyStatus: WalletCopy,
    canCopy: Boolean,
    palette: WalletPalette,
    onSelectFamily: (WalletFamily) -> Unit,
    onCopyAddress: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WalletSheetHeading(WALLET_RECEIVE, WalletSheet.RECEIVE, CLOSE_RECEIVE, placements, palette, onClose)

        if (accounts.size > 1) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CircleShape,
                color = palette.secondary,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    accounts.forEach { acc ->
                        val selected = acc.family == activeAccount?.family
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clip(CircleShape)
                                .background(if (selected) palette.fg else Color.Transparent)
                                .clickable { onSelectFamily(acc.family) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = acc.network,
                                color = if (selected) palette.bg else palette.muted,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        if (activeAccount != null) {
            val qrMatrix = remember(activeAccount.address) {
                runCatching { WalletQrGenerator.encode(activeAccount.address) }.getOrNull()
            }
            if (qrMatrix != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                ) {
                    QrCodeVectorCanvas(
                        matrix = qrMatrix,
                        modifier = Modifier
                            .padding(14.dp)
                            .size(204.dp),
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = palette.secondary,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = activeAccount.network,
                        color = palette.muted,
                        fontSize = 12.sp,
                    )
                    Text(
                        text = activeAccount.address,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        ),
                        color = palette.fg,
                    )
                }
            }

            val isCopied = copyStatus == WalletCopy.COPIED
            Button(
                onClick = { onCopyAddress(activeAccount.address) },
                enabled = canCopy,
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
                    imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when (copyStatus) {
                        WalletCopy.READY -> "Copy address"
                        WalletCopy.COPIED -> "Address copied"
                        WalletCopy.FAILED -> "Couldn’t copy. Retry"
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun QrCodeVectorCanvas(
    matrix: QrMatrix,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        drawRect(color = Color.White)
        val quietModules = 2
        val total = matrix.size + quietModules * 2
        val cell = minOf(size.width, size.height) / total.toFloat()
        val offsetX = (size.width - cell * total) / 2f
        val offsetY = (size.height - cell * total) / 2f

        for (r in 0 until matrix.size) {
            for (c in 0 until matrix.size) {
                if (matrix.isDark(r, c)) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(offsetX + (c + quietModules) * cell, offsetY + (r + quietModules) * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
    }
}

internal fun Modifier.walletSendSheetContent(scrollState: ScrollState): Modifier =
    fillMaxWidth()
        .verticalScroll(scrollState)
        .navigationBarsPadding()
        .padding(horizontal = 20.dp)
        .padding(bottom = 28.dp)

@Composable
private fun SendSheetContent(
    placements: ScreenPlacements<WalletSheet>,
    onClose: () -> Unit,
    uiState: WalletUiState,
    palette: WalletPalette,
    onSelectHolding: (WalletHolding) -> Unit,
    onRecipientChange: (String) -> Unit,
    onAmountChange: (String) -> Unit,
    onFillMax: () -> Unit,
    onSubmitForReview: () -> Unit,
) {
    val sendable = uiState.sendableHoldings
    val selected = WalletStore.resolveSelectedSendHolding(uiState)
    val draft = uiState.sendDraft

    Column(
        modifier = Modifier.walletSendSheetContent(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WalletSheetHeading("Send", WalletSheet.SEND, CLOSE_TRANSFER, placements, palette, onClose, !draft.isSubmitting)

        if (draft.error != null) {
            Text(
                text = draft.error,
                color = WalletErrorRed,
                fontSize = 13.sp,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sendable.forEach { holding ->
                val isSelected = selected != null &&
                    WalletStore.holdingKey(holding) == WalletStore.holdingKey(selected)
                Surface(
                    onClick = { onSelectHolding(holding) },
                    shape = RoundedCornerShape(16.dp),
                    color = palette.secondary,
                    border = if (isSelected) BorderStroke(1.5.dp, palette.fg) else null,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WalletAmount(
                            amount = holding.formattedAmount,
                            symbol = holding.symbol,
                            palette = palette,
                        )
                        Text(
                            text = holding.family.displayName,
                            color = if (isSelected) palette.fg else palette.muted,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        val fieldColors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = palette.fg,
            unfocusedBorderColor = palette.border,
            focusedTextColor = palette.fg,
            unfocusedTextColor = palette.fg,
            focusedLabelColor = palette.fg,
            unfocusedLabelColor = palette.muted,
            cursorColor = WalletAlphaBlue,
        )

        OutlinedTextField(
            value = draft.recipient,
            onValueChange = onRecipientChange,
            label = { Text("To") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = draft.amount,
            onValueChange = onAmountChange,
            label = { Text(selected?.symbol ?: "Amount") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            trailingIcon = {
                TextButton(onClick = onFillMax) {
                    Text("Max", color = WalletAlphaBlue, fontWeight = FontWeight.SemiBold)
                }
            },
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = onSubmitForReview,
            enabled = uiState.canSend && !draft.isSubmitting && selected != null && draft.recipient.isNotBlank() && draft.amount.isNotBlank(),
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
            if (draft.isSubmitting) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
            } else {
                Text("Review", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ReviewTransferSheetContent(
    terms: WalletReviewTerms?,
    isLoading: Boolean,
    isDeciding: Boolean,
    isBusy: Boolean,
    biometricAvailable: Boolean,
    palette: WalletPalette,
    onApprove: () -> Unit,
    onDecline: (Long) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Review transfer",
            style = WalletSheetTitleStyle,
            color = palette.fg,
        )

        if (isLoading || terms == null) {
            Row(
                modifier = Modifier.padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.fg)
                Text("Opening review…", color = palette.muted, fontSize = 14.sp)
            }
            return
        }

        val expiryClock = remember(terms.expiresAtMs) {
            SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(terms.expiresAtMs))
        }

        Text(
            text = "${terms.formattedAmount} ${terms.symbol}",
            color = palette.fg,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.secondary,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ReviewTermLine("From", terms.account, palette = palette, monospace = true)
                HorizontalDivider(color = palette.border)
                ReviewTermLine("To", terms.recipient, palette = palette, monospace = true)
                if (terms.asset != "native") {
                    HorizontalDivider(color = palette.border)
                    ReviewTermLine("Token", terms.asset, palette = palette, monospace = true)
                }
                HorizontalDivider(color = palette.border)
                ReviewTermLine("Network", "${terms.network} (${terms.chainId})", palette = palette)
                HorizontalDivider(color = palette.border)
                ReviewTermLine("Max fee", "${terms.formattedMaxFee} ${terms.feeSymbol}", palette = palette)
                HorizontalDivider(color = palette.border)
                ReviewTermLine("Expires", expiryClock, palette = palette)
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Fingerprint,
                contentDescription = null,
                tint = palette.muted,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (biometricAvailable) {
                    "Confirm with your device lock to approve."
                } else {
                    "Set up a device lock to approve."
                },
                color = palette.muted,
                fontSize = 13.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                onClick = { onDecline(terms.requestId) },
                enabled = !isBusy,
                shape = CircleShape,
                color = palette.secondary,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Decline",
                        color = if (isBusy) palette.muted else palette.fg,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Button(
                onClick = onApprove,
                enabled = biometricAvailable && !isBusy,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = WalletAlphaBlue,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                if (isDeciding) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Text("Approve", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ReviewTermLine(
    label: String,
    value: String,
    palette: WalletPalette,
    monospace: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = palette.muted, fontSize = 12.sp)
        Text(
            text = value,
            style = TextStyle(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.SansSerif,
                fontSize = 14.sp,
                fontFeatureSettings = "tnum",
            ),
            color = palette.fg,
        )
    }
}
