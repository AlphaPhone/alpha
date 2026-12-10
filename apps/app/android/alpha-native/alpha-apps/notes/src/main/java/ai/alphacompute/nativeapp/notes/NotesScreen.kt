package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val AlphaCobalt = Color(0xFF0000FF)
internal val NOTES_DOCK_CLEARANCE = 104.dp

@Composable
private fun resolveTintColor(
    tint: NoteTint,
    darkTheme: Boolean = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme(),
): Color {
    return when (tint) {
        NoteTint.DEFAULT -> MaterialTheme.colorScheme.surfaceContainerLow
        NoteTint.SAGE -> if (darkTheme) Color(0xFF1E2D24) else Color(0xFFE6F4EA)
        NoteTint.SAND -> if (darkTheme) Color(0xFF312A1C) else Color(0xFFFEF7E0)
        NoteTint.MIST -> if (darkTheme) Color(0xFF1D2939) else Color(0xFFE8F0FE)
        NoteTint.TERRACOTTA -> if (darkTheme) Color(0xFF352422) else Color(0xFFFCE8E6)
    }
}

@Composable
internal fun NotesScreen(
    uiState: NotesUiState,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onToggleLayoutMode: () -> Unit,
    onOpenNote: (String) -> Unit,
    onCreateNote: () -> Unit,
    onCloseEditor: () -> Unit,
    onEditorMenuChange: (Boolean) -> Unit,
    onControlPlaced: (NotesScreenControl, NotesEditorVisit?, LayoutCoordinates) -> Unit,
    onListPlaced: (LayoutCoordinates) -> Unit,
    onSnackbarPlaced: (LayoutCoordinates) -> Unit,
    onSavedCardPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
    onCoverChanged: (NotesScreenCover, Boolean) -> Unit,
    onCoverControlPlaced: (NotesScreenCover, LayoutCoordinates) -> Unit,
    onUpdateTitle: (String, String) -> Unit,
    onUpdateBody: (String, String) -> Unit,
    onTogglePin: (String) -> Unit,
    onSetTint: (String, NoteTint) -> Unit,
    onToggleChecklistItem: (String, String) -> Unit,
    onAddChecklistItem: (String) -> Unit,
    onUpdateChecklistItemText: (String, String, String) -> Unit,
    onRemoveChecklistItem: (String, String) -> Unit,
    onClearCompletedChecklist: (String) -> Unit = {},
    onAddToChecklist: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onUndoDelete: () -> Unit = {},
    onDismissUndoDelete: () -> Unit = {},
    onRestoreTrashedNote: (String, String) -> Unit = { _, _ -> },
    onEraseTrashedNote: (String, String) -> Unit = { _, _ -> },
    onEmptyTrash: () -> Unit = {},
    onAskAlpha: (NotesEditorVisit) -> Unit,
    onDismissAlphaAnalysis: (NotesAnalysis.Ready) -> Unit,
    onAppendAlphaAnalysis: (NotesAnalysis.Ready) -> Unit,
    onToggleVoiceRecording: (String) -> Unit = {},
    onCancelVoiceRecording: () -> Unit = {},
    onTogglePlayVoiceClip: (VoiceNoteClip) -> Unit = {},
    onSeekVoiceClip: (String, Long) -> Unit = { _, _ -> },
    onTranscribeVoiceClip: (String, String) -> Unit = { _, _ -> },
    onDeleteVoiceClip: (String, String) -> Unit = { _, _ -> },
    onDismissVoiceStatus: () -> Unit = {},
    onSelectFolder: (String?) -> Unit = {},
    onCreateFolder: (String) -> NoteFolder? = { null },
    onRenameFolder: (String, String) -> NoteFolder? = { _, _ -> null },
    onDeleteFolder: (String) -> Boolean = { false },
    onMoveNoteToFolder: (String, String?) -> Boolean = { _, _ -> false },
) {
    val editingNote = uiState.editingNote
    val editor = uiState.editor
    val folderCounts = remember(uiState.notes) { NotesOrganizer.folderNoteCounts(uiState.notes) }
    if (editingNote == null || editor == null) {
        NotesHomeScreen(
            uiState = uiState,
            folderCounts = folderCounts,
            onSearchChange = onSearchChange,
            onSearchPillPlaced = onSearchPillPlaced,
            onToggleLayoutMode = onToggleLayoutMode,
            onOpenNote = onOpenNote,
            onToggleChecklistItem = onToggleChecklistItem,
            onCreateNote = onCreateNote,
            onUndoDelete = onUndoDelete,
            onDismissUndoDelete = onDismissUndoDelete,
            onRestoreTrashedNote = onRestoreTrashedNote,
            onEraseTrashedNote = onEraseTrashedNote,
            onEmptyTrash = onEmptyTrash,
            onSelectFolder = onSelectFolder,
            onCreateFolder = onCreateFolder,
            onRenameFolder = onRenameFolder,
            onDeleteFolder = onDeleteFolder,
            onMoveNoteToFolder = onMoveNoteToFolder,
            onNewNotePlaced = { onControlPlaced(NotesScreenControl.NEW_NOTE, null, it) },
            onListPlaced = onListPlaced,
            onSnackbarPlaced = onSnackbarPlaced,
            onSavedCardPlaced = onSavedCardPlaced,
        )
    } else {
        key(editor.visit) {
            val ready = editor.readyAnalysis
            NoteEditorScreen(
                note = editingNote,
                editor = editor,
                folders = uiState.folders,
                folderCounts = folderCounts,
                voiceRecording = uiState.voiceRecording,
                voicePlayback = uiState.voicePlayback,
                transcribingClipId = uiState.transcribingClipId,
                voiceStatusMessage = uiState.voiceStatusMessage,
                onOverflowChange = onEditorMenuChange,
                onControlPlaced = { control, coordinates -> onControlPlaced(control, editor.visit, coordinates) },
                onCoverChanged = onCoverChanged,
                onCoverControlPlaced = onCoverControlPlaced,
                onBack = onCloseEditor,
                onUpdateTitle = { onUpdateTitle(editingNote.id, it) },
                onUpdateBody = { onUpdateBody(editingNote.id, it) },
                onTogglePin = { onTogglePin(editingNote.id) },
                onSetTint = { onSetTint(editingNote.id, it) },
                onToggleChecklistItem = { itemId -> onToggleChecklistItem(editingNote.id, itemId) },
                onAddChecklistItem = { onAddChecklistItem(editingNote.id) },
                onUpdateChecklistItemText = { itemId, text -> onUpdateChecklistItemText(editingNote.id, itemId, text) },
                onRemoveChecklistItem = { itemId -> onRemoveChecklistItem(editingNote.id, itemId) },
                onClearCompletedChecklist = { onClearCompletedChecklist(editingNote.id) },
                onAddToChecklist = { onAddToChecklist(editingNote.id) },
                onDeleteNote = { onDeleteNote(editingNote.id) },
                onCreateFolder = onCreateFolder,
                onMoveNoteToFolder = { folderId -> onMoveNoteToFolder(editingNote.id, folderId) },
                onAskAlpha = { onAskAlpha(editor.visit) },
                onDismissAlphaAnalysis = { ready?.let(onDismissAlphaAnalysis) },
                onAppendAlphaAnalysis = { ready?.let(onAppendAlphaAnalysis) },
                onToggleVoiceRecording = { onToggleVoiceRecording(editingNote.id) },
                onCancelVoiceRecording = onCancelVoiceRecording,
                onTogglePlayVoiceClip = onTogglePlayVoiceClip,
                onSeekVoiceClip = onSeekVoiceClip,
                onTranscribeVoiceClip = { clipId -> onTranscribeVoiceClip(editingNote.id, clipId) },
                onDeleteVoiceClip = { clipId -> onDeleteVoiceClip(editingNote.id, clipId) },
                onDismissVoiceStatus = onDismissVoiceStatus,
            )
        }
    }
}

