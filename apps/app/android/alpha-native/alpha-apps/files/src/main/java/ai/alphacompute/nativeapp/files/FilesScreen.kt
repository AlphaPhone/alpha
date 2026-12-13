package ai.alphacompute.nativeapp.files

import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.AlphaSearchTriggerPill

import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

private val AlphaBlueFill = Color(0xFF0000FF)
private val AlphaBlueOnFill = Color(0xFFFFFFFF)
private val DockBottomClearance = 112.dp
private const val DOT_SEP = " \u00b7 "
private const val BREADCRUMB_CHEVRON = "\u203a"

@Immutable
internal data class FilesPalette(
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val muted: Color,
    val iconWell: Color,
    val popover: Color,
    val border: Color,
    val progressTrack: Color,
    val destructive: Color,
    val paperBackground: Color,
    val paperForeground: Color,
    val paperMuted: Color,
    val paperBorder: Color,
)

@Composable
internal fun rememberFilesPalette(): FilesPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    return remember(isDark, scheme) {
        FilesPalette(
            isDark = isDark,
            background = scheme.surfaceContainerLowest,
            foreground = scheme.onBackground,
            muted = scheme.onSurfaceVariant,
            iconWell = if (isDark) Color(0xFF1A1A1A) else Color(0xFFF3F3F3),
            popover = if (isDark) Color(0xFF121212) else Color(0xFFFFFFFF),
            border = scheme.outlineVariant,
            progressTrack = if (isDark) Color(0xFF262626) else Color(0xFFE6E6E6),
            destructive = scheme.error,
            paperBackground = Color(0xFFFFFFFF),
            paperForeground = Color(0xFF000000),
            paperMuted = Color(0xFF666666),
            paperBorder = Color(0xFFE3E3E3),
        )
    }
}

internal val LocalFilesPlacements = staticCompositionLocalOf<ScreenPlacements<FilesControlGroup>> {
    error("Missing Files placements")
}

@Composable
private fun Modifier.fileTarget(
    label: String,
    group: FilesControlGroup = FilesControlGroup.MAIN,
    current: () -> Boolean = { true },
) = screenPlacement(LocalFilesPlacements.current, group, label, current)

private data class SortFieldSpec(
    val field: FileSortField,
    val icon: ImageVector,
)

private val OgSortFields = listOf(
    SortFieldSpec(FileSortField.NAME, Icons.Rounded.Title),
    SortFieldSpec(FileSortField.DATE, Icons.Rounded.CalendarToday),
    SortFieldSpec(FileSortField.SIZE, Icons.Outlined.Storage),
)

private data class CategorySpec(
    val section: FilesSection,
    val icon: ImageVector,
)

