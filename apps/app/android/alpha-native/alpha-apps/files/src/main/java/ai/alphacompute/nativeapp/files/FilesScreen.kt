package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val AlphaBlueFill = Color(0xFF0000FF)
private val AlphaBlueAccent = Color(0xFFFFFFFF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    uiState: FilesUiState,
    previewBitmap: Bitmap?,
    onSelectSection: (FilesSection) -> Unit,
    onNavigateBreadcrumb: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectSort: (FileSortField) -> Unit,
    onClickEntry: (FileEntry) -> Unit,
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
    onConfirmDelete: (FileEntry) -> Unit,
    onDismissDelete: () -> Unit,
    onOpenNewFolder: () -> Unit,
    onConfirmNewFolder: (String) -> Unit,
    onDismissNewFolder: () -> Unit,
    onScanDocument: () -> Unit,
    onOpenSafPicker: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onRequestMediaPermissions: () -> Unit,
    onDismissStatus: () -> Unit,
) {
    LaunchedEffect(uiState.statusMessage) {
        if (uiState.statusMessage != null) {
            delay(2_200L)
            onDismissStatus()
        }
    }

    val preview = uiState.previewState
    if (preview != null) {
        QuickPreviewScreen(
            previewState = preview,
            bitmap = previewBitmap,
            onClose = onClosePreview,
            onOpenExternal = { onOpenExternal(preview.entry) },
            onShare = { onShare(preview.entry) },
            onStepPdfPage = onStepPdfPage,
            onCopyText = onCopyPreviewText,
        )
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    if (uiState.canNavigateUp) {
                        IconButton(onClick = onNavigateUp) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = FILES_UP_FOLDER_LABEL,
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Text(
                        text = if (uiState.isOpenDocumentMode) "Select a file" else "Files",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.section == FilesSection.BROWSE && uiState.hasAllFilesAccess) {
                        Surface(
                            onClick = onOpenNewFolder,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.CreateNewFolder,
                                    contentDescription = FILES_NEW_FOLDER_LABEL,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    if (!uiState.isOpenDocumentMode) {
                        Surface(
                            onClick = onScanDocument,
                            shape = CircleShape,
                            color = AlphaBlueFill,
                            modifier = Modifier.height(44.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DocumentScanner,
                                    contentDescription = FILES_SCAN_DOCUMENT_LABEL,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Scan",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                    Surface(
                        onClick = onOpenSafPicker,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "SAF",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            MaterialPillSearchBar(
                query = uiState.searchQuery,
                onQueryChange = onSearchChange,
                placeholder = FILES_SEARCH_LABEL,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            Spacer(modifier = Modifier.height(8.dp))

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(FilesSection.entries) { section ->
                    val selected = uiState.section == section
                    Surface(
                        onClick = { onSelectSection(section) },
                        shape = CircleShape,
                        color = if (selected) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = sectionIcon(section),
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = section.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (uiState.section == FilesSection.BROWSE) {
                Spacer(modifier = Modifier.height(10.dp))
                BreadcrumbBar(
                    breadcrumbs = uiState.breadcrumbs,
                    onSelectBreadcrumb = onNavigateBreadcrumb,
                )
                uiState.storageSummary?.let { summary ->
                    StorageBarCard(
                        summary = summary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (!uiState.hasAllFilesAccess) {
                    StoragePermissionCard(
                        onGrantAllFiles = onRequestAllFilesAccess,
                        onOpenSafPicker = onOpenSafPicker,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            } else if (!uiState.hasMediaPermissions && !uiState.hasAllFilesAccess) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Allow storage access to browse your files",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRequestMediaPermissions) {
                            Text("Allow", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${uiState.visibleEntries.size} ${if (uiState.visibleEntries.size == 1) "item" else "items"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (sortField in FileSortField.entries) {
                        val active = uiState.sortField == sortField
                        Surface(
                            onClick = { onSelectSort(sortField) },
                            shape = CircleShape,
                            color = if (active) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                            border = BorderStroke(
                                1.dp,
                                if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = sortField.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (active) {
                                    Icon(
                                        imageVector = if (uiState.sortDirection == SortDirection.ASC) {
                                            Icons.Rounded.ArrowUpward
                                        } else {
                                            Icons.Rounded.ArrowDownward
                                        },
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            uiState.statusMessage?.let { status ->
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when {
                uiState.isLoading && uiState.entries.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                uiState.visibleEntries.isEmpty() -> {
                    FilesEmptyView(
                        section = uiState.section,
                        hasSearch = uiState.searchQuery.isNotBlank(),
                        onScanDocument = onScanDocument,
                        onOpenSafPicker = onOpenSafPicker,
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
                    ) {
                        items(uiState.visibleEntries, key = { it.id }) { entry ->
                            FileRow(
                                entry = entry,
                                onClick = { onClickEntry(entry) },
                                onOpenInfo = { onOpenInfo(entry) },
                            )
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                modifier = Modifier.padding(start = 72.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    uiState.selectedInfoEntry?.let { infoEntry ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onCloseInfo,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            FileInfoSheetContent(
                entry = infoEntry,
                onPreview = { onPreviewEntry(infoEntry) },
                onOpenExternal = { onOpenExternal(infoEntry) },
                onShare = { onShare(infoEntry) },
                onRename = { onRequestRename(infoEntry) },
                onDelete = { onRequestDelete(infoEntry) },
            )
        }
    }

    uiState.renameTarget?.let { target ->
        RenameEntryDialog(
            entry = target,
            onConfirm = { newName -> onConfirmRename(target, newName) },
            onDismiss = onDismissRename,
        )
    }

    uiState.deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = onDismissDelete,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Delete ${if (target.isDirectory) "folder" else "file"}?") },
            text = { Text("Remove \"${target.name}\" permanently from storage?") },
            confirmButton = {
                TextButton(onClick = { onConfirmDelete(target) }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) {
                    Text("Cancel")
                }
            },
        )
    }

    if (uiState.isNewFolderDialogOpen) {
        NewFolderDialog(
            onConfirm = onConfirmNewFolder,
            onDismiss = onDismissNewFolder,
        )
    }
}

@Composable
private fun BreadcrumbBar(
    breadcrumbs: List<BreadcrumbItem>,
    onSelectBreadcrumb: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        breadcrumbs.forEachIndexed { index, crumb ->
            val isLast = index == breadcrumbs.lastIndex
            Surface(
                onClick = { if (!isLast) onSelectBreadcrumb(crumb.path) },
                shape = RoundedCornerShape(8.dp),
                color = if (isLast) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
            ) {
                Text(
                    text = crumb.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isLast) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
            if (!isLast) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun StorageBarCard(
    summary: StorageSummary,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Internal storage",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${FilesOrganizer.formatSize(summary.usedBytes)} / ${FilesOrganizer.formatSize(summary.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LinearProgressIndicator(
                progress = { summary.usedFraction },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
private fun StoragePermissionCard(
    onGrantAllFiles: () -> Unit,
    onOpenSafPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Full directory browsing requires All Files Access, or use the system SAF picker to open any document.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onGrantAllFiles,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaBlueFill,
                        contentColor = Color.White,
                    ),
                    shape = CircleShape,
                ) {
                    Text("Grant All Files")
                }
                OutlinedButton(
                    onClick = onOpenSafPicker,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = CircleShape,
                ) {
                    Text("SAF Picker", color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
private fun FileRow(
    entry: FileEntry,
    onClick: () -> Unit,
    onOpenInfo: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = fileKindIcon(entry.kind),
                    contentDescription = entry.kind.label,
                    tint = if (entry.isDirectory || entry.kind == FileKind.PDF) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            val meta = if (entry.isDirectory) {
                val countLabel = entry.childCount?.let { count ->
                    if (count == 1) "1 item" else "$count items"
                } ?: "Folder"
                "$countLabel  |  ${FilesOrganizer.formatDate(entry.lastModifiedMs)}"
            } else {
                "${FilesOrganizer.formatSize(entry.sizeBytes)}  |  ${FilesOrganizer.formatDate(entry.lastModifiedMs)}"
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(onClick = onOpenInfo) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = "File info",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FileInfoSheetContent(
    entry: FileEntry,
    onPreview: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = fileKindIcon(entry.kind),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${entry.kind.label}  |  ${entry.mimeType}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (!entry.isDirectory) {
            InfoRow("Size", "${FilesOrganizer.formatSize(entry.sizeBytes)} (${entry.sizeBytes} bytes)")
        }
        InfoRow("Modified", FilesOrganizer.formatDateTime(entry.lastModifiedMs))
        if (entry.displayLocation.isNotBlank()) {
            InfoRow("Location", entry.displayLocation)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (FilesOrganizer.supportsBuiltInPreview(entry)) {
                SheetActionButton(
                    icon = Icons.Rounded.Visibility,
                    label = FILES_PREVIEW_LABEL,
                    emphasized = true,
                    onClick = onPreview,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!entry.isDirectory) {
                SheetActionButton(
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    label = "Open",
                    emphasized = !FilesOrganizer.supportsBuiltInPreview(entry),
                    onClick = onOpenExternal,
                    modifier = Modifier.weight(1f),
                )
                SheetActionButton(
                    icon = Icons.Rounded.Share,
                    label = FILES_SHARE_LABEL,
                    emphasized = false,
                    onClick = onShare,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (entry.canWrite) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SheetActionButton(
                    icon = Icons.Rounded.DriveFileRenameOutline,
                    label = FILES_RENAME_LABEL,
                    emphasized = false,
                    onClick = onRename,
                    modifier = Modifier.weight(1f),
                )
                SheetActionButton(
                    icon = Icons.Rounded.DeleteOutline,
                    label = FILES_DELETE_LABEL,
                    emphasized = false,
                    destructive = true,
                    onClick = onDelete,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun SheetActionButton(
    icon: ImageVector,
    label: String,
    emphasized: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = when {
        emphasized -> AlphaBlueFill
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = when {
        emphasized -> Color.White
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = container,
        border = if (emphasized) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 10.dp),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = label, color = content, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun QuickPreviewScreen(
    previewState: QuickPreviewState,
    bitmap: Bitmap?,
    onClose: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onStepPdfPage: (Int) -> Unit,
    onCopyText: (String) -> Unit,
) {
    val entry = previewState.entry
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0B0B0B))
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = FILES_CLOSE_PREVIEW_LABEL,
                    tint = Color.White,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${entry.kind.label}  |  ${FilesOrganizer.formatSize(entry.sizeBytes)}",
                    color = Color(0xFF8F8F8F),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (previewState is QuickPreviewState.Text) {
                IconButton(onClick = { onCopyText(previewState.text) }) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy text",
                        tint = Color.White,
                    )
                }
            }
            IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = FILES_SHARE_LABEL,
                    tint = Color.White,
                )
            }
            IconButton(onClick = onOpenExternal) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = FILES_OPEN_EXTERNAL_LABEL,
                    tint = Color.White,
                )
            }
        }
        HorizontalDivider(color = Color(0xFF262626))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            when (previewState) {
                is QuickPreviewState.Loading -> {
                    CircularProgressIndicator(color = AlphaBlueAccent)
                }
                is QuickPreviewState.Error -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Text(
                            text = previewState.message,
                            color = Color(0xFF8F8F8F),
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            onClick = onOpenExternal,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaBlueFill,
                                contentColor = Color.White,
                            ),
                            shape = CircleShape,
                        ) {
                            Text("Open with system app")
                        }
                    }
                }
                is QuickPreviewState.Text -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    ) {
                        if (previewState.truncated) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF141414),
                                border = BorderStroke(1.dp, Color(0xFF262626)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                            ) {
                                Text(
                                    text = "Showing first 256 KB of file.",
                                    color = AlphaBlueAccent,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                        }
                        Text(
                            text = previewState.text.ifEmpty { "(Empty file)" },
                            color = Color.White,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                is QuickPreviewState.Image -> {
                    var scale by remember(entry.id) { mutableFloatStateOf(1f) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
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
                            CircularProgressIndicator(color = AlphaBlueAccent)
                        }
                    }
                }
                is QuickPreviewState.Pdf -> {
                    var scale by remember(entry.id, previewState.pageIndex) { mutableFloatStateOf(1f) }
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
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
                                    contentDescription = "PDF page ${previewState.pageIndex + 1}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(12.dp)
                                        .graphicsLayer(scaleX = scale, scaleY = scale),
                                )
                            } else {
                                CircularProgressIndicator(color = AlphaBlueAccent)
                            }
                        }
                        Surface(
                            color = Color(0xFF0B0B0B),
                            border = BorderStroke(1.dp, Color(0xFF262626)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    onClick = { onStepPdfPage(-1) },
                                    enabled = previewState.pageIndex > 0,
                                    border = BorderStroke(1.dp, Color(0xFF262626)),
                                    shape = CircleShape,
                                ) {
                                    Icon(Icons.Rounded.ChevronLeft, contentDescription = null, tint = Color.White)
                                    Text("Prev", color = Color.White)
                                }
                                Text(
                                    text = "Page ${previewState.pageIndex + 1} of ${previewState.pageCount}",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                OutlinedButton(
                                    onClick = { onStepPdfPage(1) },
                                    enabled = previewState.pageIndex < previewState.pageCount - 1,
                                    border = BorderStroke(1.dp, Color(0xFF262626)),
                                    shape = CircleShape,
                                ) {
                                    Text("Next", color = Color.White)
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameEntryDialog(
    entry: FileEntry,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(entry.id) { mutableStateOf(entry.name) }
    val error = FilesOrganizer.validateFileName(text)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("Rename") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    isError = error != null,
                    label = { Text("File name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = error == null && text.trim() != entry.name,
                onClick = { onConfirm(text.trim()) },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun NewFolderDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val error = if (text.isEmpty()) null else FilesOrganizer.validateFileName(text)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("New folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    isError = error != null,
                    label = { Text("Folder name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.trim().isNotEmpty() && FilesOrganizer.validateFileName(text) == null,
                onClick = { onConfirm(text.trim()) },
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun FilesEmptyView(
    section: FilesSection,
    hasSearch: Boolean,
    onScanDocument: () -> Unit,
    onOpenSafPicker: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = sectionIcon(section),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
                Text(
                    text = when {
                        hasSearch -> "No matching files"
                        section == FilesSection.TRASH -> "Trash is empty"
                        else -> "No files in ${section.label}"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = when {
                        hasSearch -> "Try adjusting your search query or switching categories."
                        section == FilesSection.TRASH -> "Recently deleted media and trashed files appear here."
                        else -> "Scan a paper document to PDF or open files via the system SAF picker."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onScanDocument,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaBlueFill,
                            contentColor = Color.White,
                        ),
                        shape = CircleShape,
                    ) {
                        Text(FILES_SCAN_DOCUMENT_LABEL)
                    }
                    OutlinedButton(
                        onClick = onOpenSafPicker,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = CircleShape,
                    ) {
                        Text("SAF Picker", color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

private fun sectionIcon(section: FilesSection): ImageVector = when (section) {
    FilesSection.RECENTS -> Icons.Rounded.History
    FilesSection.DOWNLOADS -> Icons.Rounded.Download
    FilesSection.IMAGES -> Icons.Rounded.Image
    FilesSection.VIDEOS -> Icons.Rounded.VideoFile
    FilesSection.AUDIO -> Icons.Rounded.AudioFile
    FilesSection.DOCUMENTS -> Icons.Rounded.Description
    FilesSection.BROWSE -> Icons.Rounded.Storage
    FilesSection.TRASH -> Icons.Rounded.DeleteOutline
}

private fun fileKindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.DIRECTORY -> Icons.Rounded.Folder
    FileKind.IMAGE -> Icons.Rounded.Image
    FileKind.VIDEO -> Icons.Rounded.VideoFile
    FileKind.AUDIO -> Icons.Rounded.AudioFile
    FileKind.PDF -> Icons.Rounded.PictureAsPdf
    FileKind.TEXT -> Icons.Rounded.Description
    FileKind.ARCHIVE -> Icons.Rounded.Archive
    FileKind.DOCUMENT -> Icons.Rounded.Description
    FileKind.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
}