private fun shareNoteText(context: Context, note: NoteEntry) {
    val formatted = NotesShareFormatter.format(note)
    if (formatted.isBlank()) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        if (note.title.isNotBlank()) {
            putExtra(Intent.EXTRA_SUBJECT, note.title.trim())
        }
        putExtra(Intent.EXTRA_TEXT, formatted)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, "Share note")) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotesHomeScreen(
    uiState: NotesUiState,
    folderCounts: Map<String, Int>,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onToggleLayoutMode: () -> Unit,
    onOpenNote: (String) -> Unit,
    onToggleChecklistItem: (String, String) -> Unit,
    onCreateNote: () -> Unit,
    onUndoDelete: () -> Unit,
    onDismissUndoDelete: () -> Unit,
    onRestoreTrashedNote: (String, String) -> Unit,
    onEraseTrashedNote: (String, String) -> Unit,
    onEmptyTrash: () -> Unit,
    onSelectFolder: (String?) -> Unit,
    onCreateFolder: (String) -> NoteFolder?,
    onRenameFolder: (String, String) -> NoteFolder?,
    onDeleteFolder: (String) -> Boolean,
    onMoveNoteToFolder: (String, String?) -> Boolean,
    onNewNotePlaced: (LayoutCoordinates) -> Unit,
    onListPlaced: (LayoutCoordinates) -> Unit,
    onSnackbarPlaced: (LayoutCoordinates) -> Unit,
    onSavedCardPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showTrashSheet by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var renamingFolder by remember { mutableStateOf<NoteFolder?>(null) }
    var deletingFolder by remember { mutableStateOf<NoteFolder?>(null) }
    var moveSheetNoteId by remember { mutableStateOf<String?>(null) }
    val recentlyDeleted = uiState.recentlyDeletedNote
    LaunchedEffect(recentlyDeleted?.id) {
        if (recentlyDeleted != null) {
            val result = snackbarHostState.showSnackbar(
                message = "Note deleted",
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                onUndoDelete()
            } else {
                onDismissUndoDelete()
            }
        }
    }

    val folderNameById = remember(uiState.folders) {
        uiState.folders.associate { it.id to it.name }
    }
    val partitions = remember(uiState.notes, uiState.searchQuery, uiState.selectedFolderId) {
        NotesOrganizer.filterAndPartition(uiState.notes, uiState.searchQuery, uiState.selectedFolderId)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = NOTES_DOCK_CLEARANCE)
                    .onGloballyPositioned(onSnackbarPlaced),
            )
        },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = onSearchChange,
                        placeholder = NOTES_SEARCH_LABEL,
                        onPlaced = onSearchPillPlaced,
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (uiState.trashedNotes.isNotEmpty()) {
                                    IconButton(onClick = { showTrashSheet = true }) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteSweep,
                                            contentDescription = "Recently deleted",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(onClick = onToggleLayoutMode) {
                                    Icon(
                                        imageVector = if (uiState.isGridMode) Icons.Outlined.ViewAgenda else Icons.Outlined.GridView,
                                        contentDescription = notesLayoutLabel(uiState.isGridMode),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                    )
                }
                FolderFilterChipStrip(
                    folders = uiState.folders,
                    selectedFolderId = uiState.selectedFolderId,
                    totalNoteCount = uiState.notes.size,
                    folderCounts = folderCounts,
                    onSelectAll = { onSelectFolder(null) },
                    onSelectFolder = { folderId ->
                        onSelectFolder(if (uiState.selectedFolderId == folderId) null else folderId)
                    },
                    onCreateFolderClick = { showCreateFolderDialog = true },
                    onRenameFolderClick = { folder -> renamingFolder = folder },
                    onDeleteFolderClick = { folder -> deletingFolder = folder },
                )
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateNote,
                containerColor = AlphaCobalt,
                contentColor = Color.White,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = NOTES_DOCK_CLEARANCE)
                    .onGloballyPositioned(onNewNotePlaced),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = NotesScreenControl.NEW_NOTE.label,
                )
            }
        },
    ) { innerPadding ->
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        if (partitions.pinned.isEmpty() && partitions.others.isEmpty()) {
            val activeFolder = uiState.selectedFolder
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .padding(start = 24.dp, end = 24.dp, bottom = NOTES_DOCK_CLEARANCE),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = when {
                            uiState.searchQuery.isNotBlank() -> "No matching notes"
                            activeFolder != null -> "No notes in ${activeFolder.name}"
                            else -> "No notes yet"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (activeFolder != null && uiState.searchQuery.isBlank()) {
                        TextButton(onClick = { onSelectFolder(null) }) {
                            Text("Show all notes")
                        }
                    }
                }
            }
        } else {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(if (uiState.isGridMode) 2 else 1),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .onGloballyPositioned(onListPlaced),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = NOTES_DOCK_CLEARANCE + 84.dp + navBarBottom,
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalItemSpacing = 10.dp,
            ) {
                if (partitions.pinned.isNotEmpty()) {
                    item(key = "section-pinned", span = StaggeredGridItemSpan.FullLine) {
                        Text(
                            text = "Pinned",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp),
                        )
                    }
                    itemsIndexed(partitions.pinned, key = { _, note -> note.id }) { index, note ->
                        NoteGridCard(
                            note = note,
                            folderName = if (uiState.selectedFolderId == null) note.folderId?.let(folderNameById::get) else null,
                            position = index + 1,
                            onPlaced = onSavedCardPlaced,
                            onClick = { onOpenNote(note.id) },
                            onLongClick = { moveSheetNoteId = note.id },
                            onToggleItem = { itemId -> onToggleChecklistItem(note.id, itemId) },
                        )
                    }
                }

                if (partitions.others.isNotEmpty()) {
                    if (partitions.pinned.isNotEmpty()) {
                        item(key = "section-others", span = StaggeredGridItemSpan.FullLine) {
                            Text(
                                text = "Others",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp),
                            )
                        }
                    }
                    itemsIndexed(partitions.others, key = { _, note -> note.id }) { index, note ->
                        NoteGridCard(
                            note = note,
                            folderName = if (uiState.selectedFolderId == null) note.folderId?.let(folderNameById::get) else null,
                            position = partitions.pinned.size + index + 1,
                            onPlaced = onSavedCardPlaced,
                            onClick = { onOpenNote(note.id) },
                            onLongClick = { moveSheetNoteId = note.id },
                            onToggleItem = { itemId -> onToggleChecklistItem(note.id, itemId) },
                        )
                    }
                }
            }
        }
    }

    val moveTargetNote = moveSheetNoteId?.let { id -> uiState.notes.firstOrNull { it.id == id } }
    if (moveTargetNote != null) {
        MoveToFolderBottomSheet(
            note = moveTargetNote,
            folders = uiState.folders,
            folderCounts = folderCounts,
            onDismiss = { moveSheetNoteId = null },
            onSelectDestination = { targetFolderId ->
                onMoveNoteToFolder(moveTargetNote.id, targetFolderId)
                moveSheetNoteId = null
            },
            onCreateFolderAndMove = { folderName ->
                val created = onCreateFolder(folderName)
                if (created != null) {
                    onMoveNoteToFolder(moveTargetNote.id, created.id)
                    moveSheetNoteId = null
                    true
                } else {
                    false
                }
            },
        )
    }

    if (showCreateFolderDialog) {
        FolderNameDialog(
            title = "New folder",
            confirmLabel = "Create",
            initialName = "",
            existingFolders = uiState.folders,
            excludingFolderId = null,
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = { name ->
                val created = onCreateFolder(name)
                if (created != null) {
                    showCreateFolderDialog = false
                }
            },
        )
    }

    val folderToRename = renamingFolder
    if (folderToRename != null) {
        FolderNameDialog(
            title = "Rename folder",
            confirmLabel = "Save",
            initialName = folderToRename.name,
            existingFolders = uiState.folders,
            excludingFolderId = folderToRename.id,
            onDismiss = { renamingFolder = null },
            onConfirm = { name ->
                val renamed = onRenameFolder(folderToRename.id, name)
                if (renamed != null) {
                    renamingFolder = null
                }
            },
        )
    }

    val folderToDelete = deletingFolder
    if (folderToDelete != null) {
        DeleteFolderConfirmDialog(
            folder = folderToDelete,
            onDismiss = { deletingFolder = null },
            onConfirmDelete = {
                onDeleteFolder(folderToDelete.id)
                deletingFolder = null
            },
        )
    }

    if (showTrashSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTrashSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Recently deleted",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (uiState.trashedNotes.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                onEmptyTrash()
                                showTrashSheet = false
                            },
                        ) {
                            Text("Empty trash")
                        }
                    }
                }
                if (uiState.trashedNotes.isEmpty()) {
                    Text(
                        text = "No recently deleted notes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(uiState.trashedNotes, key = { "${it.note.id}:${it.deletedAtIso}" }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.note.title.ifBlank { "Untitled note" },
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (entry.note.body.isNotBlank()) {
                                            Text(
                                                text = entry.note.body,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(
                                            onClick = { onRestoreTrashedNote(entry.note.id, entry.deletedAtIso) },
                                        ) {
                                            Text("Restore")
                                        }
                                        TextButton(
                                            onClick = { onEraseTrashedNote(entry.note.id, entry.deletedAtIso) },
                                        ) {
                                            Text("Erase", color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteGridCard(
    note: NoteEntry,
    folderName: String? = null,
    position: Int,
    onPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onToggleItem: (String) -> Unit,
) {
    val mount = remember(note, position) { NotesScreenControl.SavedCard(note, position) }
    DisposableEffect(mount) {
        onDispose { onPlaced(mount, null) }
    }
    val cardColor = resolveTintColor(note.tint)
    val borderColor = if (note.tint == NoteTint.DEFAULT) {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)
    } else {
        Color.Transparent
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .onGloballyPositioned { onPlaced(mount, it) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (note.title.isNotBlank()) {
                Text(
                    text = note.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (note.checklist.isNotEmpty()) {
                val unchecked = note.uncheckedItems
                val checkedCount = note.checkedItems.size

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    unchecked.take(5).forEach { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onToggleItem(item.id) }
                                .padding(vertical = 1.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckBoxOutlineBlank,
                                contentDescription = "Mark ${item.text} complete",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = item.text.ifBlank { "Untitled item" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (unchecked.size > 5) {
                        Text(
                            text = "+ ${unchecked.size - 5} more items",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (checkedCount > 0) {
                        Text(
                            text = "+ $checkedCount completed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (note.body.isNotBlank()) {
                Text(
                    text = note.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 7,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                val firstTranscript = note.voiceClips.firstOrNull { it.transcript.isNotBlank() }?.transcript
                if (!firstTranscript.isNullOrBlank()) {
                    Text(
                        text = firstTranscript,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!folderName.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = folderName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (note.voiceClips.isNotEmpty()) {
                val totalDuration = note.voiceClips.sumOf { it.durationMs }
                val countLabel = if (note.voiceClips.size == 1) {
                    "1 voice note"
                } else {
                    "${note.voiceClips.size} voice notes"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "$countLabel | ${NotesTranscriptionCodec.formatDuration(totalDuration)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteEditorScreen(
    note: NoteEntry,
    editor: NotesEditor,
    folders: List<NoteFolder>,
    folderCounts: Map<String, Int>,
    voiceRecording: VoiceRecordingUiState?,
    voicePlayback: VoicePlaybackUiState,
    transcribingClipId: String?,
    voiceStatusMessage: String?,
    onOverflowChange: (Boolean) -> Unit,
    onControlPlaced: (NotesScreenControl, LayoutCoordinates) -> Unit,
    onCoverChanged: (NotesScreenCover, Boolean) -> Unit,
    onCoverControlPlaced: (NotesScreenCover, LayoutCoordinates) -> Unit,
    onBack: () -> Unit,
    onUpdateTitle: (String) -> Unit,
    onUpdateBody: (String) -> Unit,
    onTogglePin: () -> Unit,
    onSetTint: (NoteTint) -> Unit,
    onToggleChecklistItem: (String) -> Unit,
    onAddChecklistItem: () -> Unit,
    onUpdateChecklistItemText: (String, String) -> Unit,
    onRemoveChecklistItem: (String) -> Unit,
    onClearCompletedChecklist: () -> Unit,
    onAddToChecklist: () -> Unit,
    onDeleteNote: () -> Unit,
    onCreateFolder: (String) -> NoteFolder?,
    onMoveNoteToFolder: (String?) -> Boolean,
    onAskAlpha: () -> Unit,
    onDismissAlphaAnalysis: () -> Unit,
    onAppendAlphaAnalysis: () -> Unit,
    onToggleVoiceRecording: () -> Unit,
    onCancelVoiceRecording: () -> Unit,
    onTogglePlayVoiceClip: (VoiceNoteClip) -> Unit,
    onSeekVoiceClip: (String, Long) -> Unit,
    onTranscribeVoiceClip: (String) -> Unit,
    onDeleteVoiceClip: (String) -> Unit,
    onDismissVoiceStatus: () -> Unit,
) {
    val context = LocalContext.current
    var showMoveSheet by remember(note.id) { mutableStateOf(false) }
    val currentFolder = remember(note.folderId, folders) {
        note.folderId?.let { id -> folders.firstOrNull { it.id == id } }
    }
    val isRecordingThisNote = voiceRecording?.isRecording == true && voiceRecording.noteId == note.id
    val surfaceColor = if (note.tint == NoteTint.DEFAULT) {
        MaterialTheme.colorScheme.surface
    } else {
        resolveTintColor(note.tint)
    }

    Scaffold(
        containerColor = surfaceColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = surfaceColor),
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.BACK, it) },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = NotesScreenControl.BACK.label,
                            )
                        }
                    },
                    title = {},
                    actions = {
                        IconButton(onClick = onToggleVoiceRecording) {
                            Icon(
                                imageVector = if (isRecordingThisNote) Icons.Rounded.StopCircle else Icons.Outlined.Mic,
                                contentDescription = if (isRecordingThisNote) "Stop voice recording" else "Record voice note",
                                tint = if (isRecordingThisNote) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = onTogglePin,
                            modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.PIN, it) },
                        ) {
                            Icon(
                                imageVector = if (note.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                contentDescription = pinNoteLabel(note.isPinned),
                                tint = if (note.isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = onAddToChecklist,
                            modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.CHECKLIST, it) },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckBox,
                                contentDescription = NotesScreenControl.CHECKLIST.label,
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { onOverflowChange(true) },
                                modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.MORE_OPTIONS, it) },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = NotesScreenControl.MORE_OPTIONS.label,
                                )
                            }
                            DropdownMenu(
                                expanded = editor.menuOpen,
                                onDismissRequest = { onOverflowChange(false) },
                            ) {
                                val cover = remember(editor.visit) { NotesScreenCover.Options(editor.visit) }
                                NotesCover(cover, onCoverChanged)
                                DropdownMenuItem(
                                    modifier = Modifier.onGloballyPositioned { onCoverControlPlaced(cover, it) },
                                    leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                                    text = { Text(NotesScreenControl.CLOSE_OPTIONS.label) },
                                    onClick = { onOverflowChange(false) },
                                )
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(Icons.Outlined.Memory, contentDescription = null)
                                    },
                                    text = { Text("Ask Alpha") },
                                    onClick = {
                                        onOverflowChange(false)
                                        onAskAlpha()
                                    },
                                )
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = null)
                                    },
                                    text = { Text("Move to folder") },
                                    onClick = {
                                        onOverflowChange(false)
                                        showMoveSheet = true
                                    },
                                )
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(Icons.Outlined.Share, contentDescription = null)
                                    },
                                    text = { Text("Share") },
                                    onClick = {
                                        onOverflowChange(false)
                                        shareNoteText(context, note)
                                    },
                                )
                                if (note.checkedItems.isNotEmpty()) {
                                    DropdownMenuItem(
                                        leadingIcon = {
                                            Icon(Icons.Outlined.DeleteSweep, contentDescription = null)
                                        },
                                        text = { Text("Clear completed") },
                                        onClick = {
                                            onOverflowChange(false)
                                            onClearCompletedChecklist()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(Icons.Outlined.Delete, contentDescription = null)
                                    },
                                    text = { Text("Delete") },
                                    onClick = {
                                        onOverflowChange(false)
                                        onDeleteNote()
                                    },
                                )
                            }
                        }
                    },
                )
                if (editor.analysis is NotesAnalysis.Pending || transcribingClipId != null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        bottomBar = {
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            Surface(
                color = surfaceColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = if (imeVisible) 0.dp else NOTES_DOCK_CLEARANCE),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NoteTint.entries.forEach { tintOption ->
                            val control = NotesScreenControl.Tint(tintOption)
                            val swatch = resolveTintColor(tintOption)
                            val chosen = note.tint == tintOption
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (chosen) 2.dp else 1.dp,
                                        color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        shape = CircleShape,
                                    )
                                    .clickable { onSetTint(tintOption) }
                                    .semantics {
                                        contentDescription = control.label
                                        selected = chosen
                                    }
                                    .onGloballyPositioned { onControlPlaced(control, it) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (chosen) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = note.editedLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) { innerPadding ->
        val checklistOrder = remember(note.checklist) {
            note.checklist.withIndex().associate { (index, item) -> item.id to index }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "title") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (note.title.isEmpty()) {
                        Text(
                            text = NotesScreenControl.TITLE.label,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        )
                    }
                    BasicTextField(
                        value = note.title,
                        onValueChange = onUpdateTitle,
                        textStyle = MaterialTheme.typography.headlineSmall.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = NotesScreenControl.TITLE.label }
                            .onGloballyPositioned { onControlPlaced(NotesScreenControl.TITLE, it) },
                    )
                }
            }

            if (currentFolder != null) {
                item(key = "note-folder-pill") {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { showMoveSheet = true },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = currentFolder.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (note.checklist.isNotEmpty()) {
                items(note.uncheckedItems, key = { it.id }) { item ->
                    ChecklistEditorRow(
                        item = item,
                        index = checklistOrder.getValue(item.id),
                        onControlPlaced = onControlPlaced,
                        onToggle = { onToggleChecklistItem(item.id) },
                        onTextChange = { onUpdateChecklistItemText(item.id, it) },
                        onRemove = { onRemoveChecklistItem(item.id) },
                    )
                }

                item(key = "add-checklist-item") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onAddChecklistItem)
                            .onGloballyPositioned { onControlPlaced(NotesScreenControl.ADD_ITEM, it) }
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = NotesScreenControl.ADD_ITEM.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (note.checkedItems.isNotEmpty()) {
                    item(key = "completed-divider") {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                        Text(
                            text = "Completed (${note.checkedItems.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    items(note.checkedItems, key = { it.id }) { item ->
                        ChecklistEditorRow(
                            item = item,
                            index = checklistOrder.getValue(item.id),
                            onControlPlaced = onControlPlaced,
                            onToggle = { onToggleChecklistItem(item.id) },
                            onTextChange = { onUpdateChecklistItemText(item.id, it) },
                            onRemove = { onRemoveChecklistItem(item.id) },
                        )
                    }
                }
            }

            val activeRecording = voiceRecording?.takeIf { it.isRecording && it.noteId == note.id }
            if (activeRecording != null) {
                item(key = "voice-recording-banner") {
                    VoiceRecordingBanner(
                        recording = activeRecording,
                        onStopAndSave = onToggleVoiceRecording,
                        onCancel = onCancelVoiceRecording,
                    )
                }
            }

            if (!voiceStatusMessage.isNullOrBlank()) {
                item(key = "voice-status-banner") {
                    VoiceStatusBanner(
                        message = voiceStatusMessage,
                        onDismiss = onDismissVoiceStatus,
                    )
                }
            }

            if (note.showsBodyEditor) {
                item(key = "body") {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (note.body.isEmpty()) {
                            Text(
                                text = NotesScreenControl.BODY.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            )
                        }
                        BasicTextField(
                            value = note.body,
                            onValueChange = onUpdateBody,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = NotesScreenControl.BODY.label }
                                .onGloballyPositioned { onControlPlaced(NotesScreenControl.BODY, it) },
                        )
                    }
                }
            }

            if (note.voiceClips.isNotEmpty()) {
                item(key = "voice-clips-header") {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    )
                    Text(
                        text = if (note.voiceClips.size == 1) {
                            "Voice recording (1)"
                        } else {
                            "Voice recordings (${note.voiceClips.size})"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                items(note.voiceClips, key = { "voice-${it.id}" }) { clip ->
                    VoiceClipCard(
                        clip = clip,
                        playback = voicePlayback,
                        isTranscribing = transcribingClipId == clip.id,
                        onTogglePlay = { onTogglePlayVoiceClip(clip) },
                        onSeek = { positionMs -> onSeekVoiceClip(clip.id, positionMs) },
                        onTranscribe = { onTranscribeVoiceClip(clip.id) },
                        onDelete = { onDeleteVoiceClip(clip.id) },
                    )
                }
            }
        }
    }

    val ready = editor.readyAnalysis
    if (ready != null) {
        val alphaAnalysis = ready.result
        ModalBottomSheet(
            onDismissRequest = onDismissAlphaAnalysis,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            val cover = remember(editor.visit, ready) { NotesScreenCover.Analysis(editor.visit, ready) }
            NotesCover(cover, onCoverChanged)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "Alpha · ${alphaAnalysis.modelLabel}",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismissAlphaAnalysis,
                        modifier = Modifier.onGloballyPositioned { onCoverControlPlaced(cover, it) },
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = cover.close.label)
                    }
                }
                Text(
                    text = alphaAnalysis.summary,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (alphaAnalysis.actionItems.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        alphaAnalysis.actionItems.forEach { item ->
                            Text(
                                text = "• $item",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    FilledTonalButton(onClick = onAppendAlphaAnalysis) {
                        Text("Append to note")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    if (showMoveSheet) {
        MoveToFolderBottomSheet(
            note = note,
            folders = folders,
            folderCounts = folderCounts,
            onDismiss = { showMoveSheet = false },
            onSelectDestination = { targetFolderId ->
                onMoveNoteToFolder(targetFolderId)
                showMoveSheet = false
            },
            onCreateFolderAndMove = { folderName ->
                val created = onCreateFolder(folderName)
                if (created != null) {
                    onMoveNoteToFolder(created.id)
                    showMoveSheet = false
                    true
                } else {
                    false
                }
            },
        )
    }
}

@Composable
private fun FolderFilterChipStrip(
    folders: List<NoteFolder>,
    selectedFolderId: String?,
    totalNoteCount: Int,
    folderCounts: Map<String, Int>,
    onSelectAll: () -> Unit,
    onSelectFolder: (String) -> Unit,
    onCreateFolderClick: () -> Unit,
    onRenameFolderClick: (NoteFolder) -> Unit,
    onDeleteFolderClick: (NoteFolder) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "folder-chip-all") {
            val allSelected = selectedFolderId == null
            FolderPillChip(
                label = if (folders.isNotEmpty() && totalNoteCount > 0) "All ($totalNoteCount)" else "All",
                selected = allSelected,
                leadingIcon = null,
                onClick = onSelectAll,
            )
        }
        items(folders, key = { "folder-chip-${it.id}" }) { folder ->
            val selected = selectedFolderId == folder.id
            val count = folderCounts[folder.id] ?: 0
            val label = if (count > 0) "${folder.name} ($count)" else folder.name
            var manageMenuOpen by remember(folder.id) { mutableStateOf(false) }
            Box {
                FolderPillChip(
                    label = label,
                    selected = selected,
                    leadingIcon = if (selected) Icons.Rounded.Folder else Icons.Outlined.Folder,
                    onClick = { onSelectFolder(folder.id) },
                    trailingAction = if (selected) {
                        {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .clickable { manageMenuOpen = true }
                                    .semantics { contentDescription = "Manage ${folder.name} folder" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
                DropdownMenu(
                    expanded = manageMenuOpen,
                    onDismissRequest = { manageMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        text = { Text("Rename folder") },
                        onClick = {
                            manageMenuOpen = false
                            onRenameFolderClick(folder)
                        },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                        text = { Text("Delete folder") },
                        onClick = {
                            manageMenuOpen = false
                            onDeleteFolderClick(folder)
                        },
                    )
                }
            }
        }
        if (folders.size < NoteFolderRules.MAX_FOLDERS) {
            item(key = "folder-chip-new") {
                FolderPillChip(
                    label = "New folder",
                    selected = false,
                    leadingIcon = Icons.Outlined.CreateNewFolder,
                    onClick = onCreateFolderClick,
                )
            }
        }
    }
}

@Composable
private fun FolderPillChip(
    label: String,
    selected: Boolean,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector?,
    onClick: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .semantics { this.selected = selected },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(
                start = 12.dp,
                end = if (trailingAction != null) 8.dp else 12.dp,
                top = 7.dp,
                bottom = 7.dp,
            ),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingAction != null) {
                trailingAction()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToFolderBottomSheet(
    note: NoteEntry,
    folders: List<NoteFolder>,
    folderCounts: Map<String, Int>,
    onDismiss: () -> Unit,
    onSelectDestination: (String?) -> Unit,
    onCreateFolderAndMove: (String) -> Boolean,
) {
    var showInlineCreate by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Move to folder",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (folders.size < NoteFolderRules.MAX_FOLDERS) {
                    TextButton(onClick = { showInlineCreate = true }) {
                        Icon(
                            imageVector = Icons.Outlined.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("New folder")
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "move-dest-none") {
                    val isSelected = note.folderId == null
                    MoveFolderDestinationRow(
                        label = if (note.folderId == null) "No folder" else "Remove from folder",
                        countLabel = null,
                        selected = isSelected,
                        icon = Icons.Outlined.FolderOff,
                        onClick = { onSelectDestination(null) },
                    )
                }
                items(folders, key = { "move-dest-${it.id}" }) { folder ->
                    val isSelected = note.folderId == folder.id
                    val count = folderCounts[folder.id] ?: 0
                    val countLabel = if (count == 1) "1 note" else "$count notes"
                    MoveFolderDestinationRow(
                        label = folder.name,
                        countLabel = countLabel,
                        selected = isSelected,
                        icon = if (isSelected) Icons.Rounded.Folder else Icons.Outlined.Folder,
                        onClick = { onSelectDestination(folder.id) },
                    )
                }
            }

            if (folders.isEmpty()) {
                Text(
                    text = "Create a folder to organize your notes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    if (showInlineCreate) {
        FolderNameDialog(
            title = "New folder",
            confirmLabel = "Create & move",
            initialName = "",
            existingFolders = folders,
            excludingFolderId = null,
            onDismiss = { showInlineCreate = false },
            onConfirm = { name ->
                if (onCreateFolderAndMove(name)) {
                    showInlineCreate = false
                }
            },
        )
    }
}

@Composable
private fun MoveFolderDestinationRow(
    label: String,
    countLabel: String?,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!countLabel.isNullOrBlank()) {
                    Text(
                        text = countLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Current folder",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun FolderNameDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    existingFolders: List<NoteFolder>,
    excludingFolderId: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(initialName) { mutableStateOf(initialName) }
    val normalized = NoteFolderRules.normalizeName(draft)
    val isDuplicate = normalized != null && existingFolders.any { folder ->
        folder.id != excludingFolderId &&
            NoteFolderRules.canonicalNameKey(folder.name) == NoteFolderRules.canonicalNameKey(normalized)
    }
    val tooLong = draft.trim().length > NoteFolderRules.MAX_NAME_LENGTH
    val errorText = when {
        tooLong -> "Folder name must be ${NoteFolderRules.MAX_NAME_LENGTH} characters or fewer."
        isDuplicate -> "A folder with this name already exists."
        else -> null
    }
    val canSubmit = normalized != null && !isDuplicate

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { next ->
                        if (next.length <= NoteFolderRules.MAX_NAME_LENGTH + 8) {
                            draft = next
                        }
                    },
                    singleLine = true,
                    isError = errorText != null,
                    placeholder = { Text("Folder name") },
                    supportingText = {
                        Text(errorText ?: "${draft.trim().length}/${NoteFolderRules.MAX_NAME_LENGTH}")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            FilledTonalButton(
                onClick = { if (canSubmit) onConfirm(draft) },
                enabled = canSubmit,
            ) {
                Text(confirmLabel)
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
private fun DeleteFolderConfirmDialog(
    folder: NoteFolder,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Delete \"${folder.name}\"?") },
        text = {
            Text("Notes in this folder will stay in All notes.")
        },
        confirmButton = {
            TextButton(onClick = onConfirmDelete) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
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
private fun NotesCover(cover: NotesScreenCover, onCoverChanged: (NotesScreenCover, Boolean) -> Unit) {
    DisposableEffect(cover, onCoverChanged) {
        onCoverChanged(cover, true)
        onDispose { onCoverChanged(cover, false) }
    }
}

@Composable
private fun ChecklistEditorRow(
    item: ChecklistItem,
    index: Int,
    onControlPlaced: (NotesScreenControl, LayoutCoordinates) -> Unit,
    onToggle: () -> Unit,
    onTextChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = item.checked,
            onCheckedChange = { onToggle() },
            modifier = Modifier
                .semantics { contentDescription = checklistToggleLabel(index, item.checked) }
                .onGloballyPositioned { onControlPlaced(NotesScreenControl.ChecklistToggle(item.id, item.checked), it) },
        )
        Box(modifier = Modifier.weight(1f)) {
            if (item.text.isEmpty()) {
                Text(
                    text = "List item",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                )
            }
            BasicTextField(
                value = item.text,
                onValueChange = onTextChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = if (item.checked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = checklistItemLabel(index) }
                    .onGloballyPositioned { onControlPlaced(NotesScreenControl.ChecklistField(item.id), it) },
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove item",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun VoiceRecordingBanner(
    recording: VoiceRecordingUiState,
    onStopAndSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val activeRed = Color(0xFFEF4444)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, activeRed.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(activeRed),
                    )
                    Text(
                        text = "Recording voice note",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = NotesTranscriptionCodec.formatDuration(recording.elapsedMs),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = activeRed,
                )
            }

            VoiceWaveformStrip(
                levels = recording.levels,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel) {
                    Text("Discard")
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(onClick = onStopAndSave) {
                    Icon(
                        imageVector = Icons.Rounded.StopCircle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save clip")
                }
            }
        }
    }
}

@Composable
private fun VoiceWaveformStrip(
    levels: List<Float>,
    modifier: Modifier = Modifier,
) {
    val barCount = 32
    val samples = remember(levels) {
        if (levels.size >= barCount) {
            levels.takeLast(barCount)
        } else {
            List(barCount - levels.size) { 0.1f } + levels
        }
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        samples.forEach { level ->
            val heightFraction = level.coerceIn(0.12f, 1f)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height((24f * heightFraction).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f + 0.65f * heightFraction)),
            )
        }
    }
}

@Composable
private fun VoiceStatusBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss status",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun VoiceClipCard(
    clip: VoiceNoteClip,
    playback: VoicePlaybackUiState,
    isTranscribing: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onTranscribe: () -> Unit,
    onDelete: () -> Unit,
) {
    val isActiveClip = playback.clipId == clip.id
    val isPlaying = isActiveClip && playback.isPlaying
    val effectiveDuration = if (isActiveClip && playback.durationMs > 0L) playback.durationMs else clip.durationMs
    val currentPosition = if (isActiveClip) playback.positionMs.coerceIn(0L, effectiveDuration.coerceAtLeast(1L)) else 0L
    val sliderFraction = (currentPosition.toFloat() / effectiveDuration.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onTogglePlay),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause voice note" else "Play voice note",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Slider(
                        value = sliderFraction,
                        onValueChange = { fraction ->
                            onSeek((fraction * effectiveDuration.coerceAtLeast(1L)).toLong())
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = NotesTranscriptionCodec.formatDuration(currentPosition),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = NotesTranscriptionCodec.formatDuration(effectiveDuration),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete voice note",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (clip.transcript.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Transcript",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = clip.transcript,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onTranscribe,
                    enabled = !isTranscribing,
                ) {
                    if (isTranscribing) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Transcribing...")
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (clip.transcript.isBlank()) "Transcribe" else "Re-transcribe")
                    }
                }
            }
        }
    }
}