private val OgCategories = listOf(
    CategorySpec(FilesSection.DOWNLOADS, Icons.Outlined.Download),
    CategorySpec(FilesSection.IMAGES, Icons.Outlined.Image),
    CategorySpec(FilesSection.VIDEOS, Icons.Outlined.VideoFile),
    CategorySpec(FilesSection.AUDIO, Icons.Rounded.GraphicEq),
    CategorySpec(FilesSection.DOCUMENTS, Icons.Outlined.Description),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    uiState: FilesUiState,
    previewBitmap: Bitmap?,
    thumbnailLoader: FilesThumbnailLoader? = null,
    onSelectSection: (FilesSection) -> Unit,
    onOpenAllFiles: () -> Unit,
    onBrowseStorage: (FilesUiState) -> Unit,
    onOpenFilter: () -> Unit,
    onCloseFilter: () -> Unit,
    onMenuChange: (FilesMenu?) -> Unit,
    onNavigateBreadcrumb: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectSort: (FileSortField) -> Unit,
    onToggleLayout: () -> Unit,
    onRefresh: () -> Unit,
    onClickEntry: (FileEntry) -> Unit,
    onBeginSelection: () -> Unit,
    onCancelSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onToggleSelection: (FileEntry) -> Unit,
    onShareSelection: () -> Unit,
    onSelectionAction: (FilesSelectionOperation) -> Unit,
    onCancelOperation: () -> Unit,
    onConfirmOperation: (FilesDestination?) -> Unit,
    onCreateDestination: suspend (FilesDestination, String) -> String?,
    selectionBusy: Boolean,
    trashReady: Boolean,
    onOpenInfo: (FileEntry) -> Unit,
    onCloseInfo: () -> Unit,
    onPreviewEntry: (FileEntry) -> Unit,
    onClosePreview: () -> Unit,
    onStepPdfPage: (Int) -> Unit,
    onCopyPreviewText: (String) -> Unit,
    onOpenExternal: (FileEntry) -> Unit,
    onShare: (FileEntry) -> Unit,
    onRequestRename: (FileEntry) -> Unit,
    onConfirmRename: (FileEntry, String) -> Unit,
    onDismissRename: () -> Unit,
    onRequestDelete: (FileEntry) -> Unit,
    onRequestRestore: (FileEntry) -> Unit,
    onConfirmDelete: (FileEntry) -> Unit,
    onDismissDelete: () -> Unit,
    onOpenNewFolder: () -> Unit,
    onFolderNameChange: (String) -> Unit,
    onConfirmNewFolder: (String) -> Unit,
    onDismissNewFolder: () -> Unit,
    onScanDocument: () -> Unit,
    onOpenSafPicker: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onRequestMediaPermissions: () -> Unit,
    onDismissStatus: () -> Unit,
    onMarkTrash: (Set<String>) -> Unit,
    onReviewErase: (Boolean) -> Unit,
    onFinishTrash: (List<FileEntry>?, Set<String>, Boolean) -> Unit,
) {
    val palette = rememberFilesPalette()
    val toolsMenuOpen = uiState.menu == FilesMenu.LIBRARY

    LaunchedEffect(uiState.statusMessage, uiState.undoTrashId) {
        if (uiState.statusMessage != null) {
            delay(if (uiState.undoTrashId != null) 8_000L else 2_200L)
            onDismissStatus()
        }
    }

    if (uiState.resolvingDocument) {
        Surface(color = palette.background, modifier = Modifier.fillMaxSize()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(color = AlphaBlueFill)
                TextButton(onClick = onClosePreview) { Text("Cancel") }
            }
        }
        return
    }

    val preview = uiState.previewState
    if (preview != null) {
        QuickPreviewScreen(
            palette = palette,
            previewState = preview,
            actionsMenuOpen = uiState.menu == FilesMenu.PREVIEW,
            onMenuChange = onMenuChange,
            bitmap = previewBitmap,
            onClose = onClosePreview,
            onOpenExternal = { onOpenExternal(preview.entry) },
            onShare = { onShare(preview.entry) },
            onOpenDetails = { onOpenInfo(preview.entry) },
            onRequestRename = { onRequestRename(preview.entry) },
            onRequestDelete = { onRequestDelete(preview.entry) },
            onStepPdfPage = onStepPdfPage,
            onCopyText = onCopyPreviewText,
        )
        RenderFilesDialogs(
            palette = palette,
            uiState = uiState,
            onCloseInfo = onCloseInfo,
            onPreviewEntry = onPreviewEntry,
            onOpenExternal = onOpenExternal,
            onShare = onShare,
            onRequestRename = onRequestRename,
            onConfirmRename = onConfirmRename,
            onDismissRename = onDismissRename,
            onRequestDelete = onRequestDelete,
            onRequestRestore = onRequestRestore,
            onConfirmDelete = onConfirmDelete,
            deleteReady = !selectionBusy && trashReady,
            onDismissDelete = onDismissDelete,
            onFolderNameChange = onFolderNameChange,
            onConfirmNewFolder = onConfirmNewFolder,
            onDismissNewFolder = onDismissNewFolder,
        )
        return
    }

    val marked = uiState.selection
    val needsPermissionGate = uiState.needsPermissionGate
    val atHome = uiState.atHome
    val showFilterInput = !needsPermissionGate && uiState.showsFilter
    val inTrash = !atHome && uiState.section == FilesSection.TRASH
    val headerTitle = when {
        uiState.isOpenDocumentMode -> "Select a file"
        needsPermissionGate || atHome -> "Files"
        uiState.section == FilesSection.BROWSE -> {
            if (uiState.breadcrumbs.size <= 1) FILES_ALL_LABEL else uiState.breadcrumbs.last().label
        }
        else -> uiState.section.label
    }

    Surface(
        color = palette.background,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            if (marked != null) {
                FilesSelectionHeader(
                    palette, marked, uiState.canSelectAll, onCancelSelection,
                    onSelectAll, onOpenInfo,
                )
            } else FilesTopHeader(
                palette = palette,
                title = headerTitle,
                isTopLevel = needsPermissionGate || atHome,
                showInlineSearchTrigger = atHome && !needsPermissionGate && !uiState.isOpenDocumentMode && !showFilterInput,
                showTrailingControls = !needsPermissionGate,
                isTrash = inTrash,
                onOpenSearch = onOpenFilter,
                onBack = onNavigateUp,
                onRefresh = onRefresh,
                onOpenTools = { onMenuChange(FilesMenu.LIBRARY) },
                toolsMenuContent = {
                    FilesOptionsMenu(
                        palette = palette,
                        expanded = toolsMenuOpen,
                        onDismiss = { onMenuChange(null) },
                        atTop = atHome,
                        uiState = uiState,
                        onBeginSelection = onBeginSelection,
                        onBrowseStorage = { onBrowseStorage(uiState) },
                        onScanDocument = {
                            onMenuChange(null)
                            onScanDocument()
                        },
                        onOpenDocumentPicker = {
                            onMenuChange(null)
                            onOpenSafPicker()
                        },
                        onNewFolder = {
                            onMenuChange(null)
                            onOpenNewFolder()
                        },
                        onToggleLayout = onToggleLayout,
                        onSelectSort = onSelectSort,
                        onOpenFilter = onOpenFilter,
                    )
                },
            )

            if (needsPermissionGate) {
                PermissionGateContent(
                    palette = palette,
                    onAllow = onRequestAllFilesAccess,
                    media = uiState.mediaSections,
                    onSelect = onSelectSection,
                    onMedia = onRequestMediaPermissions,
                    onOpen = onOpenSafPicker,
                )
            } else {
                if (marked == null && !atHome && uiState.section == FilesSection.BROWSE && uiState.canNavigateUp) {
                    FilesBreadcrumbTrail(
                        palette = palette,
                        breadcrumbs = uiState.breadcrumbs.mapIndexed { index, crumb ->
                            if (index == 0) crumb.copy(label = FILES_ALL_LABEL) else crumb
                        },
                        onSelectBreadcrumb = onNavigateBreadcrumb,
                    )
                }

                if (marked == null && showFilterInput) {
                    FilesFilterField(
                        palette = palette,
                        query = uiState.searchQuery,
                        onQueryChange = onSearchChange,
                        onClose = onCloseFilter,
                    )
                }

                if (atHome && marked == null) {
                    FilesHomeContent(
                        palette = palette,
                        uiState = uiState,
                        thumbnailLoader = thumbnailLoader,
                        onOpenAllFiles = onOpenAllFiles,
                        onSelectSection = onSelectSection,
                        onClickRecent = onClickEntry,
                        onHoldRecent = onToggleSelection,
                    )
                } else if (inTrash && uiState.listing == FilesListing.READY && uiState.visibleEntries.isNotEmpty()) {
                    FilesTrashContent(palette, uiState, onMarkTrash, onReviewErase, onFinishTrash, onClickEntry)
                } else {
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        FilesDirectoryContent(
                            palette = palette,
                            uiState = uiState,
                            thumbnailLoader = thumbnailLoader,
                            onClickEntry = if (marked == null) onClickEntry else onToggleSelection,
                            onHoldEntry = if (uiState.canChooseFiles) onToggleSelection else onOpenInfo,
                        )
                        if (marked != null) {
                            FilesSelectionActions(
                                uiState, marked, palette, onShareSelection, onRequestRename, onSelectionAction,
                                Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 96.dp),
                            )
                        }
                    }
                }
            }
        }
        uiState.statusMessage?.let { status ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = if (marked == null) DockBottomClearance else DockBottomClearance + 88.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Surface(
                    shape = CircleShape,
                    color = palette.iconWell,
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = status,
                            color = palette.foreground,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f, fill = false).padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                        uiState.undoTrashId?.let { mark ->
                            TextButton(onClick = { onFinishTrash(null, setOf(mark), false) }) { Text("Undo") }
                        }
                    }
                }
            }
        }
    }

    if (marked != null && uiState.selectionOperation != null) {
        val operation = uiState.selectionOperation
        if (operation == FilesSelectionOperation.DELETE) {
            FilesCardDialog(
                palette = palette,
                title = if (marked.size == 1) "Move to Trash?" else "Move ${marked.size} items to Trash?",
                confirmLabel = "Move to Trash",
                confirmEnabled = trashReady && !selectionBusy,
                destructive = true,
                onDismiss = onCancelOperation,
                onConfirm = { onConfirmOperation(null) },
            ) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 168.dp)) {
                    items(marked.toList(), key = { it.id }) { entry ->
                        Text(
                            entry.name, color = palette.foreground, fontSize = 15.sp, lineHeight = 22.sp,
                            modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                }
            }
        } else {
            FilesDestinationDialog(
                uiState, palette, operation, selectionBusy,
                onCancelOperation, onConfirmOperation, onCreateDestination,
            )
        }
    }
    RenderFilesDialogs(
        palette = palette,
        uiState = uiState,
        onCloseInfo = onCloseInfo,
        onPreviewEntry = onPreviewEntry,
        onOpenExternal = onOpenExternal,
        onShare = onShare,
        onRequestRename = onRequestRename,
        onConfirmRename = onConfirmRename,
        onDismissRename = onDismissRename,
        onRequestDelete = onRequestDelete,
        onRequestRestore = onRequestRestore,
        onConfirmDelete = onConfirmDelete,
        deleteReady = !selectionBusy && trashReady,
        onDismissDelete = onDismissDelete,
        onFolderNameChange = onFolderNameChange,
        onConfirmNewFolder = onConfirmNewFolder,
        onDismissNewFolder = onDismissNewFolder,
    )
}

@Composable
private fun FilesSelectionHeader(
    palette: FilesPalette,
    marked: Set<FileEntry>,
    canSelectAll: Boolean,
    onCancel: () -> Unit,
    onSelectAll: () -> Unit,
    onInfo: (FileEntry) -> Unit,
) {
    var showTotals by remember(marked) { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onCancel,
            modifier = Modifier.fileTarget(FILES_CANCEL_SELECTION_LABEL, FilesControlGroup.SELECTION),
        ) {
            Icon(Icons.Rounded.Close, contentDescription = FILES_CANCEL_SELECTION_LABEL, tint = palette.foreground)
        }
        Text(
            text = if (marked.isEmpty()) "Select items" else "${marked.size} selected",
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = palette.foreground,
        )
        if (canSelectAll) {
            TextButton(
                onClick = onSelectAll,
                modifier = Modifier.fileTarget(FILES_SELECT_ALL_LABEL, FilesControlGroup.SELECTION),
            ) { Text(FILES_SELECT_ALL_LABEL) }
        }
        if (marked.isNotEmpty()) {
            IconButton(onClick = {
                val entry = marked.singleOrNull()
                if (entry != null) onInfo(entry) else showTotals = !showTotals
            }) {
                Icon(Icons.Rounded.Info, contentDescription = "File details", tint = palette.foreground)
            }
        }
    }
    if (showTotals) {
        val folders = marked.count { it.isDirectory }
        val files = marked.size - folders
        val bytes = marked.sumOf { if (it.isDirectory) 0L else it.sizeBytes.coerceAtLeast(0L) }
        val facts = buildList {
            if (folders > 0) add(if (folders == 1) "1 folder" else "$folders folders")
            if (files > 0) add(if (files == 1) "1 file" else "$files files")
            if (files > 0) add(FilesOrganizer.formatSize(bytes))
        }
        Text(
            text = facts.joinToString(DOT_SEP), color = palette.muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun FilesSelectionActions(
    state: FilesUiState,
    marked: Set<FileEntry>,
    palette: FilesPalette,
    share: () -> Unit,
    rename: (FileEntry) -> Unit,
    open: (FilesSelectionOperation) -> Unit,
    modifier: Modifier,
) {
    val single = marked.singleOrNull()
    val empty = marked.isEmpty()
    val local = state.hasAllFilesAccess && marked.all { !it.path.isNullOrBlank() }
    val trash = remember(state) { FilesTrashActions.eligible(state) }
    Surface(
        modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
        color = palette.popover, border = BorderStroke(1.dp, palette.border), shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun Action(label: String, icon: ImageVector, available: Boolean, destructive: Boolean = false, perform: () -> Unit) {
                if (!empty && !available) return
                val enabled = available && !empty && state.selectionOperation == null
                val color = when {
                    !enabled -> palette.muted.copy(alpha = 0.5f)
                    destructive -> palette.destructive
                    else -> palette.foreground
                }
                Column(
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = perform)
                        .heightIn(min = 52.dp).padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                ) {
                    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
                    Text(label, color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Action("Share", Icons.Rounded.Share, marked.size <= AlphaIntentUriGrants.MAX_SHARE_URIS && marked.none { it.isDirectory }, perform = share)
            Action("Move", Icons.Outlined.Folder, local && marked.all { it.canWrite }) { open(FilesSelectionOperation.MOVE) }
            Action("Copy", Icons.Rounded.ContentCopy, local) { open(FilesSelectionOperation.COPY) }
            if (single?.canWrite == true) {
                Action("Rename", Icons.Rounded.DriveFileRenameOutline, true) { rename(single) }
            }
            Action("Delete", Icons.Rounded.DeleteOutline, trash, destructive = true) { open(FilesSelectionOperation.DELETE) }
        }
    }
}

@Composable
private fun FilesDestinationDialog(
    state: FilesUiState,
    palette: FilesPalette,
    operation: FilesSelectionOperation,
    busy: Boolean,
    cancel: () -> Unit,
    confirm: (FilesDestination) -> Unit,
    create: suspend (FilesDestination, String) -> String?,
) {
    val move = operation == FilesSelectionOperation.MOVE
    val scope = rememberCoroutineScope()
    var path by remember(state.rootPath, state.selection, operation) { mutableStateOf(state.rootPath) }
    var loaded by remember(path) { mutableStateOf<FilesDestination?>(null) }
    val destination = loaded
    val folders = destination?.folders
    var error by remember(path) { mutableStateOf<String?>(null) }
    var name by remember(path) { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    val active = !busy && !creating
    val parent = FilesOrganizer.parentPath(state.rootPath, path)
    LaunchedEffect(path) {
        try {
            loaded = FilesTransfer.folders(state.rootPath, path)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Can't open this folder"
        }
    }
    val candidate = name
    val accepted = candidate?.trim()?.let { FilesOrganizer.validateFileName(it) == null } ?: false
    val anotherFolder = state.selection.orEmpty().none { it.path?.substringBeforeLast('/') == path }
    FilesCardDialog(
        palette = palette,
        title = when {
            candidate != null -> "New folder"
            move -> "Move to"
            else -> "Copy to"
        },
        confirmLabel = when {
            candidate != null -> "Create"
            move -> "Move"
            else -> "Copy"
        },
        confirmEnabled = active && folders != null && if (candidate == null) anotherFolder else accepted,
        onDismiss = {
            if (active) {
                if (name != null) { name = null; error = null } else cancel()
            }
        },
        onConfirm = {
            if (active && !creating && destination != null && destination === loaded && path == destination.path && name == candidate) {
                if (candidate == null && anotherFolder) confirm(destination)
                else if (candidate != null && accepted) {
                    creating = true
                    scope.launch {
                        try {
                            val folder = create(destination, candidate.trim())
                            if (folder == null) error = "Couldn't create the folder" else path = folder
                        } finally {
                            creating = false
                        }
                    }
                }
            }
        },
    ) {
        Column {
            if (candidate != null) {
                OutlinedTextField(
                    value = candidate, onValueChange = { name = it; error = null }, enabled = active,
                    singleLine = true, label = { Text("Folder name") }, modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (parent != null) {
                        IconButton(enabled = active, onClick = { path = parent }) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = FILES_UP_FOLDER_LABEL, tint = palette.foreground)
                        }
                    }
                    Text(
                        if (parent == null) FILES_ALL_LABEL else path.substringAfterLast('/'),
                        Modifier.weight(1f), color = palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(enabled = active && folders != null, onClick = { name = "" }) {
                        Icon(Icons.Rounded.Add, contentDescription = FILES_NEW_FOLDER_LABEL, tint = palette.foreground)
                    }
                }
                if (folders == null && error == null || busy) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                        items(folders.orEmpty(), key = { it.id }) { child ->
                            val childPath = child.path
                            val choose = active && childPath != null && state.selection.orEmpty().none { it.path == childPath }
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable(enabled = choose) { if (!creating && childPath != null) path = childPath }
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val tint = if (choose) palette.foreground else palette.muted
                                Icon(Icons.Outlined.Folder, contentDescription = null, tint = tint)
                                Text(child.name, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            error?.let { Text(it, color = palette.destructive, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun FilesTopHeader(
    palette: FilesPalette,
    title: String,
    isTopLevel: Boolean,
    showInlineSearchTrigger: Boolean,
    showTrailingControls: Boolean,
    isTrash: Boolean,
    onOpenSearch: () -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenTools: () -> Unit,
    toolsMenuContent: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp)
            .defaultMinSize(minHeight = 48.dp)
            .padding(
                start = when {
                    showInlineSearchTrigger -> 16.dp
                    isTopLevel -> 20.dp
                    else -> 4.dp
                },
                end = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (showInlineSearchTrigger) 6.dp else 0.dp),
    ) {
        if (!isTopLevel) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.fileTarget(FILES_UP_FOLDER_LABEL).size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronLeft,
                    contentDescription = FILES_UP_FOLDER_LABEL,
                    tint = palette.foreground,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        if (showInlineSearchTrigger) {
            AlphaSearchTriggerPill(
                placeholder = FILES_SEARCH_LABEL,
                containerColor = palette.iconWell,
                contentColor = palette.muted,
                onClick = onOpenSearch,
                modifier = Modifier.fileTarget(FILES_SEARCH_LABEL).weight(1f),
            )
        } else {
            Text(
                text = title,
                color = palette.foreground,
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.SemiBold,
                fontSize = 19.sp,
                lineHeight = 24.sp,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (isTopLevel) 0.dp else 4.dp),
            )
        }

        if (showTrailingControls) {
            if (isTrash) {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.fileTarget(FILES_REFRESH_LABEL).size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = FILES_REFRESH_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(22.dp),
                    )
                }
            } else {
                Box {
                    IconButton(
                        onClick = onOpenTools,
                        modifier = Modifier.fileTarget(if (isTopLevel) FILES_TOOLS_LABEL else FILES_OPTIONS_LABEL).size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = if (isTopLevel) FILES_TOOLS_LABEL else FILES_OPTIONS_LABEL,
                            tint = palette.foreground,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    toolsMenuContent()
                }
            }
        }
    }
}

@Composable
private fun FilesOptionsMenu(
    palette: FilesPalette,
    expanded: Boolean,
    onDismiss: () -> Unit,
    atTop: Boolean,
    uiState: FilesUiState,
    onBeginSelection: () -> Unit,
    onBrowseStorage: () -> Unit,
    onScanDocument: () -> Unit,
    onOpenDocumentPicker: () -> Unit,
    onNewFolder: () -> Unit,
    onToggleLayout: () -> Unit,
    onSelectSort: (FileSortField) -> Unit,
    onOpenFilter: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = palette.popover,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, palette.border),
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
        modifier = Modifier.width(216.dp),
    ) {
        if (uiState.canStartSelection) {
            FilesMenuActionRow(
                palette = palette, label = FILES_SELECT_LABEL,
                icon = if (atTop) null else Icons.Rounded.Check, onClick = onBeginSelection,
            )
        }
        if (atTop) {
            if (!uiState.isOpenDocumentMode) {
                FilesMenuActionRow(
                    palette = palette,
                    label = FILES_SCAN_DOCUMENT_LABEL,
                    icon = null,
                    onClick = onScanDocument,
                )
            }
            FilesMenuActionRow(
                palette = palette,
                label = "Open a file",
                icon = null,
                onClick = onOpenDocumentPicker,
            )
            if (uiState.hasAllFilesAccess) {
                FilesMenuActionRow(
                    palette = palette,
                    label = FILES_NEW_FOLDER_LABEL,
                    icon = null,
                    onClick = onNewFolder,
                )
            }
            FilesMenuActionRow(
                palette = palette,
                label = FILES_FILTER_LABEL,
                icon = null,
                onClick = onOpenFilter,
            )
        } else {
            if (uiState.canBrowseStorage) {
                FilesMenuActionRow(
                    palette = palette,
                    label = FILES_BROWSE_STORAGE_LABEL,
                    icon = Icons.Outlined.Storage,
                    onClick = onBrowseStorage,
                )
            }
            if (uiState.section == FilesSection.BROWSE && uiState.hasAllFilesAccess) {
                FilesMenuActionRow(
                    palette = palette,
                    label = FILES_NEW_FOLDER_LABEL,
                    icon = Icons.Rounded.Add,
                    onClick = onNewFolder,
                )
            }
            val isGrid = uiState.layoutMode == FilesLayoutMode.GRID
            FilesMenuActionRow(
                palette = palette,
                label = if (isGrid) FILES_LIST_LABEL else FILES_GRID_LABEL,
                icon = if (isGrid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                onClick = onToggleLayout,
            )
            HorizontalDivider(
                color = palette.border,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            OgSortFields.forEach { spec ->
                val selected = uiState.sortField == spec.field
                DropdownMenuItem(
                    onClick = { onSelectSort(spec.field) },
                    modifier = Modifier.fileTarget(spec.field.label, FilesControlGroup.LIBRARY_MENU),
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = spec.icon,
                                contentDescription = null,
                                tint = palette.foreground,
                                modifier = Modifier.size(19.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = spec.field.label,
                                color = palette.foreground,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(AlphaBlueFill),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (uiState.sortDirection == SortDirection.ASC) {
                                            Icons.Rounded.ArrowUpward
                                        } else {
                                            Icons.Rounded.ArrowDownward
                                        },
                                        contentDescription = if (uiState.sortDirection == SortDirection.ASC) {
                                            "Ascending"
                                        } else {
                                            "Descending"
                                        },
                                        tint = AlphaBlueOnFill,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                )
            }
            HorizontalDivider(
                color = palette.border,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            FilesMenuActionRow(
                palette = palette,
                label = FILES_FILTER_LABEL,
                icon = Icons.Rounded.Search,
                onClick = onOpenFilter,
            )
        }
    }
}

@Composable
private fun FilesMenuActionRow(
    group: FilesControlGroup = FilesControlGroup.LIBRARY_MENU,
    palette: FilesPalette,
    label: String,
    icon: ImageVector?,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (destructive) palette.destructive else palette.foreground
    DropdownMenuItem(
        onClick = onClick,
        modifier = Modifier.fileTarget(label, group),
        leadingIcon = if (icon != null) {
            {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            null
        },
        text = {
            Text(
                text = label,
                color = tint,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
            )
        },
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
    )
}

@Composable
private fun PermissionGateContent(
    palette: FilesPalette,
    onAllow: () -> Unit,
    media: Set<FilesSection>,
    onSelect: (FilesSection) -> Unit,
    onMedia: () -> Unit,
    onOpen: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 96.dp, bottom = DockBottomClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FolderLockIcon(
            tint = palette.muted,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Choose what Files can open",
            color = palette.muted,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(18.dp))
        for (section in media) {
            TextButton(onClick = { onSelect(section) }) { Text(section.label) }
        }
        TextButton(onClick = onOpen) { Text(FILES_OPEN_SAF_LABEL) }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            TextButton(onClick = onMedia) { Text("Choose media access") }
        }
        Button(
            onClick = onAllow,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = AlphaBlueFill,
                contentColor = AlphaBlueOnFill,
            ),
            contentPadding = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
            modifier = Modifier.height(48.dp),
        ) {
            Text(
                text = "Allow all files access",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun FolderLockIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sx = w / 24f
        val sy = h / 24f
        val stroke = Stroke(
            width = 1.9f * sx,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        val folderPath = Path().apply {
            moveTo(10f * sx, 20f * sy)
            lineTo(4f * sx, 20f * sy)
            cubicTo(2.9f * sx, 20f * sy, 2f * sx, 19.1f * sy, 2f * sx, 18f * sy)
            lineTo(2f * sx, 6f * sy)
            cubicTo(2f * sx, 4.9f * sy, 2.9f * sx, 4f * sy, 4f * sx, 4f * sy)
            lineTo(7.9f * sx, 4f * sy)
            cubicTo(8.57f * sx, 4f * sy, 9.2f * sx, 4.33f * sy, 9.57f * sx, 4.89f * sy)
            lineTo(10.43f * sx, 6.11f * sy)
            cubicTo(10.8f * sx, 6.67f * sy, 11.43f * sx, 7f * sy, 12.1f * sx, 7f * sy)
            lineTo(20f * sx, 7f * sy)
            cubicTo(21.1f * sx, 7f * sy, 22f * sx, 7.9f * sy, 22f * sx, 9f * sy)
            lineTo(22f * sx, 11.5f * sy)
        }
        drawPath(path = folderPath, color = tint, style = stroke)

        drawRoundRect(
            color = tint,
            topLeft = Offset(14f * sx, 16f * sy),
            size = Size(8f * sx, 5f * sy),
            cornerRadius = CornerRadius(1.2f * sx, 1.2f * sy),
            style = stroke,
        )

        val shacklePath = Path().apply {
            moveTo(16f * sx, 16f * sy)
            lineTo(16f * sx, 14f * sy)
            cubicTo(16f * sx, 12.9f * sy, 16.9f * sx, 12f * sy, 18f * sx, 12f * sy)
            cubicTo(19.1f * sx, 12f * sy, 20f * sx, 12.9f * sy, 20f * sx, 14f * sy)
            lineTo(20f * sx, 16f * sy)
        }
        drawPath(path = shacklePath, color = tint, style = stroke)
    }
}

@Composable
private fun FilesHomeContent(
    palette: FilesPalette,
    uiState: FilesUiState,
    thumbnailLoader: FilesThumbnailLoader?,
    onOpenAllFiles: () -> Unit,
    onSelectSection: (FilesSection) -> Unit,
    onClickRecent: (FileEntry) -> Unit,
    onHoldRecent: (FileEntry) -> Unit,
) {
    val list = rememberLazyListState()
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = DockBottomClearance),
    ) {
        item(key = "place:all-files") {
            FilesPlaceRow(
                palette = palette,
                name = FILES_ALL_LABEL,
                current = { list.showsItem("place:all-files") },
                detail = uiState.storageSummary?.let(FilesOrganizer::formatFreeSpace),
                progressFraction = uiState.storageSummary?.usedFraction,
                icon = Icons.Outlined.Folder,
                count = null,
                onClick = onOpenAllFiles,
            )
        }

        items(OgCategories, key = { "cat:${it.section.wireId}" }) { category ->
            val count = uiState.categoryCounts[category.section]
            FilesPlaceRow(
                palette = palette,
                name = category.section.label,
                current = { list.showsItem("cat:${category.section.wireId}") },
                icon = category.icon,
                count = count?.toString(),
                onClick = { onSelectSection(category.section) },
            )
        }

        item(key = "place:trash") {
            FilesPlaceRow(
                palette = palette,
                name = FilesSection.TRASH.label,
                current = { list.showsItem("place:trash") },
                icon = Icons.Outlined.Delete,
                count = uiState.trashCount.takeIf { it > 0 }?.toString(),
                onClick = { onSelectSection(FilesSection.TRASH) },
            )
        }

        if (uiState.recentFiles.isNotEmpty()) {
            item(key = "heading:recent") {
                FilesSectionHeading(palette = palette, text = "Recent")
            }
            items(uiState.recentFiles, key = { "recent:${it.id}" }) { entry ->
                FilesItemRow(
                    palette = palette,
                    entry = entry,
                    thumbnailLoader = thumbnailLoader,
                    placeProportions = true,
                    onClick = { onClickRecent(entry) },
                    marked = null,
                    onHold = { onHoldRecent(entry) },
                )
            }
        }
    }
}

@Composable
private fun FilesSectionHeading(
    palette: FilesPalette,
    text: String,
) {
    Text(
        text = text,
        color = palette.muted,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun FilesPlaceRow(
    palette: FilesPalette,
    name: String,
    current: () -> Boolean,
    icon: ImageVector,
    detail: String? = null,
    progressFraction: Float? = null,
    count: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fileTarget(name, current = current)
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .defaultMinSize(minHeight = 60.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.iconWell),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.foreground,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = palette.foreground,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 20.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = detail,
                    color = palette.muted,
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (progressFraction != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(palette.progressTrack),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressFraction.coerceIn(0f, 1f))
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(AlphaBlueFill),
                    )
                }
            }
        }

        if (count != null) {
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = count,
                color = palette.muted,
                fontSize = 14.sp,
                lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun FilesBreadcrumbTrail(
    palette: FilesPalette,
    breadcrumbs: List<BreadcrumbItem>,
    onSelectBreadcrumb: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 2.dp)
            .padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        breadcrumbs.forEachIndexed { index, crumb ->
            val isLast = index == breadcrumbs.lastIndex
            if (isLast) {
                Text(
                    text = crumb.label,
                    color = palette.foreground,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                Text(
                    text = crumb.label,
                    color = palette.muted,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectBreadcrumb(crumb.path) }
                        .padding(horizontal = 2.dp, vertical = 6.dp),
                )
                Text(
                    text = " $BREADCRUMB_CHEVRON ",
                    color = palette.muted,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun FilesFilterField(
    palette: FilesPalette,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.iconWell)
                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = palette.muted,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = FILES_SEARCH_LABEL,
                        color = palette.muted,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.foreground,
                        fontSize = 15.sp,
                    ),
                    cursorBrush = SolidColor(palette.foreground),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {}),
                    modifier = Modifier.fileTarget(FILES_SEARCH_LABEL).fillMaxWidth()
                        .semantics { contentDescription = FILES_SEARCH_LABEL },
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.fileTarget(FILES_CLEAR_FILTER_LABEL).size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = FILES_CLEAR_FILTER_LABEL,
                        tint = palette.muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.fileTarget(FILES_CLOSE_FILTER_LABEL).size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = FILES_CLOSE_FILTER_LABEL,
                tint = palette.muted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// spec/app/files/trash.md, "Story: See what is in the Trash"
// spec/app/files/trash.md, "Story: Bring something back"
// spec/app/files/trash.md, "Story: Erase for good"
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesTrashContent(
    palette: FilesPalette,
    state: FilesUiState,
    mark: (Set<String>) -> Unit,
    review: (Boolean) -> Unit,
    finish: (List<FileEntry>?, Set<String>, Boolean) -> Unit,
    openAndroidItem: (FileEntry) -> Unit,
) {
    val (rows, androidRows) = state.visibleEntries.partition { it.trashOrigin != null }
    val visible = rows.mapTo(mutableSetOf()) { it.id }
    val selected = state.trashMarked.intersect(visible)
    val now = remember(state.entries) { System.currentTimeMillis() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = DockBottomClearance),
    ) {
        if (rows.isNotEmpty()) item {
            Text("Items stay in Files Trash for 30 days.", color = palette.muted, fontSize = 15.sp)
            FlowRow {
                TextButton(onClick = { mark(if (selected == visible) emptySet() else visible) }) {
                    Text(if (selected == visible) "Clear selection" else "Select all")
                }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = { finish(state.entries, selected, false) }) {
                        Text("Restore (${selected.size})")
                    }
                    TextButton(onClick = { review(true) }) {
                        Text("Erase (${selected.size})", color = palette.destructive)
                    }
                }
            }
        }
        items(rows, key = { it.id }) { row ->
            val checked = row.id in selected
            val days = 30 - ((now - row.lastModifiedMs).coerceAtLeast(0L) / DAY_MS).coerceAtMost(30L)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = checked,
                    role = Role.Checkbox,
                    onValueChange = { mark(if (it) selected + row.id else selected - row.id) },
                ).padding(vertical = 10.dp),
            ) {
                Checkbox(checked = checked, onCheckedChange = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(row.name, color = palette.foreground, fontWeight = FontWeight.Medium)
                    Text(row.trashOrigin.orEmpty(), color = palette.muted, fontSize = 13.sp)
                    Text(if (days == 1L) "1 day left" else "$days days left", color = palette.muted, fontSize = 13.sp)
                }
            }
        }
        if (androidRows.isNotEmpty()) item {
            Text("Android Trash", color = palette.muted, fontSize = 15.sp)
        }
        items(androidRows, key = { it.id }) { entry ->
            TextButton(
                onClick = { openAndroidItem(entry) },
                enabled = selected.isEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(entry.name, color = palette.foreground) }
        }
    }
    if (state.reviewingErase) {
        FilesCardDialog(
            palette = palette,
            title = "Erase permanently?",
            message = "This cannot be undone.\n\n" + state.entries.filter { it.id in state.trashMarked }
                .joinToString("\n") { "${it.trashOrigin}/${it.name}" },
            confirmLabel = "Erase",
            destructive = true,
            onDismiss = { review(false) },
            onConfirm = { finish(state.entries, state.trashMarked, true) },
        )
    }
}

@Composable
private fun FilesDirectoryContent(
    palette: FilesPalette,
    uiState: FilesUiState,
    thumbnailLoader: FilesThumbnailLoader?,
    onClickEntry: (FileEntry) -> Unit,
    onHoldEntry: (FileEntry) -> Unit,
) {
    val entries = uiState.selectionEntries
    val bottom = if (uiState.selection == null) DockBottomClearance else DockBottomClearance + 88.dp
    when {
        uiState.isLoading && (uiState.entries.isEmpty() || uiState.section == FilesSection.BROWSE || uiState.section == FilesSection.TRASH) -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottom),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = AlphaBlueFill,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        entries.isEmpty() -> {
            FilesEmptyState(
                palette = palette,
                section = uiState.section,
                hasSearch = uiState.searchQuery.isNotBlank(),
                unavailable = uiState.listing == FilesListing.UNAVAILABLE,
            )
        }
        uiState.layoutMode == FilesLayoutMode.GRID -> {
            val grid = rememberLazyGridState()
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 6.dp,
                    bottom = bottom,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    FilesGridTile(
                        palette = palette,
                        entry = entry,
                        modifier = entry.folderLabel(index)?.let { label ->
                            Modifier.fileTarget(label) { grid.showsItem(entry.id, index) }
                        } ?: Modifier,
                        thumbnailLoader = thumbnailLoader,
                        onClick = { onClickEntry(entry) },
                        marked = uiState.selection?.contains(entry),
                        onLongClick = { onHoldEntry(entry) },
                    )
                }
            }
        }
        else -> {
            val list = rememberLazyListState()
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = bottom),
            ) {
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    FilesItemRow(
                        palette = palette,
                        entry = entry,
                        modifier = entry.folderLabel(index)?.let { label ->
                            Modifier.fileTarget(label) { list.showsItem(entry.id, index) }
                        } ?: Modifier,
                        thumbnailLoader = thumbnailLoader,
                        placeProportions = false,
                        onClick = { onClickEntry(entry) },
                        marked = uiState.selection?.contains(entry),
                        onHold = { onHoldEntry(entry) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilesEntryThumbnail(
    palette: FilesPalette,
    entry: FileEntry,
    thumbnailLoader: FilesThumbnailLoader?,
    targetPx: Int,
    fallbackIconSize: Dp,
    showBadges: Boolean,
    modifier: Modifier = Modifier,
) {
    val supportsThumb = thumbnailLoader != null && FilesThumbnailPolicy.supportsThumbnail(entry)
    val thumbKey = remember(entry.id, entry.lastModifiedMs, entry.sizeBytes, targetPx) {
        FilesThumbnailPolicy.cacheKey(entry, targetPx)
    }
    var loadedBitmap by remember(thumbKey, thumbnailLoader) {
        mutableStateOf(if (supportsThumb) thumbnailLoader?.peek(entry, targetPx) else null)
    }
    LaunchedEffect(thumbKey, thumbnailLoader) {
        if (supportsThumb && loadedBitmap == null) {
            loadedBitmap = thumbnailLoader?.load(entry, targetPx)
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (loadedBitmap != null && entry.kind == FileKind.PDF) palette.paperBackground else palette.iconWell)
            .border(
                width = if (loadedBitmap != null) 0.5.dp else 0.dp,
                color = if (loadedBitmap != null) palette.border.copy(alpha = 0.6f) else Color.Transparent,
                shape = RoundedCornerShape(12.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = loadedBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = entry.name,
                contentScale = if (entry.kind == FileKind.PDF) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (entry.kind == FileKind.VIDEO) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(if (showBadges) 6.dp else 3.dp)
                        .size(if (showBadges) 22.dp else 16.dp)
                        .clip(CircleShape)
                        .background(Color(0xB8000000)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Video",
                        tint = Color.White,
                        modifier = Modifier.size(if (showBadges) 14.dp else 11.dp),
                    )
                }
            } else if (entry.kind == FileKind.PDF && showBadges) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC0B0B0B))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "PDF",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        } else {
            Icon(
                imageVector = fileKindIcon(entry.kind),
                contentDescription = entry.kind.label,
                tint = palette.foreground,
                modifier = Modifier.size(fallbackIconSize),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilesItemRow(
    palette: FilesPalette,
    entry: FileEntry,
    thumbnailLoader: FilesThumbnailLoader?,
    modifier: Modifier = Modifier,
    placeProportions: Boolean,
    onClick: () -> Unit,
    marked: Boolean?,
    onHold: () -> Unit,
) {
    val meta = if (entry.isDirectory) {
        entry.childCount?.let { count ->
            if (count == 1) "1 item" else "$count items"
        } ?: "Folder"
    } else {
        "${FilesOrganizer.formatSize(entry.sizeBytes)}$DOT_SEP${FilesOrganizer.formatDate(entry.lastModifiedMs)}"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .semantics { if (marked != null) selected = marked }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onHold,
            )
            .defaultMinSize(minHeight = 60.dp)
            .padding(
                start = 10.dp,
                end = 12.dp,
                top = if (placeProportions) 8.dp else 10.dp,
                bottom = if (placeProportions) 8.dp else 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilesEntryThumbnail(
            palette = palette,
            entry = entry,
            thumbnailLoader = thumbnailLoader,
            targetPx = FilesThumbnailPolicy.LIST_THUMBNAIL_PX,
            fallbackIconSize = 20.dp,
            showBadges = false,
            modifier = Modifier.size(44.dp),
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                color = palette.foreground,
                fontSize = if (placeProportions) 16.sp else 15.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 19.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = meta,
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (marked != null) SelectionMark(marked, palette)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilesGridTile(
    palette: FilesPalette,
    entry: FileEntry,
    thumbnailLoader: FilesThumbnailLoader?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    marked: Boolean?,
    onLongClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .semantics { if (marked != null) selected = marked }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(4.dp),
    ) {
        Box {
            FilesEntryThumbnail(
                palette = palette,
                entry = entry,
                thumbnailLoader = thumbnailLoader,
                targetPx = FilesThumbnailPolicy.GRID_THUMBNAIL_PX,
                fallbackIconSize = 28.dp,
                showBadges = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            )
            if (marked != null) {
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { SelectionMark(marked, palette) }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = entry.name,
            color = palette.foreground,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

@Composable
private fun SelectionMark(marked: Boolean, palette: FilesPalette) {
    Box(
        modifier = Modifier.size(22.dp).clip(CircleShape)
            .background(if (marked) AlphaBlueFill else palette.background)
            .border(1.dp, if (marked) AlphaBlueFill else palette.muted, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (marked) Icon(Icons.Rounded.Check, contentDescription = null, tint = AlphaBlueOnFill, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun FilesEmptyState(
    palette: FilesPalette,
    section: FilesSection,
    hasSearch: Boolean,
    unavailable: Boolean,
) {
    val icon = when {
        hasSearch -> Icons.Rounded.Search
        section == FilesSection.TRASH -> Icons.Outlined.Delete
        section == FilesSection.DOWNLOADS -> Icons.Outlined.Download
        section == FilesSection.IMAGES -> Icons.Outlined.Image
        section == FilesSection.VIDEOS -> Icons.Outlined.VideoFile
        section == FilesSection.AUDIO -> Icons.Rounded.GraphicEq
        section == FilesSection.DOCUMENTS -> Icons.Outlined.Description
        else -> Icons.Outlined.Folder
    }
    val label = when {
        unavailable -> "Couldn’t read this location. Use Refresh to try again."
        hasSearch -> "No matches"
        section == FilesSection.TRASH -> "Trash is empty"
        section == FilesSection.BROWSE -> "Empty folder"
        else -> "No ${section.label.lowercase()}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp)
            .padding(top = 96.dp, bottom = DockBottomClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.muted,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = label,
            color = palette.muted,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RenderFilesDialogs(
    palette: FilesPalette,
    uiState: FilesUiState,
    onCloseInfo: () -> Unit,
    onPreviewEntry: (FileEntry) -> Unit,
    onOpenExternal: (FileEntry) -> Unit,
    onShare: (FileEntry) -> Unit,
    onRequestRename: (FileEntry) -> Unit,
    onConfirmRename: (FileEntry, String) -> Unit,
    onDismissRename: () -> Unit,
    onRequestDelete: (FileEntry) -> Unit,
    onRequestRestore: (FileEntry) -> Unit,
    onConfirmDelete: (FileEntry) -> Unit,
    deleteReady: Boolean,
    onDismissDelete: () -> Unit,
    onFolderNameChange: (String) -> Unit,
    onConfirmNewFolder: (String) -> Unit,
    onDismissNewFolder: () -> Unit,
) {
    uiState.selectedInfoEntry?.let { infoEntry ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onCloseInfo,
            sheetState = sheetState,
            containerColor = palette.popover,
            contentColor = palette.foreground,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            FileInfoSheetContent(
                palette = palette,
                entry = infoEntry,
                rootPath = uiState.rootPath,
                isAlreadyPreviewing = uiState.previewState?.entry?.id == infoEntry.id,
                onPreview = { onPreviewEntry(infoEntry) },
                onOpenExternal = { onOpenExternal(infoEntry) },
                onShare = { onShare(infoEntry) },
                onRename = { onRequestRename(infoEntry) },
                inTrash = uiState.section == FilesSection.TRASH && !uiState.atHome,
                onRestore = { onRequestRestore(infoEntry) },
                onDelete = { onRequestDelete(infoEntry) },
                onClose = onCloseInfo,
            )
        }
    }

    uiState.renameTarget?.let { target ->
        RenameEntryDialog(
            palette = palette,
            entry = target,
            onConfirm = { newName -> onConfirmRename(target, newName) },
            onDismiss = onDismissRename,
        )
    }

    uiState.deleteTarget?.let { target ->
        DeleteEntryDialog(
            palette = palette,
            entry = target,
            action = uiState.trashAction,
            ready = deleteReady,
            onConfirm = { onConfirmDelete(target) },
            onDismiss = onDismissDelete,
        )
    }

    uiState.newFolderDraft?.let { draft ->
        NewFolderDialog(
            palette = palette,
            draft = draft,
            onNameChange = onFolderNameChange,
            onConfirm = onConfirmNewFolder,
            onDismiss = onDismissNewFolder,
        )
    }
}

@Composable
private fun FileInfoSheetContent(
    palette: FilesPalette,
    entry: FileEntry,
    rootPath: String,
    isAlreadyPreviewing: Boolean,
    onPreview: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    inTrash: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    val friendlyLocation = remember(entry.path, entry.uriString, rootPath) {
        formatFriendlyLocation(entry = entry, rootPath = rootPath)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(bottom = DockBottomClearance),
    ) {
        Text(
            text = entry.name,
            color = palette.foreground,
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            lineHeight = 25.sp,
            letterSpacing = (-0.2).sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(modifier = Modifier.height(16.dp))

        DetailFactRow(palette = palette, label = "Type", value = entry.kind.label)
        if (!entry.isDirectory) {
            val sizeText = if (entry.sizeBytes >= 1_024L) {
                "${FilesOrganizer.formatSize(entry.sizeBytes)} (${entry.sizeBytes} bytes)"
            } else {
                FilesOrganizer.formatSize(entry.sizeBytes)
            }
            DetailFactRow(palette = palette, label = "Size", value = sizeText)
        }
        DetailFactRow(palette = palette, label = "Modified", value = FilesOrganizer.formatDateTime(entry.lastModifiedMs))
        if (friendlyLocation.isNotBlank()) {
            DetailFactRow(palette = palette, label = "Location", value = friendlyLocation)
        }

        HorizontalDivider(
            color = palette.border,
            modifier = Modifier.padding(vertical = 14.dp),
        )

        if (inTrash) {
            if (FilesTrashActions.canManage(entry)) {
                SheetActionRow(
                    palette = palette, icon = Icons.Rounded.Refresh,
                    label = "Restore", onClick = onRestore,
                )
                SheetActionRow(
                    palette = palette, icon = Icons.Rounded.DeleteOutline,
                    label = "Delete forever", destructive = true, onClick = onDelete,
                )
            }
        } else {
            if (!isAlreadyPreviewing && FilesOrganizer.supportsBuiltInPreview(entry)) {
                SheetActionRow(
                    palette = palette,
                    icon = Icons.Rounded.Visibility,
                    label = FILES_PREVIEW_LABEL,
                    onClick = onPreview,
                )
            }
            if (!entry.isDirectory) {
                SheetActionRow(
                    palette = palette,
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    label = "Open in another app",
                    onClick = onOpenExternal,
                )
                SheetActionRow(
                    palette = palette,
                    icon = Icons.Rounded.Share,
                    label = FILES_SHARE_LABEL,
                    onClick = onShare,
                )
            }
            if (entry.canWrite) {
                SheetActionRow(
                    palette = palette,
                    icon = Icons.Rounded.DriveFileRenameOutline,
                    label = FILES_RENAME_LABEL,
                    onClick = onRename,
                )
            }
            if (entry.canWrite) {
                SheetActionRow(
                    palette = palette,
                    icon = Icons.Rounded.DeleteOutline,
                    label = FILES_DELETE_LABEL,
                    destructive = true,
                    onClick = onDelete,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onClose,
                modifier = Modifier.fileTarget(FILES_CLOSE_INFO_LABEL, FilesControlGroup.INFO),
            ) {
                Text(
                    text = FILES_CLOSE_INFO_LABEL,
                    color = palette.foreground,
                    fontSize = 15.sp,
                )
            }
        }
    }
}

@Composable
private fun DetailFactRow(
    palette: FilesPalette,
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = palette.muted,
            fontSize = 15.sp,
            modifier = Modifier.width(86.dp),
        )
        Text(
            text = value,
            color = palette.foreground,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SheetActionRow(
    palette: FilesPalette,
    icon: ImageVector,
    label: String,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (destructive) palette.destructive else palette.foreground
    Row(
        modifier = Modifier
            .fileTarget(label, FilesControlGroup.INFO)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 15.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}

@Composable
private fun QuickPreviewScreen(
    palette: FilesPalette,
    previewState: QuickPreviewState,
    actionsMenuOpen: Boolean,
    onMenuChange: (FilesMenu?) -> Unit,
    bitmap: Bitmap?,
    onClose: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onOpenDetails: () -> Unit,
    onRequestRename: () -> Unit,
    onRequestDelete: () -> Unit,
    onStepPdfPage: (Int) -> Unit,
    onCopyText: (String) -> Unit,
) {
    val entry = previewState.entry

    Surface(
        color = palette.background,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .defaultMinSize(minHeight = 56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.fileTarget(FILES_CLOSE_PREVIEW_LABEL).size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronLeft,
                        contentDescription = FILES_CLOSE_PREVIEW_LABEL,
                        tint = palette.foreground,
                        modifier = Modifier.size(26.dp),
                    )
                }

                Box {
                    IconButton(
                        onClick = { onMenuChange(FilesMenu.PREVIEW) },
                        modifier = Modifier.fileTarget(FILES_PREVIEW_MENU_LABEL).size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = FILES_PREVIEW_MENU_LABEL,
                            tint = palette.foreground,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = actionsMenuOpen,
                        onDismissRequest = { onMenuChange(null) },
                        containerColor = palette.popover,
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, palette.border),
                        tonalElevation = 0.dp,
                        shadowElevation = 12.dp,
                        modifier = Modifier.width(220.dp),
                    ) {
                        if (previewState is QuickPreviewState.Text) {
                            FilesMenuActionRow(
                                group = FilesControlGroup.PREVIEW_MENU,
                                palette = palette,
                                label = "Copy text",
                                icon = Icons.Rounded.ContentCopy,
                                onClick = {
                                    onMenuChange(null)
                                    onCopyText(previewState.text)
                                },
                            )
                        }
                        FilesMenuActionRow(
                            group = FilesControlGroup.PREVIEW_MENU,
                            palette = palette,
                            label = FILES_SHARE_LABEL,
                            icon = Icons.Rounded.Share,
                            onClick = onShare,
                        )
                        FilesMenuActionRow(
                            group = FilesControlGroup.PREVIEW_MENU,
                            palette = palette,
                            label = "Open in another app",
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            onClick = {
                                onMenuChange(null)
                                onOpenExternal()
                            },
                        )
                        FilesMenuActionRow(
                            group = FilesControlGroup.PREVIEW_MENU,
                            palette = palette,
                            label = FILES_DETAILS_LABEL,
                            icon = Icons.Rounded.Info,
                            onClick = onOpenDetails,
                        )
                        if (entry.canWrite) {
                            FilesMenuActionRow(
                                group = FilesControlGroup.PREVIEW_MENU,
                                palette = palette,
                                label = FILES_RENAME_LABEL,
                                icon = Icons.Rounded.DriveFileRenameOutline,
                                onClick = {
                                    onMenuChange(null)
                                    onRequestRename()
                                },
                            )
                            FilesMenuActionRow(
                                group = FilesControlGroup.PREVIEW_MENU,
                                palette = palette,
                                label = FILES_DELETE_LABEL,
                                icon = Icons.Rounded.DeleteOutline,
                                destructive = true,
                                onClick = {
                                    onMenuChange(null)
                                    onRequestDelete()
                                },
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(top = 4.dp, bottom = DockBottomClearance),
            ) {
                Text(
                    text = entry.name,
                    color = palette.foreground,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                    letterSpacing = (-0.2).sp,
                )
                Spacer(modifier = Modifier.height(6.dp))
                val captionParts = buildList {
                    add(entry.kind.label)
                    add(FilesOrganizer.formatSize(entry.sizeBytes))
                    if (entry.lastModifiedMs > 0L) {
                        add(FilesOrganizer.formatDate(entry.lastModifiedMs))
                    }
                }
                Text(
                    text = captionParts.joinToString(DOT_SEP),
                    color = palette.muted,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                )

                Spacer(modifier = Modifier.height(20.dp))

                when (previewState) {
                    is QuickPreviewState.Loading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = AlphaBlueFill,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                    is QuickPreviewState.Error -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text = previewState.message,
                                color = palette.muted,
                                fontSize = 15.sp,
                                textAlign = TextAlign.Center,
                            )
                            Button(
                                onClick = onOpenExternal,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaBlueFill,
                                    contentColor = AlphaBlueOnFill,
                                ),
                                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
                                modifier = Modifier.height(48.dp),
                            ) {
                                Text(
                                    text = "Open in another app",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    is QuickPreviewState.Text -> {
                        if (previewState.truncated) {
                            Text(
                                text = "Showing first 256 KB of file",
                                color = palette.muted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.paperBackground,
                            border = BorderStroke(1.dp, palette.paperBorder),
                            shadowElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val lines = remember(previewState.text) {
                                val trimmed = previewState.text.trimEnd('\r', '\n')
                                if (trimmed.isEmpty()) listOf("(Empty file)") else trimmed.split("\n")
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 22.dp),
                            ) {
                                Text(
                                    text = entry.name,
                                    color = palette.paperForeground,
                                    fontFamily = FontFamily.Default,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 18.sp,
                                    lineHeight = 24.sp,
                                    modifier = Modifier.padding(bottom = 14.dp),
                                )
                                lines.forEachIndexed { index, line ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 5.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Text(
                                            text = "${index + 1}",
                                            color = palette.paperMuted,
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.width(34.dp),
                                        )
                                        Text(
                                            text = line,
                                            color = palette.paperForeground,
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (index < lines.lastIndex) {
                                        HorizontalDivider(color = palette.paperBorder)
                                    }
                                }
                            }
                        }
                    }
                    is QuickPreviewState.Image -> {
                        var scale by remember(entry.id) { mutableFloatStateOf(1f) }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(420.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.iconWell)
                                .pointerInput(entry.id) {
                                    detectTransformGestures { _, _, zoom, _ ->
                                        scale = (scale * zoom).coerceIn(1f, 5f)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = entry.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer(scaleX = scale, scaleY = scale),
                                )
                            } else {
                                CircularProgressIndicator(
                                    color = AlphaBlueFill,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    }
                    is QuickPreviewState.Pdf -> {
                        var scale by remember(entry.id, previewState.pageIndex) { mutableFloatStateOf(1f) }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.paperBackground,
                            border = BorderStroke(1.dp, palette.border),
                            shadowElevation = 3.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(440.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(entry.id, previewState.pageIndex) {
                                        detectTransformGestures { _, _, zoom, _ ->
                                            scale = (scale * zoom).coerceIn(1f, 4f)
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap.asImageBitmap(),
                                        contentDescription = "Page ${previewState.pageIndex + 1} of ${previewState.pageCount}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer(scaleX = scale, scaleY = scale),
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        color = AlphaBlueFill,
                                        strokeWidth = 2.5.dp,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                        }
                        if (previewState.pageCount > 1) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { onStepPdfPage(-1) },
                                    modifier = Modifier.fileTarget(FILES_PREV_PAGE_LABEL),
                                    enabled = previewState.pageIndex > 0,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronLeft,
                                        contentDescription = FILES_PREV_PAGE_LABEL,
                                        tint = if (previewState.pageIndex > 0) palette.foreground else palette.muted.copy(alpha = 0.4f),
                                    )
                                }
                                Text(
                                    text = "Page ${previewState.pageIndex + 1} of ${previewState.pageCount}",
                                    color = palette.muted,
                                    fontSize = 15.sp,
                                )
                                IconButton(
                                    onClick = { onStepPdfPage(1) },
                                    modifier = Modifier.fileTarget(FILES_NEXT_PAGE_LABEL),
                                    enabled = previewState.pageIndex < previewState.pageCount - 1,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = FILES_NEXT_PAGE_LABEL,
                                        tint = if (previewState.pageIndex < previewState.pageCount - 1) palette.foreground else palette.muted.copy(alpha = 0.4f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilesCardDialog(
    palette: FilesPalette,
    title: String,
    message: String? = null,
    cancelLabel: String = FILES_CANCEL_LABEL,
    draft: NewFolderDraft? = null,
    confirmLabel: String,
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: (@Composable () -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = palette.popover,
            border = BorderStroke(1.dp, palette.border),
            shadowElevation = 16.dp,
            modifier = Modifier.imePadding().fileTarget(
                if (draft != null) title else confirmLabel,
                draft?.group ?: FilesControlGroup.OWNER,
            ).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
            ) {
                Text(
                    text = title,
                    color = palette.foreground,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    lineHeight = 24.sp,
                    letterSpacing = (-0.2).sp,
                )
                if (message != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = message,
                        color = palette.muted,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    )
                }
                if (content != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    content()
                }
                Spacer(modifier = Modifier.height(20.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(24.dp),
                        modifier = (draft?.let { Modifier.fileTarget(cancelLabel, it.group) } ?: Modifier)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = cancelLabel,
                            color = palette.foreground,
                            fontSize = 15.sp,
                        )
                    }
                    Button(
                        onClick = onConfirm,
                        enabled = confirmEnabled,
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (destructive) palette.destructive else AlphaBlueFill,
                            contentColor = AlphaBlueOnFill,
                            disabledContainerColor = (if (destructive) palette.destructive else AlphaBlueFill).copy(alpha = 0.45f),
                            disabledContentColor = AlphaBlueOnFill.copy(alpha = 0.7f),
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = confirmLabel,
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
private fun RenameEntryDialog(
    palette: FilesPalette,
    entry: FileEntry,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(entry.id) { mutableStateOf(entry.name) }
    val error = FilesOrganizer.validateFileName(text)

    FilesCardDialog(
        palette = palette,
        title = "Rename",
        confirmLabel = "Rename",
        confirmEnabled = error == null && text.trim() != entry.name,
        onDismiss = onDismiss,
        onConfirm = { onConfirm(text.trim()) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                isError = error != null,
                placeholder = { Text("Name", color = palette.muted) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.foreground,
                    unfocusedBorderColor = palette.border,
                    focusedTextColor = palette.foreground,
                    unfocusedTextColor = palette.foreground,
                    cursorColor = palette.foreground,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (error != null) {
                Text(
                    text = error,
                    color = palette.destructive,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun NewFolderDialog(
    palette: FilesPalette,
    draft: NewFolderDraft,
    onNameChange: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val text = draft.name
    val error = if (text.isEmpty()) null else FilesOrganizer.validateFileName(text)

    FilesCardDialog(
        palette = palette,
        title = FILES_NEW_FOLDER_LABEL,
        draft = draft,
        confirmLabel = "Create",
        confirmEnabled = text.trim().isNotEmpty() && FilesOrganizer.validateFileName(text) == null,
        onDismiss = onDismiss,
        onConfirm = { onConfirm(text.trim()) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = onNameChange,
                singleLine = true,
                isError = error != null,
                placeholder = { Text(FILES_FOLDER_NAME_LABEL, color = palette.muted) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.foreground,
                    unfocusedBorderColor = palette.border,
                    focusedTextColor = palette.foreground,
                    unfocusedTextColor = palette.foreground,
                    cursorColor = palette.foreground,
                ),
                modifier = Modifier.fileTarget(FILES_FOLDER_NAME_LABEL, draft.group).fillMaxWidth(),
            )
            if (error != null) {
                Text(
                    text = error,
                    color = palette.destructive,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun DeleteEntryDialog(
    palette: FilesPalette,
    entry: FileEntry,
    action: FilesTrashAction,
    ready: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    FilesCardDialog(
        palette = palette,
        title = when (action) {
            FilesTrashAction.TRASH -> "Move to Trash?"
            FilesTrashAction.RESTORE -> "Restore file?"
            FilesTrashAction.ERASE -> "Delete forever?"
        },
        message = if (entry.isDirectory) "${entry.name}\n\nThis folder and its contents will move to Trash for 30 days." else entry.name,
        confirmLabel = when (action) {
            FilesTrashAction.TRASH -> FILES_DELETE_LABEL
            FilesTrashAction.RESTORE -> "Restore"
            FilesTrashAction.ERASE -> "Delete forever"
        },
        confirmEnabled = ready,
        destructive = action != FilesTrashAction.RESTORE,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

private fun formatFriendlyLocation(entry: FileEntry, rootPath: String): String {
    val cleanRoot = FilesOrganizer.normalizePath(rootPath)
    val rawPath = entry.path?.takeIf { it.isNotBlank() } ?: return entry.displayLocation
    val cleanPath = FilesOrganizer.normalizePath(rawPath)
    val parent = cleanPath.substringBeforeLast('/', missingDelimiterValue = "")
    if (parent.isEmpty() || parent == cleanRoot) {
        return FILES_INTERNAL_LABEL
    }
    if (parent.startsWith("$cleanRoot/")) {
        val relative = parent.removePrefix("$cleanRoot/")
            .split('/')
            .filter { it.isNotEmpty() }
        if (relative.isNotEmpty()) {
            return (listOf(FILES_INTERNAL_LABEL) + relative).joinToString(" $BREADCRUMB_CHEVRON ")
        }
    }
    return parent
}

private fun fileKindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.DIRECTORY -> Icons.Outlined.Folder
    FileKind.IMAGE -> Icons.Outlined.Image
    FileKind.VIDEO -> Icons.Outlined.VideoFile
    FileKind.AUDIO -> Icons.Rounded.GraphicEq
    FileKind.PDF -> Icons.Outlined.PictureAsPdf
    FileKind.TEXT -> Icons.Outlined.Description
    FileKind.ARCHIVE -> Icons.Outlined.Archive
    FileKind.DOCUMENT -> Icons.Outlined.Description
    FileKind.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
}
