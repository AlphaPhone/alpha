package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.showsGroup
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.AlphaSearchTriggerPill
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.rememberOwnerIme
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed as staggeredItemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val NOTES_DOCK_CLEARANCE = 104.dp

@Immutable
private data class NotesPalette(
    val dark: Boolean,
    val background: Color,
    val elevated: Color,
    val pillFill: Color,
    val border: Color,
    val divider: Color,
    val foreground: Color,
    val muted: Color,
    val faint: Color,
    val accent: Color,
    val onAccent: Color,
    val danger: Color,
)

@Composable
private fun rememberNotesPalette(): NotesPalette {
    val darkTheme = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return remember(darkTheme) {
        if (darkTheme) {
            NotesPalette(
                dark = true,
                background = Color(0xFF000000),
                elevated = Color(0xFF141414),
                pillFill = Color(0xFF1A1A1A),
                border = Color(0xFF262626),
                divider = Color(0xFF1F1F1F),
                foreground = Color(0xFFFFFFFF),
                muted = Color(0xFFA3A3A3),
                faint = Color(0xFF969696),
                accent = Color(0xFF0000FF),
                onAccent = Color(0xFFFFFFFF),
                danger = Color(0xFFFF737B),
            )
        } else {
            NotesPalette(
                dark = false,
                background = Color(0xFFFFFFFF),
                elevated = Color(0xFFF7F7F7),
                pillFill = Color(0xFFF2F2F2),
                border = Color(0xFFE5E5E5),
                divider = Color(0xFFEBEBEB),
                foreground = Color(0xFF000000),
                muted = Color(0xFF5D5D5D),
                faint = Color(0xFF696969),
                accent = Color(0xFF0000FF),
                onAccent = Color(0xFFFFFFFF),
                danger = Color(0xFFB4232C),
            )
        }
    }
}

private fun resolveTintColor(tint: NoteTint, palette: NotesPalette, forCard: Boolean = false): Color {
    return when (tint) {
        NoteTint.DEFAULT -> if (forCard) palette.elevated else palette.background
        NoteTint.SAGE -> if (palette.dark) Color(0xFF15211B) else Color(0xFFEDF6F0)
        NoteTint.SAND -> if (palette.dark) Color(0xFF211D14) else Color(0xFFFBF6E6)
        NoteTint.MIST -> if (palette.dark) Color(0xFF141D28) else Color(0xFFEEF3FC)
        NoteTint.TERRACOTTA -> if (palette.dark) Color(0xFF241817) else Color(0xFFFCEEEB)
    }
}

private fun resolveTintSwatchDot(tint: NoteTint, palette: NotesPalette): Color {
    return when (tint) {
        NoteTint.DEFAULT -> if (palette.dark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)
        NoteTint.SAGE -> if (palette.dark) Color(0xFF264032) else Color(0xFFCFEAD7)
        NoteTint.SAND -> if (palette.dark) Color(0xFF42371F) else Color(0xFFF5E6B8)
        NoteTint.MIST -> if (palette.dark) Color(0xFF22354D) else Color(0xFFCCE0FA)
        NoteTint.TERRACOTTA -> if (palette.dark) Color(0xFF472926) else Color(0xFFF6CFCB)
    }
}

private fun compactEditedLabel(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return "Just now"
    return when {
        clean.equals("Edited just now", ignoreCase = true) -> "Just now"
        clean.startsWith("Edited ", ignoreCase = true) -> clean.removePrefix("Edited ").removePrefix("edited ")
        else -> clean
    }
}

private fun noteDisplayTitle(note: NoteEntry): String {
    val cleanTitle = note.title.trim()
    if (cleanTitle.isNotEmpty()) return cleanTitle
    val firstBodyLine = note.body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    if (!firstBodyLine.isNullOrBlank()) return firstBodyLine
    val firstChecklist = note.checklist.firstOrNull { it.text.isNotBlank() }?.text?.trim()
    if (!firstChecklist.isNullOrBlank()) return firstChecklist
    val firstTranscript = note.voiceClips.firstOrNull { it.transcript.isNotBlank() }?.transcript?.trim()
    if (!firstTranscript.isNullOrBlank()) return firstTranscript
    if (note.voiceClips.isNotEmpty()) return "Voice note"
    return "Untitled"
}

private fun notePreviewSnippet(note: NoteEntry): String {
    val hasExplicitTitle = note.title.trim().isNotEmpty()
    if (note.body.isNotBlank()) {
        val lines = note.body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val previewLines = if (hasExplicitTitle) lines else lines.drop(1)
        val joined = previewLines.joinToString(" ")
        if (joined.isNotBlank()) return joined
    }
    if (note.checklist.isNotEmpty()) {
        val items = (note.uncheckedItems + note.checkedItems).map { it.text.trim() }.filter { it.isNotEmpty() }
        val previewItems = if (hasExplicitTitle) items else items.drop(1)
        if (previewItems.isNotEmpty()) return previewItems.joinToString(", ")
    }
    val transcript = note.voiceClips.firstOrNull { it.transcript.isNotBlank() }?.transcript?.trim()
    if (!transcript.isNullOrBlank() && hasExplicitTitle) return transcript
    if (note.voiceClips.isNotEmpty()) {
        val totalMs = note.voiceClips.sumOf { it.durationMs }
        val countLabel = if (note.voiceClips.size == 1) "Voice recording" else "${note.voiceClips.size} voice recordings"
        return "$countLabel (${NotesTranscriptionCodec.formatDuration(totalMs)})"
    }
    return "No additional text"
}

@Composable
internal fun NotesScreen(
    uiState: NotesUiState,
    onSwitchStorage: () -> Unit,
    accountSelected: Boolean,
    accountAvailable: Boolean,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onListModeChange: (NotesListMode) -> Unit,
    onListCoverChanged: (NotesListCover, Boolean) -> Unit,
    onToggleLayoutMode: () -> Unit,
    onOpenNote: (String) -> Unit,
    onCreateNote: () -> Unit,
    onCreateVoiceNote: () -> Unit = onCreateNote,
    onCloseEditor: () -> Unit,
    onEditorMenuChange: (Boolean) -> Unit,
    onControlPlaced: (NotesScreenControl, NotesEditorVisit?, LayoutCoordinates?, () -> Boolean) -> Unit,
    onListPlaced: (LayoutCoordinates) -> Unit,
    onSnackbarPlaced: (LayoutCoordinates) -> Unit,
    onCoverChanged: (NotesScreenCover, Boolean) -> Unit,
    onCoverControlPlaced: (NotesScreenCover, LayoutCoordinates) -> Unit,
    onUpdateTitle: (String, String) -> Unit,
    onUpdateBody: (String, String) -> Unit,
    onDictateBody: (() -> Unit)? = null,
    onTogglePin: (String) -> Unit,
    onPrepareShare: (NoteEntry) -> NoteEntry? = { it },
    onSetTint: (String, NoteTint) -> Unit,
    onToggleChecklistItem: (String, String) -> Unit,
    onAddChecklistItem: (String) -> Unit,
    onUpdateChecklistItemText: (String, String, String) -> Unit,
    onRemoveChecklistItem: (String, String) -> Unit,
    onClearCompletedChecklist: (String) -> Unit = {},
    onAddToChecklist: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onKeepAsNew: (NoteEntry) -> Unit,
    onUndoDelete: () -> Unit = {},
    onDismissUndoDelete: () -> Unit = {},
    onRestoreTrashedNote: (String, String) -> Unit = { _, _ -> },
    onConfirmErase: (NotesTrashReview) -> Unit = {},
    onAskAlpha: (NotesEditorVisit) -> Unit,
    onDismissAlphaAnalysis: (NotesAnalysis.Ready) -> Unit,
    onAppendAlphaAnalysis: (NotesAnalysis.Ready) -> Unit,
    onToggleVoiceRecording: (String) -> Unit = {},
    onRecordingAction: (VoiceRecordingUiState, RecordingAction) -> Unit = { _, _ -> },
    meter: ((VoiceRecordingUiState) -> VoiceRecordingUiState?)? = null,
    onTogglePlayVoiceClip: (VoiceNoteClip) -> Unit = {},
    onSeekVoiceClip: (String, Long) -> Unit = { _, _ -> },
    onTranscribeVoiceClip: (String, String) -> Unit = { _, _ -> },
    onAddTranscript: (NoteEntry, VoiceNoteClip, NotesEditorVisit) -> Unit = { _, _, _ -> },
    onDeleteVoiceClip: (String, String) -> Unit = { _, _ -> },
    onDismissVoiceStatus: () -> Unit = {},
    onSelectFolder: (String?) -> Unit = {},
    onMoveSheetChange: (String?) -> Unit,
    onCreateFolder: (String) -> NoteFolder? = { null },
    onRenameFolder: (String, String) -> NoteFolder? = { _, _ -> null },
    onDeleteFolder: (String) -> Boolean = { false },
    onMoveNoteToFolder: (String, String?) -> Boolean = { _, _ -> false },
) {
    val palette = rememberNotesPalette()
    val editingNote = uiState.editingNote
    val editor = uiState.editor
    val folderCounts = remember(uiState.notes) { NotesOrganizer.folderNoteCounts(uiState.notes) }
    if (editingNote == null || editor == null) {
        NotesHomeScreen(
            uiState = uiState,
            onSwitchStorage = onSwitchStorage,
            accountSelected = accountSelected,
            accountAvailable = accountAvailable,
            palette = palette,
            folderCounts = folderCounts,
            onSearchChange = onSearchChange,
            onSearchPillPlaced = onSearchPillPlaced,
            onListModeChange = onListModeChange,
            onListCoverChanged = onListCoverChanged,
            onToggleLayoutMode = onToggleLayoutMode,
            onOpenNote = onOpenNote,
            onToggleChecklistItem = onToggleChecklistItem,
            onCreateNote = onCreateNote,
            onCreateVoiceNote = onCreateVoiceNote,
            onDeleteNote = onDeleteNote,
            onUndoDelete = onUndoDelete,
            onDismissUndoDelete = onDismissUndoDelete,
            onRestoreTrashedNote = onRestoreTrashedNote,
            onConfirmErase = onConfirmErase,
            onSelectFolder = onSelectFolder,
            onCreateFolder = onCreateFolder,
            onRenameFolder = onRenameFolder,
            onDeleteFolder = onDeleteFolder,
            onOpenMoveSheet = onMoveSheetChange,
            onListControlPlaced = { control, coordinates -> onControlPlaced(control, null, coordinates) { true } },
            onListPlaced = onListPlaced,
            onSnackbarPlaced = onSnackbarPlaced,
            onListRowPlaced = { row, coordinates, current -> onControlPlaced(row, null, coordinates, current) },
        )
    } else {
        key(editor.visit) {
            val ready = editor.readyAnalysis
            NoteEditorScreen(
                note = editingNote,
                editor = editor,
                palette = palette,
                folders = uiState.folders,
                voiceRecording = uiState.voiceRecording,
                voicePlayback = uiState.voicePlayback,
                transcribingClipId = uiState.transcribingClipId,
                retryTranscription = uiState.retryTranscription,
                onAddTranscript = onAddTranscript,
                voiceStatusMessage = uiState.voiceStatusMessage,
                onOverflowChange = onEditorMenuChange,
                reportControl = { control, coordinates, current -> onControlPlaced(control, editor.visit, coordinates, current) },
                onCoverChanged = onCoverChanged,
                onCoverControlPlaced = onCoverControlPlaced,
                onBack = onCloseEditor,
                onUpdateTitle = { onUpdateTitle(editingNote.id, it) },
                onUpdateBody = { onUpdateBody(editingNote.id, it) },
                onDictateBody = onDictateBody,
                onTogglePin = { onTogglePin(editingNote.id) },
                onPrepareShare = onPrepareShare,
                onSetTint = { onSetTint(editingNote.id, it) },
                onToggleChecklistItem = { itemId -> onToggleChecklistItem(editingNote.id, itemId) },
                onAddChecklistItem = { onAddChecklistItem(editingNote.id) },
                onUpdateChecklistItemText = { itemId, text -> onUpdateChecklistItemText(editingNote.id, itemId, text) },
                onRemoveChecklistItem = { itemId -> onRemoveChecklistItem(editingNote.id, itemId) },
                onClearCompletedChecklist = { onClearCompletedChecklist(editingNote.id) },
                onAddToChecklist = { onAddToChecklist(editingNote.id) },
                onDeleteNote = { onDeleteNote(editingNote.id) },
                onKeepAsNew = if (editingNote.id in uiState.deletedElsewhere) ({ onKeepAsNew(editingNote) }) else null,
                onOpenMoveSheet = { onMoveSheetChange(editingNote.id) },
                onAskAlpha = { onAskAlpha(editor.visit) },
                onDismissAlphaAnalysis = { ready?.let(onDismissAlphaAnalysis) },
                onAppendAlphaAnalysis = { ready?.let(onAppendAlphaAnalysis) },
                onToggleVoiceRecording = { onToggleVoiceRecording(editingNote.id) },
                onRecordingAction = onRecordingAction,
                meter = meter,
                onTogglePlayVoiceClip = onTogglePlayVoiceClip,
                onSeekVoiceClip = onSeekVoiceClip,
                onTranscribeVoiceClip = { clipId -> onTranscribeVoiceClip(editingNote.id, clipId) },
                onDeleteVoiceClip = { clipId -> onDeleteVoiceClip(editingNote.id, clipId) },
                onDismissVoiceStatus = onDismissVoiceStatus,
            )
        }
    }
    val move = uiState.moveSheet
    val moving = uiState.movingNote
    if (move != null && moving != null) {
        key(move) {
            fun selectDestination(folderId: String?) {
                onMoveNoteToFolder(moving.id, folderId)
                onMoveSheetChange(null)
            }
            MoveToFolderBottomSheet(
                note = moving,
                palette = palette,
                folders = uiState.folders,
                folderCounts = folderCounts,
                onDismiss = { onMoveSheetChange(null) },
                onSelectDestination = ::selectDestination,
                onCreateFolderAndMove = { name ->
                    onCreateFolder(name)?.let { selectDestination(it.id) } != null
                },
                onDrawn = { creating ->
                    NotesListCoverEffect(if (creating) NotesListCover.BLOCKED else move, onListCoverChanged)
                },
                onClosePlaced = { onControlPlaced(NotesScreenControl.CLOSE_MOVE, editor?.visit, it) { true } },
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

internal enum class NotesHomeBackAction {
    CLEAR_SELECTION,
    CLOSE_SEARCH,
    PASS_THROUGH,
}

internal fun resolveNotesHomeBackAction(
    isSelecting: Boolean,
    searchExpanded: Boolean,
    searchQuery: String,
): NotesHomeBackAction = when {
    isSelecting -> NotesHomeBackAction.CLEAR_SELECTION
    searchExpanded || searchQuery.isNotEmpty() -> NotesHomeBackAction.CLOSE_SEARCH
    else -> NotesHomeBackAction.PASS_THROUGH
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotesHomeScreen(
    uiState: NotesUiState,
    onSwitchStorage: () -> Unit,
    accountSelected: Boolean,
    accountAvailable: Boolean,
    palette: NotesPalette,
    folderCounts: Map<String, Int>,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onListModeChange: (NotesListMode) -> Unit,
    onListCoverChanged: (NotesListCover, Boolean) -> Unit,
    onToggleLayoutMode: () -> Unit,
    onOpenNote: (String) -> Unit,
    onToggleChecklistItem: (String, String) -> Unit,
    onCreateNote: () -> Unit,
    onCreateVoiceNote: () -> Unit,
    onDeleteNote: (String) -> Unit,
    onUndoDelete: () -> Unit,
    onDismissUndoDelete: () -> Unit,
    onRestoreTrashedNote: (String, String) -> Unit,
    onConfirmErase: (NotesTrashReview) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onCreateFolder: (String) -> NoteFolder?,
    onRenameFolder: (String, String) -> NoteFolder?,
    onDeleteFolder: (String) -> Boolean,
    onOpenMoveSheet: (String) -> Unit,
    onListControlPlaced: (NotesScreenControl, LayoutCoordinates) -> Unit,
    onListPlaced: (LayoutCoordinates) -> Unit,
    onSnackbarPlaced: (LayoutCoordinates) -> Unit,
    onListRowPlaced: (NotesScreenControl, LayoutCoordinates?, () -> Boolean) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val selecting = uiState.listMode as? NotesListMode.Selecting
    val isSelecting = selecting != null
    val selectedIds = selecting?.ids.orEmpty()
    fun listPlacement(control: NotesScreenControl) = Modifier.onGloballyPositioned { onListControlPlaced(control, it) }
    fun toggleSelection(id: String) {
        onListModeChange(NotesListMode.Selecting(if (id in selectedIds) selectedIds - id else selectedIds + id))
    }
    var renamingFolder by remember { mutableStateOf<NoteFolder?>(null) }
    var deletingFolder by remember { mutableStateOf<NoteFolder?>(null) }

    val searchExpanded = uiState.listMode == NotesListMode.SEARCH
    val showSearchBar = searchExpanded || uiState.searchQuery.isNotEmpty()
    val homeBackAction = resolveNotesHomeBackAction(
        isSelecting = isSelecting,
        searchExpanded = searchExpanded,
        searchQuery = uiState.searchQuery,
    )
    BackHandler(enabled = homeBackAction != NotesHomeBackAction.PASS_THROUGH) {
        when (homeBackAction) {
            NotesHomeBackAction.CLEAR_SELECTION -> onListModeChange(NotesListMode.LIST)
            NotesHomeBackAction.CLOSE_SEARCH -> {
                if (uiState.searchQuery.isNotEmpty()) {
                    onSearchChange("")
                }
                onListModeChange(NotesListMode.LIST)
            }
            NotesHomeBackAction.PASS_THROUGH -> Unit
        }
    }
    if (renamingFolder != null || deletingFolder != null) {
        NotesListCoverEffect(NotesListCover.BLOCKED, onListCoverChanged)
    }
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
    val hasVisibleNotes = partitions.hasVisibleNotes
    val pinnedCount by rememberUpdatedState(partitions.pinned.size)
    fun lazyCardIndex(position: Int) = when {
        pinnedCount == 0 -> position - 1
        position <= pinnedCount -> position
        else -> position + 1
    }

    LaunchedEffect(hasVisibleNotes) {
        if (!hasVisibleNotes && isSelecting) {
            onListModeChange(NotesListMode.LIST)
        }
    }

    Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = NOTES_DOCK_CLEARANCE)
                    .onGloballyPositioned(onSnackbarPlaced),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = palette.elevated,
                    contentColor = palette.foreground,
                    actionColor = palette.foreground,
                    shape = RoundedCornerShape(14.dp),
                )
            }
        },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                when {
                    selecting != null -> {
                        NotesListCoverEffect(selecting, onListCoverChanged)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (selectedIds.isEmpty()) {
                                    "Select notes"
                                } else {
                                    "${selectedIds.size} selected"
                                },
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.foreground,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                IconButton(
                                    enabled = selectedIds.isNotEmpty(),
                                    onClick = {
                                        val targets = selectedIds.toList()
                                        onListModeChange(NotesListMode.LIST)
                                        targets.forEach(onDeleteNote)
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "Delete selected notes",
                                        tint = if (selectedIds.isNotEmpty()) palette.danger else palette.faint,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                TextButton(
                                    onClick = { onListModeChange(NotesListMode.LIST) },
                                    modifier = listPlacement(NotesScreenControl.DONE),
                                ) {
                                    Text(
                                        text = NotesScreenControl.DONE.label,
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.foreground,
                                    )
                                }
                            }
                        }
                    }

                    uiState.showsSearch -> {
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
                                leadingContent = {
                                    IconButton(onClick = { onListModeChange(NotesListMode.LIST) }) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = NotesScreenControl.CLOSE_SEARCH.label,
                                            tint = palette.foreground,
                                            modifier = Modifier.onGloballyPositioned {
                                                onListControlPlaced(NotesScreenControl.CLOSE_SEARCH, it)
                                            }.size(21.dp),
                                        )
                                    }
                                },
                            )
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (uiState.notes.isNotEmpty()) {
                                AlphaSearchTriggerPill(
                                    placeholder = NOTES_SEARCH_LABEL,
                                    containerColor = palette.pillFill,
                                    contentColor = palette.muted,
                                    onClick = { onListModeChange(NotesListMode.SEARCH) },
                                    accessibilityLabel = NotesScreenControl.SEARCH.label,
                                    modifier = Modifier.weight(1f).onGloballyPositioned {
                                        onListControlPlaced(NotesScreenControl.SEARCH, it)
                                    },
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }

                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(palette.pillFill)
                                    .clickable(onClick = onCreateVoiceNote)
                                    .semantics { contentDescription = "Record voice note" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = null,
                                    tint = palette.foreground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(palette.accent)
                                    .clickable(onClick = onCreateNote)
                                    .semantics { contentDescription = NotesScreenControl.NEW_NOTE.label }
                                    .onGloballyPositioned { onListControlPlaced(NotesScreenControl.NEW_NOTE, it) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = palette.onAccent,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }

                                Box {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable { onListModeChange(NotesListMode.OPTIONS) }
                                            .semantics { contentDescription = NotesScreenControl.LIST_OPTIONS.label }
                                            .onGloballyPositioned { onListControlPlaced(NotesScreenControl.LIST_OPTIONS, it) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreHoriz,
                                            contentDescription = null,
                                            tint = palette.foreground,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }

                                    DropdownMenu(
                                        expanded = uiState.listMode == NotesListMode.OPTIONS,
                                        onDismissRequest = { onListModeChange(NotesListMode.LIST) },
                                        containerColor = palette.elevated,
                                        shape = RoundedCornerShape(16.dp),
                                        border = BorderStroke(1.dp, palette.border),
                                        shadowElevation = 6.dp,
                                    ) {
                                        NotesListCoverEffect(NotesListMode.OPTIONS, onListCoverChanged)
                                        if (hasVisibleNotes) {
                                            NotesOverflowMenuItem(
                                                label = NotesScreenControl.SELECT.label,
                                                modifier = listPlacement(NotesScreenControl.SELECT),
                                                icon = Icons.Outlined.CheckBox,
                                                palette = palette,
                                                onClick = { onListModeChange(NotesListMode.Selecting()) },
                                            )
                                        }
                                        if (uiState.folders.size < NoteFolderRules.MAX_FOLDERS) {
                                            NotesOverflowMenuItem(
                                                label = NotesScreenControl.NEW_FOLDER.label,
                                                modifier = listPlacement(NotesScreenControl.NEW_FOLDER),
                                                icon = Icons.Outlined.CreateNewFolder,
                                                palette = palette,
                                                onClick = { onListModeChange(NotesListMode.NewFolder()) },
                                            )
                                        }
                                        val trashedCount = uiState.trashedNotes.size
                                        NotesOverflowMenuItem(
                                            label = if (trashedCount > 0) {
                                                "Recently deleted ($trashedCount)"
                                            } else {
                                                NotesScreenControl.TRASH.label
                                            },
                                            modifier = listPlacement(NotesScreenControl.TRASH),
                                            icon = Icons.Outlined.DeleteOutline,
                                            palette = palette,
                                            onClick = { onListModeChange(NotesListMode.TRASH) },
                                        )
                                        val activeFolder = uiState.selectedFolder
                                        if (activeFolder != null) {
                                            HorizontalDivider(
                                                thickness = 0.5.dp,
                                                color = palette.divider,
                                                modifier = Modifier.padding(vertical = 4.dp),
                                            )
                                            NotesOverflowMenuItem(
                                                label = "Rename folder",
                                                icon = Icons.Outlined.Edit,
                                                palette = palette,
                                                onClick = {
                                                    onListModeChange(NotesListMode.LIST)
                                                    renamingFolder = activeFolder
                                                },
                                            )
                                            NotesOverflowMenuItem(
                                                label = "Delete folder",
                                                icon = Icons.Outlined.FolderOff,
                                                palette = palette,
                                                destructive = true,
                                                onClick = {
                                                    onListModeChange(NotesListMode.LIST)
                                                    deletingFolder = activeFolder
                                                },
                                            )
                                        }
                                        if (hasVisibleNotes) {
                                            HorizontalDivider(
                                                thickness = 0.5.dp,
                                                color = palette.divider,
                                                modifier = Modifier.padding(vertical = 4.dp),
                                            )
                                            val layout = NotesScreenControl.Layout(uiState.isGridMode)
                                            NotesOverflowMenuItem(
                                                label = layout.label,
                                                modifier = listPlacement(layout),
                                                icon = if (uiState.isGridMode) Icons.Outlined.ViewAgenda else Icons.Outlined.GridView,
                                                palette = palette,
                                                onClick = onToggleLayoutMode,
                                            )
                                        }
                                        HorizontalDivider(
                                            thickness = 0.5.dp,
                                            color = palette.divider,
                                            modifier = Modifier.padding(vertical = 4.dp),
                                        )
                                        NotesOverflowMenuItem(
                                            label = when {
                                                accountSelected -> "Phone notes"
                                                accountAvailable -> "Account notes"
                                                else -> "Connect to Alpha"
                                            },
                                            icon = Icons.Outlined.Description,
                                            palette = palette,
                                            onClick = {
                                                onListModeChange(NotesListMode.LIST)
                                                onSwitchStorage()
                                            },
                                        )
                                    }
                                }
                        }
                    }
                }

                if (!isSelecting && uiState.folders.isNotEmpty()) {
                    val activeFolder = uiState.selectedFolder
                    if (activeFolder != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.pillFill,
                                border = BorderStroke(0.5.dp, palette.border),
                                modifier = listPlacement(NotesScreenControl.CLEAR_FOLDER)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { onSelectFolder(null) },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = activeFolder.name,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = NotesScreenControl.CLEAR_FOLDER.label,
                                        tint = palette.muted,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        val chips = rememberLazyListState()
                        LazyRow(
                            state = chips,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            itemsIndexed(uiState.folders, key = { _, folder -> folder.id }) { index, folder ->
                                val chip = NotesScreenControl.FolderChip(folder.id, index + 1)
                                val count = folderCounts[folder.id] ?: 0
                                val label = if (count > 0) "${folder.name} ($count)" else folder.name
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = palette.pillFill,
                                    border = BorderStroke(0.5.dp, palette.border),
                                    modifier = Modifier
                                        .onGloballyPositioned { coordinates ->
                                            onListRowPlaced(chip, coordinates) { chips.showsItem(folder.id, index) }
                                        }
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { onSelectFolder(folder.id) },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Folder,
                                            contentDescription = null,
                                            tint = palette.muted,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = label,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.foreground,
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
        },
    ) { innerPadding ->
        if (!hasVisibleNotes) {
            val activeFolder = uiState.selectedFolder
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .padding(bottom = NOTES_DOCK_CLEARANCE, start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.weight(0.38f))
                Icon(
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                    tint = palette.faint,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = when {
                        uiState.searchQuery.isNotBlank() -> "No matching notes"
                        activeFolder != null -> "No notes in ${activeFolder.name}"
                        else -> "No notes"
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.muted,
                )
                Spacer(modifier = Modifier.height(22.dp))
                when {
                    uiState.searchQuery.isNotBlank() -> {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = palette.pillFill,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onListModeChange(NotesListMode.LIST) },
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Clear search",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                )
                            }
                        }
                    }

                    activeFolder != null -> {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = palette.pillFill,
                            modifier = listPlacement(NotesScreenControl.SHOW_ALL)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onSelectFolder(null) },
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = NotesScreenControl.SHOW_ALL.label,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.foreground,
                                )
                            }
                        }
                    }

                    else -> {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.accent,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = onCreateNote),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = palette.onAccent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "New note",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.onAccent,
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.pillFill,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = onCreateVoiceNote),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Mic,
                                        contentDescription = null,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "Record voice",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.foreground,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(0.62f))
            }
        } else if (!uiState.isGridMode) {
            val list = rememberLazyListState()
            val placeCard: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit = { card, coordinates ->
                onListRowPlaced(card, coordinates) { list.showsItem(card.note.id, lazyCardIndex(card.position)) }
            }
            LazyColumn(
                state = list,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .onGloballyPositioned(onListPlaced),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 2.dp,
                    bottom = NOTES_DOCK_CLEARANCE + 24.dp,
                ),
            ) {
                if (partitions.pinned.isNotEmpty()) {
                    item(key = "section-pinned") {
                        Text(
                            text = "Pinned",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.muted,
                            modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(partitions.pinned, key = { _, note -> note.id }) { index, note ->
                        val isSelected = note.id in selectedIds
                        EditorialNoteRow(
                            note = note,
                            palette = palette,
                            folderName = if (uiState.selectedFolderId == null) note.folderId?.let(folderNameById::get) else null,
                            position = index + 1,
                            isSelecting = isSelecting,
                            isSelected = isSelected,
                            showDivider = index < partitions.pinned.lastIndex,
                            onPlaced = placeCard,
                            onClick = {
                                if (isSelecting) {
                                    toggleSelection(note.id)
                                } else {
                                    onOpenNote(note.id)
                                }
                            },
                            onLongClick = {
                                if (!isSelecting) {
                                    onOpenMoveSheet(note.id)
                                }
                            },
                        )
                    }
                }

                if (partitions.others.isNotEmpty()) {
                    if (partitions.pinned.isNotEmpty()) {
                        item(key = "section-notes") {
                            Text(
                                text = "Notes",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.muted,
                                modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                            )
                        }
                    }
                    itemsIndexed(partitions.others, key = { _, note -> note.id }) { index, note ->
                        val isSelected = note.id in selectedIds
                        EditorialNoteRow(
                            note = note,
                            palette = palette,
                            folderName = if (uiState.selectedFolderId == null) note.folderId?.let(folderNameById::get) else null,
                            position = partitions.pinned.size + index + 1,
                            isSelecting = isSelecting,
                            isSelected = isSelected,
                            showDivider = index < partitions.others.lastIndex,
                            onPlaced = placeCard,
                            onClick = {
                                if (isSelecting) {
                                    toggleSelection(note.id)
                                } else {
                                    onOpenNote(note.id)
                                }
                            },
                            onLongClick = {
                                if (!isSelecting) {
                                    onOpenMoveSheet(note.id)
                                }
                            },
                        )
                    }
                }
            }
        } else {
            val grid = rememberLazyStaggeredGridState()
            val placeCard: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit = { card, coordinates ->
                onListRowPlaced(card, coordinates) { grid.showsItem(card.note.id, lazyCardIndex(card.position)) }
            }
            LazyVerticalStaggeredGrid(
                state = grid,
                columns = StaggeredGridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .onGloballyPositioned(onListPlaced),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = NOTES_DOCK_CLEARANCE + 24.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalItemSpacing = 10.dp,
            ) {
                if (partitions.pinned.isNotEmpty()) {
                    item(key = "section-pinned", span = StaggeredGridItemSpan.FullLine) {
                        Text(
                            text = "Pinned",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.muted,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp),
                        )
                    }
                    staggeredItemsIndexed(partitions.pinned, key = { _, note -> note.id }) { index, note ->
                        val isSelected = note.id in selectedIds
                        NoteGridCard(
                            note = note,
                            palette = palette,
                            folderName = if (uiState.selectedFolderId == null) note.folderId?.let(folderNameById::get) else null,
                            position = index + 1,
                            isSelecting = isSelecting,
                            isSelected = isSelected,
                            onPlaced = placeCard,
                            onClick = {
                                if (isSelecting) {
                                    toggleSelection(note.id)
                                } else {
                                    onOpenNote(note.id)
                                }
                            },
                            onLongClick = {
                                if (!isSelecting) {
                                    onOpenMoveSheet(note.id)
                                }
                            },
                            onToggleItem = { itemId -> onToggleChecklistItem(note.id, itemId) },
                        )
                    }
                }

                if (partitions.others.isNotEmpty()) {
                    if (partitions.pinned.isNotEmpty()) {
                        item(key = "section-notes", span = StaggeredGridItemSpan.FullLine) {
                            Text(
                                text = "Notes",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.muted,
                                modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp),
                            )
                        }
                    }
                    staggeredItemsIndexed(partitions.others, key = { _, note -> note.id }) { index, note ->
                        val isSelected = note.id in selectedIds
                        NoteGridCard(
                            note = note,
                            palette = palette,
                            folderName = if (uiState.selectedFolderId == null) note.folderId?.let(folderNameById::get) else null,
                            position = partitions.pinned.size + index + 1,
                            isSelecting = isSelecting,
                            isSelected = isSelected,
                            onPlaced = placeCard,
                            onClick = {
                                if (isSelecting) {
                                    toggleSelection(note.id)
                                } else {
                                    onOpenNote(note.id)
                                }
                            },
                            onLongClick = {
                                if (!isSelecting) {
                                    onOpenMoveSheet(note.id)
                                }
                            },
                            onToggleItem = { itemId -> onToggleChecklistItem(note.id, itemId) },
                        )
                    }
                }
            }
        }
    }

    val creating = uiState.listMode as? NotesListMode.NewFolder
    if (creating != null) {
        FolderNameDialog(
            title = creating.heading,
            confirmLabel = "Create",
            draft = creating.name,
            onDraftChange = { onListModeChange(NotesListMode.NewFolder(it)) },
            placement = ::listPlacement,
            onDrawn = { NotesListCoverEffect(creating, onListCoverChanged) },
            palette = palette,
            existingFolders = uiState.folders,
            excludingFolderId = null,
            onDismiss = { onListModeChange(NotesListMode.LIST) },
            onConfirm = { name ->
                val created = onCreateFolder(name)
                if (created != null) {
                    onListModeChange(NotesListMode.LIST)
                }
            },
        )
    }

    val folderToRename = renamingFolder
    if (folderToRename != null) {
        var name by remember(folderToRename) { mutableStateOf(folderToRename.name) }
        FolderNameDialog(
            title = "Rename folder",
            confirmLabel = "Save",
            draft = name,
            onDraftChange = { name = it },
            palette = palette,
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
            palette = palette,
            onDismiss = { deletingFolder = null },
            onConfirmDelete = {
                onDeleteFolder(folderToDelete.id)
                deletingFolder = null
            },
        )
    }

    if (uiState.listMode == NotesListMode.TRASH) {
        var question by remember(uiState.trashedNotes, uiState.displayedRevision) { mutableStateOf<NotesTrashReview?>(null) }
        fun ask(target: TrashedNoteEntry?) {
            question = NotesTrashReview(uiState.trashedNotes, uiState.displayedRevision, target)
        }
        ModalBottomSheet(
            onDismissRequest = { onListModeChange(NotesListMode.LIST) },
            containerColor = palette.elevated,
        ) {
            NotesListCoverEffect(NotesListMode.TRASH, onListCoverChanged)
            question?.let { review ->
                NotesListCoverEffect(NotesListCover.BLOCKED, onListCoverChanged)
                AlertDialog(
                    onDismissRequest = { question = null },
                    containerColor = palette.elevated,
                    titleContentColor = palette.foreground,
                    textContentColor = palette.muted,
                    title = { Text(if (review.target == null) "Delete all?" else "Delete forever?") },
                    text = {
                        val name = review.target?.note?.title?.ifBlank { "Untitled" }
                        Text(if (name == null) "Permanently delete all ${review.entries.size} notes and their recordings? This cannot be undone."
                        else "Permanently delete “$name” and its recordings? This cannot be undone.")
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (question === review) {
                                question = null
                                onConfirmErase(review)
                            }
                        }) { Text("Delete forever", color = palette.danger) }
                    },
                    dismissButton = { TextButton(onClick = { question = null }) { Text("Cancel", color = palette.muted) } },
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = NOTES_DOCK_CLEARANCE)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = NotesScreenControl.TRASH_HEADING.label,
                        modifier = listPlacement(NotesScreenControl.TRASH_HEADING).weight(1f),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.foreground,
                    )
                    if (uiState.trashedNotes.isNotEmpty() && !uiState.trashUnavailable) {
                        TextButton(onClick = { ask(null) }) {
                            Text("Delete all", color = palette.danger, fontWeight = FontWeight.Medium)
                        }
                    }
                    NotesSheetClose(
                        label = NotesScreenControl.CLOSE_TRASH.label,
                        modifier = listPlacement(NotesScreenControl.CLOSE_TRASH),
                        palette = palette,
                        onDismiss = { onListModeChange(NotesListMode.LIST) },
                    )
                }
                Text("Notes are kept here for 3 days.", fontSize = 14.sp, color = palette.muted)
                if (uiState.trashedNotes.isEmpty() || uiState.trashUnavailable) {
                    Text(
                        text = if (uiState.trashUnavailable) "Recently deleted is unavailable." else "No recently deleted notes.",
                        fontSize = 14.5.sp,
                        color = palette.muted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(uiState.trashedNotes, key = { "${it.note.id}:${it.deletedAtIso}" }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.background,
                                border = BorderStroke(0.5.dp, palette.border),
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
                                            text = entry.note.title.ifBlank { "Untitled" },
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.foreground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (entry.note.body.isNotBlank()) {
                                            Text(
                                                text = entry.note.body,
                                                fontSize = 13.sp,
                                                color = palette.muted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        TextButton(
                                            onClick = { onRestoreTrashedNote(entry.note.id, entry.deletedAtIso) },
                                        ) {
                                            Text("Restore", color = palette.foreground)
                                        }
                                        TextButton(
                                            onClick = { ask(entry) },
                                        ) {
                                            Text("Erase", color = palette.danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun NotesListCoverEffect(cover: NotesListCover, onChanged: (NotesListCover, Boolean) -> Unit) {
    DisposableEffect(cover) {
        onChanged(cover, true)
        onDispose { onChanged(cover, false) }
    }
}

@Composable
private fun NotesOverflowMenuItem(
    label: String,
    icon: ImageVector,
    palette: NotesPalette,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val contentColor = if (destructive) palette.danger else palette.foreground
    DropdownMenuItem(
        modifier = modifier,
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(19.dp),
            )
        },
        text = {
            Text(
                text = label,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                color = contentColor,
            )
        },
        onClick = onClick,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorialNoteRow(
    note: NoteEntry,
    palette: NotesPalette,
    folderName: String?,
    position: Int,
    isSelecting: Boolean,
    isSelected: Boolean,
    showDivider: Boolean,
    onPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val mount = remember(note, position) { NotesScreenControl.SavedCard(note, position) }
    DisposableEffect(mount) {
        onDispose { onPlaced(mount, null) }
    }
    val displayTitle = remember(note) { noteDisplayTitle(note) }
    val preview = remember(note) { notePreviewSnippet(note) }
    val dateLabel = remember(note.editedLabel) { compactEditedLabel(note.editedLabel) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { onPlaced(mount, it) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isSelecting) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) palette.accent else Color.Transparent)
                        .border(
                            width = 1.5.dp,
                            color = if (isSelected) palette.accent else palette.faint,
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = palette.onAccent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (note.tint != NoteTint.DEFAULT) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(resolveTintSwatchDot(note.tint, palette)),
                        )
                    }
                    Text(
                        text = displayTitle,
                        fontSize = 16.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (note.voiceClips.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = "Voice note",
                            tint = palette.muted,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    if (!folderName.isNullOrBlank()) {
                        Text(
                            text = folderName,
                            fontSize = 12.sp,
                            color = palette.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = palette.foreground.copy(alpha = 0.82f))) {
                            append(dateLabel)
                        }
                        append("   ")
                        withStyle(SpanStyle(color = palette.muted)) {
                            append(preview)
                        }
                    },
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteGridCard(
    note: NoteEntry,
    palette: NotesPalette,
    folderName: String? = null,
    position: Int,
    isSelecting: Boolean = false,
    isSelected: Boolean = false,
    onPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onToggleItem: (String) -> Unit,
) {
    val mount = remember(note, position) { NotesScreenControl.SavedCard(note, position) }
    DisposableEffect(mount) {
        onDispose { onPlaced(mount, null) }
    }
    val cardColor = resolveTintColor(note.tint, palette, forCard = true)
    val borderColor = when {
        isSelected -> palette.accent
        note.tint == NoteTint.DEFAULT -> palette.border
        else -> Color.Transparent
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardColor,
        border = BorderStroke(if (isSelected) 1.5.dp else 0.75.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .onGloballyPositioned { onPlaced(mount, it) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val heading = note.title.trim()
                if (heading.isNotEmpty()) {
                    Text(
                        text = heading,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (isSelecting) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) palette.accent else Color.Transparent)
                            .border(
                                width = 1.5.dp,
                                color = if (isSelected) palette.accent else palette.faint,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = palette.onAccent,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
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
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .toggleable(value = item.checked, role = Role.Checkbox) { onToggleItem(item.id) }
                                .padding(vertical = 1.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckBoxOutlineBlank,
                                contentDescription = null,
                                tint = palette.muted,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = item.text.ifBlank { "Untitled item" },
                                fontSize = 13.5.sp,
                                color = palette.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (unchecked.size > 5) {
                        Text(
                            text = "+ ${unchecked.size - 5} more",
                            fontSize = 12.sp,
                            color = palette.muted,
                        )
                    }

                    if (checkedCount > 0) {
                        Text(
                            text = "+ $checkedCount completed",
                            fontSize = 12.sp,
                            color = palette.muted,
                        )
                    }
                }
            } else if (note.body.isNotBlank()) {
                Text(
                    text = note.body,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                    color = palette.muted,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                val firstTranscript = note.voiceClips.firstOrNull { it.transcript.isNotBlank() }?.transcript
                if (!firstTranscript.isNullOrBlank()) {
                    Text(
                        text = firstTranscript,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        color = palette.muted,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!folderName.isNullOrBlank() || note.voiceClips.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (note.voiceClips.isNotEmpty()) {
                        val totalDuration = note.voiceClips.sumOf { it.durationMs }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.GraphicEq,
                                contentDescription = null,
                                tint = palette.muted,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = NotesTranscriptionCodec.formatDuration(totalDuration),
                                fontSize = 11.5.sp,
                                color = palette.muted,
                            )
                        }
                    }
                    if (!folderName.isNullOrBlank()) {
                        Text(
                            text = folderName,
                            fontSize = 11.5.sp,
                            color = palette.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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
    palette: NotesPalette,
    folders: List<NoteFolder>,
    voiceRecording: VoiceRecordingUiState?,
    voicePlayback: VoicePlaybackUiState,
    transcribingClipId: String?,
    retryTranscription: String?,
    onAddTranscript: (NoteEntry, VoiceNoteClip, NotesEditorVisit) -> Unit,
    voiceStatusMessage: String?,
    onOverflowChange: (Boolean) -> Unit,
    reportControl: (NotesScreenControl, LayoutCoordinates, () -> Boolean) -> Unit,
    onCoverChanged: (NotesScreenCover, Boolean) -> Unit,
    onCoverControlPlaced: (NotesScreenCover, LayoutCoordinates) -> Unit,
    onBack: () -> Unit,
    onUpdateTitle: (String) -> Unit,
    onUpdateBody: (String) -> Unit,
    onDictateBody: (() -> Unit)?,
    onTogglePin: () -> Unit,
    onPrepareShare: (NoteEntry) -> NoteEntry?,
    onSetTint: (NoteTint) -> Unit,
    onToggleChecklistItem: (String) -> Unit,
    onAddChecklistItem: () -> Unit,
    onUpdateChecklistItemText: (String, String) -> Unit,
    onRemoveChecklistItem: (String) -> Unit,
    onClearCompletedChecklist: () -> Unit,
    onAddToChecklist: () -> Unit,
    onDeleteNote: () -> Unit,
    onKeepAsNew: (() -> Unit)?,
    onOpenMoveSheet: () -> Unit,
    onAskAlpha: () -> Unit,
    onDismissAlphaAnalysis: () -> Unit,
    onAppendAlphaAnalysis: () -> Unit,
    onToggleVoiceRecording: () -> Unit,
    onRecordingAction: (VoiceRecordingUiState, RecordingAction) -> Unit,
    meter: ((VoiceRecordingUiState) -> VoiceRecordingUiState?)?,
    onTogglePlayVoiceClip: (VoiceNoteClip) -> Unit,
    onSeekVoiceClip: (String, Long) -> Unit,
    onTranscribeVoiceClip: (String) -> Unit,
    onDeleteVoiceClip: (String) -> Unit,
    onDismissVoiceStatus: () -> Unit,
) {
    val context = LocalContext.current
    val ime = rememberOwnerIme(editor.visit)
    val isImeVisible = ime.getBottom(LocalDensity.current) > 0
    val fields = rememberLazyListState()
    val onControlPlaced: (NotesScreenControl, LayoutCoordinates) -> Unit = { control, coordinates ->
        val itemKey = when (control) {
            NotesScreenControl.TITLE -> "title"
            NotesScreenControl.BODY -> "body"
            NotesScreenControl.MOVE_CHIP -> "note-folder-pill"
            NotesScreenControl.ADD_ITEM -> "add-checklist-item"
            NotesScreenControl.KEEP_RECORDING, NotesScreenControl.STOP_RECORDING,
            NotesScreenControl.PAUSE_RECORDING, NotesScreenControl.RESUME_RECORDING -> "voice-recording-banner"
            is NotesScreenControl.ChecklistField -> control.itemId
            is NotesScreenControl.ChecklistToggle -> control.itemId
            else -> null
        }
        reportControl(control, coordinates) {
            itemKey == null || fields.showsGroup(itemKey)
        }
    }
    val currentFolder = remember(note.folderId, folders) {
        note.folderId?.let { id -> folders.firstOrNull { it.id == id } }
    }
    var transcript by remember(editor.visit, note) { mutableStateOf<VoiceNoteClip?>(null) }
    val isRecordingThisNote = voiceRecording?.isRecording == true && voiceRecording.noteId == note.id
    val surfaceColor = resolveTintColor(note.tint, palette, forCard = false)

    Scaffold(
        containerColor = surfaceColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .padding(start = 8.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.BACK, it) },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = NotesScreenControl.BACK.label,
                            tint = palette.foreground,
                            modifier = Modifier.size(28.dp),
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (isRecordingThisNote && voiceRecording?.damaged != true) {
                            IconButton(onClick = onToggleVoiceRecording) {
                                Icon(
                                    imageVector = Icons.Rounded.StopCircle,
                                    contentDescription = "Stop voice recording",
                                    tint = palette.danger,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        if (note.canAddChecklist) {
                            IconButton(
                                onClick = onAddToChecklist,
                                modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.CHECKLIST, it) },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Checklist,
                                    contentDescription = NotesScreenControl.CHECKLIST.label,
                                    tint = palette.foreground,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        Box {
                            IconButton(
                                onClick = { onOverflowChange(true) },
                                modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.MORE_OPTIONS, it) },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreHoriz,
                                    contentDescription = NotesScreenControl.MORE_OPTIONS.label,
                                    tint = palette.foreground,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            val cover = remember(editor.visit) { NotesScreenCover.Options(editor.visit) }
                            val menuScroll = rememberScrollState()
                            DropdownMenu(
                                expanded = editor.menuOpen,
                                onDismissRequest = { onOverflowChange(false) },
                                modifier = Modifier.onGloballyPositioned { onCoverControlPlaced(cover, it) },
                                scrollState = menuScroll,
                                containerColor = palette.elevated,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, palette.border),
                                shadowElevation = 6.dp,
                            ) {
                                NotesCover(cover, onCoverChanged)
                                NotesOverflowMenuItem(
                                    label = pinNoteLabel(note.isPinned),
                                    icon = if (note.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                    palette = palette,
                                    onClick = {
                                        onOverflowChange(false)
                                        onTogglePin()
                                    },
                                )
                                if (onDictateBody != null) NotesOverflowMenuItem(
                                    label = "Dictate text",
                                    icon = Icons.Outlined.Mic,
                                    palette = palette,
                                    onClick = onDictateBody,
                                )
                                if (voiceRecording?.damaged != true) NotesOverflowMenuItem(
                                    label = if (isRecordingThisNote) "Stop recording" else "Record voice",
                                    icon = if (isRecordingThisNote) Icons.Rounded.StopCircle else Icons.Outlined.Mic,
                                    palette = palette,
                                    destructive = isRecordingThisNote,
                                    onClick = {
                                        onOverflowChange(false)
                                        onToggleVoiceRecording()
                                    },
                                )
                                NotesOverflowMenuItem(
                                    label = NotesScreenControl.MOVE_MENU.label,
                                    icon = Icons.AutoMirrored.Outlined.DriveFileMove,
                                    palette = palette,
                                    modifier = Modifier.onGloballyPositioned {
                                        reportControl(NotesScreenControl.MOVE_MENU, it) { !menuScroll.isScrollInProgress }
                                    },
                                    onClick = onOpenMoveSheet,
                                )
                                NotesOverflowMenuItem(
                                    label = "Share",
                                    icon = Icons.Outlined.Share,
                                    palette = palette,
                                    onClick = {
                                        onOverflowChange(false)
                                        onPrepareShare(note)?.let { shareNoteText(context, it) }
                                    },
                                )
                                if (note.checkedItems.isNotEmpty()) {
                                    NotesOverflowMenuItem(
                                        label = "Clear completed",
                                        icon = Icons.Outlined.DeleteSweep,
                                        palette = palette,
                                        onClick = {
                                            onOverflowChange(false)
                                            onClearCompletedChecklist()
                                        },
                                    )
                                }
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = palette.divider,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                                if (!isRecordingThisNote) NotesOverflowMenuItem(
                                    label = "Delete",
                                    icon = Icons.Outlined.Delete,
                                    palette = palette,
                                    destructive = true,
                                    onClick = {
                                        onOverflowChange(false)
                                        onDeleteNote()
                                    },
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onBack)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Done",
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.foreground,
                            )
                        }
                    }
                }

                if (editor.analysis is NotesAnalysis.Pending || transcribingClipId != null) {
                    LinearProgressIndicator(
                        color = palette.accent,
                        trackColor = palette.divider,
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                    )
                }
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .windowInsetsPadding(ime)
                    .then(
                        if (isImeVisible) {
                            Modifier
                        } else {
                            Modifier
                                .navigationBarsPadding()
                                .padding(bottom = NOTES_DOCK_CLEARANCE)
                        },
                    ),
            ) {
                HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                        NoteTint.entries.forEach { tintOption ->
                            val control = NotesScreenControl.Tint(tintOption)
                            val swatch = resolveTintSwatchDot(tintOption, palette)
                            val chosen = note.tint == tintOption
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clickable(role = Role.RadioButton) { onSetTint(tintOption) }
                                    .semantics {
                                        contentDescription = control.label
                                        selected = chosen
                                    }
                                    .onGloballyPositioned { onControlPlaced(control, it) }
                                    .padding(13.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (chosen) 1.5.dp else 0.75.dp,
                                        color = if (chosen) palette.foreground else palette.border,
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (chosen) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = palette.foreground,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = compactEditedLabel(note.editedLabel),
                        fontSize = 12.sp,
                        color = palette.muted,
                    )
                }
            }
        },
    ) { innerPadding ->
        val checklistOrder = remember(note.checklist) {
            note.checklist.withIndex().associate { (index, item) -> item.id to index }
        }
        LazyColumn(
            state = fields,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (onKeepAsNew != null) {
                item(key = "deleted-elsewhere") {
                    Text(
                        text = "This note was deleted elsewhere. Your changes are only on this phone.",
                        color = palette.muted,
                        fontSize = 14.sp,
                    )
                    TextButton(onClick = onKeepAsNew) { Text("Keep as a new note", color = palette.accent) }
                }
            }
            if (!note.canAddChecklist) {
                item(key = "format-notice") {
                    val message = when (note.sourceKind) {
                        NoteSourceKind.UNVERIFIED -> "Refresh Notes before adding a checklist."
                        NoteSourceKind.LINK -> "To keep this link intact, start a separate note for your checklist."
                        else -> "To keep this recording intact, start a separate note for your checklist."
                    }
                    Text(text = message, color = palette.muted, fontSize = 14.sp)
                }
            }
            item(key = "title") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    val titleStyle = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 22.sp,
                        lineHeight = 28.sp,
                        letterSpacing = (-0.25).sp,
                        color = palette.foreground,
                    )
                    if (note.title.isEmpty()) {
                        Text(
                            text = NotesScreenControl.TITLE.label,
                            style = titleStyle.copy(color = palette.faint),
                        )
                    }
                    BasicTextField(
                        value = note.title,
                        onValueChange = onUpdateTitle,
                        textStyle = titleStyle,
                        cursorBrush = SolidColor(palette.accent),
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
                        color = palette.pillFill,
                        border = BorderStroke(0.5.dp, palette.border),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .onGloballyPositioned { onControlPlaced(NotesScreenControl.MOVE_CHIP, it) }
                            .clickable(onClick = onOpenMoveSheet),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = palette.muted,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = currentFolder.name,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.foreground,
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
                        palette = palette,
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
                            .heightIn(min = 48.dp)
                            .clickable(onClick = onAddChecklistItem)
                            .onGloballyPositioned { onControlPlaced(NotesScreenControl.ADD_ITEM, it) }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = palette.muted,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = NotesScreenControl.ADD_ITEM.label,
                            fontSize = 16.sp,
                            color = palette.muted,
                        )
                    }
                }

                if (note.checkedItems.isNotEmpty()) {
                    item(key = "completed-divider") {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = palette.divider,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                        Text(
                            text = "Completed (${note.checkedItems.size})",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.muted,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    items(note.checkedItems, key = { it.id }) { item ->
                        ChecklistEditorRow(
                            item = item,
                            index = checklistOrder.getValue(item.id),
                            palette = palette,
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
                        palette = palette,
                        onStopAndSave = onToggleVoiceRecording,
                        onAction = { onRecordingAction(activeRecording, it) },
                        meter = meter,
                        onControlPlaced = onControlPlaced,
                    )
                }
            }

            if (!voiceStatusMessage.isNullOrBlank()) {
                item(key = "voice-status-banner") {
                    VoiceStatusBanner(
                        message = voiceStatusMessage,
                        palette = palette,
                        onDismiss = onDismissVoiceStatus,
                    )
                }
            }

            if (note.showsBodyEditor) {
                item(key = "body") {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        val bodyStyle = TextStyle(
                            fontSize = 17.sp,
                            lineHeight = 26.sp,
                            color = palette.foreground,
                        )
                        if (note.body.isEmpty()) {
                            Text(
                                text = NotesScreenControl.BODY.label,
                                style = bodyStyle.copy(color = palette.faint),
                            )
                        }
                        BasicTextField(
                            value = note.body,
                            onValueChange = onUpdateBody,
                            textStyle = bodyStyle,
                            cursorBrush = SolidColor(palette.accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 260.dp)
                                .semantics { contentDescription = NotesScreenControl.BODY.label }
                                .onGloballyPositioned { onControlPlaced(NotesScreenControl.BODY, it) },
                        )
                    }
                }
            }

            if (note.voiceClips.isNotEmpty()) {
                item(key = "voice-clips-header") {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = palette.divider,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    )
                    Text(
                        text = if (note.voiceClips.size == 1) {
                            "Voice recording"
                        } else {
                            "Voice recordings (${note.voiceClips.size})"
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.muted,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                items(note.voiceClips, key = { "voice-${it.id}" }) { clip ->
                    VoiceClipCard(
                        clip = clip,
                        palette = palette,
                        playback = voicePlayback,
                        isTranscribing = transcribingClipId == clip.id,
                        onTogglePlay = { onTogglePlayVoiceClip(clip) },
                        onSeek = { positionMs -> onSeekVoiceClip(clip.id, positionMs) },
                        retry = retryTranscription == clip.id,
                        available = transcribingClipId == clip.id || (transcribingClipId == null && !isRecordingThisNote &&
                            (!voicePlayback.isPlaying || clip.draftTranscript.isNotEmpty())),
                        onTranscribe = {
                            if (clip.draftTranscript.isNotEmpty()) transcript = clip
                            else onTranscribeVoiceClip(clip.id)
                        },
                        onDelete = { onDeleteVoiceClip(clip.id) },
                    )
                }
            }
        }
    }

    transcript?.let { reviewed ->
        val cover = remember(editor.visit) { NotesScreenCover.Transcript(editor.visit) }
        NotesCover(cover, onCoverChanged)
        AlertDialog(
            onDismissRequest = { transcript = null },
            properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
            title = { Text("Review transcript") },
            text = { Text(reviewed.draftTranscript, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    transcript = null
                    onAddTranscript(note, reviewed, editor.visit)
                }) { Text("Add to note") }
            },
            dismissButton = { TextButton(onClick = { transcript = null }) { Text("Cancel") } },
        )
    }

    val ready = editor.readyAnalysis
    if (ready != null) {
        val alphaAnalysis = ready.result
        ModalBottomSheet(
            onDismissRequest = onDismissAlphaAnalysis,
            containerColor = palette.elevated,
        ) {
            val cover = remember(editor.visit, ready) { NotesScreenCover.Analysis(editor.visit, ready) }
            NotesCover(cover, onCoverChanged)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = NOTES_DOCK_CLEARANCE)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = palette.foreground,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Alpha",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.foreground,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismissAlphaAnalysis,
                        modifier = Modifier.onGloballyPositioned { onCoverControlPlaced(cover, it) },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = cover.close.label,
                            tint = palette.muted,
                        )
                    }
                }
                Text(
                    text = alphaAnalysis.summary,
                    fontSize = 15.5.sp,
                    lineHeight = 23.sp,
                    color = palette.foreground,
                )
                if (alphaAnalysis.actionItems.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        alphaAnalysis.actionItems.forEach { item ->
                            Text(
                                text = "- $item",
                                fontSize = 14.5.sp,
                                color = palette.muted,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onAppendAlphaAnalysis,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent,
                        ),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text("Append to note")
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun NotesSheetClose(label: String, modifier: Modifier, palette: NotesPalette, onDismiss: () -> Unit) {
    IconButton(onClick = onDismiss, modifier = modifier) {
        Icon(Icons.Rounded.Close, contentDescription = label, tint = palette.foreground)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToFolderBottomSheet(
    note: NoteEntry,
    palette: NotesPalette,
    folders: List<NoteFolder>,
    folderCounts: Map<String, Int>,
    onDismiss: () -> Unit,
    onSelectDestination: (String?) -> Unit,
    onCreateFolderAndMove: (String) -> Boolean,
    onDrawn: @Composable (Boolean) -> Unit,
    onClosePlaced: (LayoutCoordinates) -> Unit,
) {
    var showInlineCreate by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.elevated,
    ) {
        onDrawn(showInlineCreate)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = NOTES_DOCK_CLEARANCE)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = NotesScreenControl.MOVE_MENU.label,
                    modifier = Modifier.weight(1f),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.foreground,
                )
                if (folders.size < NoteFolderRules.MAX_FOLDERS) {
                    TextButton(onClick = { showInlineCreate = true }) {
                        Icon(
                            imageVector = Icons.Outlined.CreateNewFolder,
                            contentDescription = null,
                            tint = palette.foreground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("New folder", color = palette.foreground)
                    }
                }
                NotesSheetClose(
                    label = NotesScreenControl.CLOSE_MOVE.label,
                    modifier = Modifier.onGloballyPositioned(onClosePlaced),
                    palette = palette,
                    onDismiss = onDismiss,
                )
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
                        palette = palette,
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
                        palette = palette,
                        onClick = { onSelectDestination(folder.id) },
                    )
                }
            }

            if (folders.isEmpty()) {
                Text(
                    text = "Create a folder to organize your notes.",
                    fontSize = 13.sp,
                    color = palette.muted,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }

    if (showInlineCreate) {
        var name by remember { mutableStateOf("") }
        FolderNameDialog(
            title = "New folder",
            confirmLabel = "Create and move",
            draft = name,
            onDraftChange = { name = it },
            palette = palette,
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
    icon: ImageVector,
    palette: NotesPalette,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) palette.pillFill else palette.background,
        border = BorderStroke(
            width = if (selected) 1.dp else 0.5.dp,
            color = if (selected) palette.foreground else palette.border,
        ),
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
                tint = if (selected) palette.foreground else palette.muted,
                modifier = Modifier.size(19.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 15.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!countLabel.isNullOrBlank()) {
                    Text(
                        text = countLabel,
                        fontSize = 12.5.sp,
                        color = palette.muted,
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Current folder",
                    tint = palette.foreground,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun FolderNameDialog(
    title: String,
    confirmLabel: String,
    draft: String,
    onDraftChange: (String) -> Unit,
    palette: NotesPalette,
    existingFolders: List<NoteFolder>,
    excludingFolderId: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placement: (NotesScreenControl) -> Modifier = { Modifier },
    onDrawn: @Composable () -> Unit = {},
) {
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
        containerColor = palette.elevated,
        titleContentColor = palette.foreground,
        textContentColor = palette.foreground,
        title = {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            onDrawn()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { next ->
                        if (next.length <= NoteFolderRules.MAX_DRAFT_LENGTH) onDraftChange(next)
                    },
                    singleLine = true,
                    isError = errorText != null,
                    placeholder = { Text(NotesScreenControl.FOLDER_NAME.label, color = palette.faint) },
                    supportingText = {
                        Text(
                            text = errorText ?: "${draft.trim().length}/${NoteFolderRules.MAX_NAME_LENGTH}",
                            color = if (errorText != null) palette.danger else palette.muted,
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = palette.foreground,
                        unfocusedTextColor = palette.foreground,
                        focusedBorderColor = palette.foreground,
                        unfocusedBorderColor = palette.border,
                        cursorColor = palette.accent,
                    ),
                    modifier = placement(NotesScreenControl.FOLDER_NAME).fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (canSubmit) onConfirm(draft) },
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent,
                ),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = placement(NotesScreenControl.CANCEL)) {
                Text(NotesScreenControl.CANCEL.label, color = palette.muted)
            }
        },
    )
}

@Composable
private fun DeleteFolderConfirmDialog(
    folder: NoteFolder,
    palette: NotesPalette,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.elevated,
        titleContentColor = palette.foreground,
        textContentColor = palette.muted,
        title = {
            Text(
                text = "Delete \"${folder.name}\"?",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Text("Notes in this folder stay in your notes list.")
        },
        confirmButton = {
            TextButton(onClick = onConfirmDelete) {
                Text("Delete", color = palette.danger, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.muted)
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
    palette: NotesPalette,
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
            colors = CheckboxDefaults.colors(
                checkedColor = palette.foreground,
                uncheckedColor = palette.faint,
                checkmarkColor = palette.background,
            ),
            modifier = Modifier
                .semantics { contentDescription = checklistToggleLabel(index, item.checked) }
                .onGloballyPositioned { onControlPlaced(NotesScreenControl.ChecklistToggle(item.id, item.checked), it) },
        )
        Box(modifier = Modifier.weight(1f)) {
            if (item.text.isEmpty()) {
                Text(
                    text = "List item",
                    fontSize = 16.5.sp,
                    color = palette.faint,
                )
            }
            BasicTextField(
                value = item.text,
                onValueChange = onTextChange,
                textStyle = TextStyle(
                    fontSize = 16.5.sp,
                    lineHeight = 23.sp,
                    color = if (item.checked) palette.muted else palette.foreground,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = checklistItemLabel(index) }
                    .onGloballyPositioned { onControlPlaced(NotesScreenControl.ChecklistField(item.id), it) },
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove item",
                tint = palette.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// spec/app/notes/recording.md, "Story: Record a voice note"
// spec/app/notes/recording.md, "Story: Discard a recording"
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceRecordingBanner(
    recording: VoiceRecordingUiState,
    palette: NotesPalette,
    onStopAndSave: () -> Unit,
    onAction: (RecordingAction) -> Unit,
    meter: ((VoiceRecordingUiState) -> VoiceRecordingUiState?)?,
    onControlPlaced: (NotesScreenControl, LayoutCoordinates) -> Unit,
) {
    var reading by remember(recording.take) { mutableStateOf(recording) }
    LaunchedEffect(recording, meter) {
        if (meter == null || recording.paused) return@LaunchedEffect
        while (true) {
            reading = meter(reading) ?: break
            kotlinx.coroutines.delay(60L)
        }
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.elevated,
        border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.55f)),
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
                            .background(if (recording.paused) palette.muted else palette.danger),
                    )
                    Text(
                        text = if (recording.paused) "Paused" else "Recording",
                        modifier = if (recording.recoveredClip != null) Modifier.semantics {
                            contentDescription = if (recording.damaged) "Damaged recording. Discard only."
                            else "Recovered recording, paused."
                        } else Modifier,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.foreground,
                    )
                }
                Text(
                    text = NotesTranscriptionCodec.formatDuration(maxOf(recording.elapsedMs, reading.elapsedMs)),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.danger,
                )
            }

            VoiceWaveformStrip(
                levels = if (recording.paused) reading.levels.map { 0.08f } else reading.levels,
                palette = palette,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
            )

            if (recording.discardReview != null) {
                Text("Discard this recording?", color = palette.foreground, fontWeight = FontWeight.Medium)
                FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = { onAction(RecordingAction.KEEP) },
                        modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.KEEP_RECORDING, it) },
                    ) { Text("Keep", color = palette.accent) }
                    TextButton(onClick = { onAction(RecordingAction.DISCARD) }) {
                        Text("Discard", color = palette.danger)
                    }
                }
            }
            FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (recording.discardReview == null) {
                    TextButton(onClick = { onAction(RecordingAction.REVIEW) }) {
                        Text("Discard", color = palette.muted)
                    }
                }
                if (!recording.damaged) key(recording.take, recording.paused) {
                    val control = if (recording.paused) NotesScreenControl.RESUME_RECORDING else NotesScreenControl.PAUSE_RECORDING
                    TextButton(
                        enabled = !recording.resumeBlocked,
                        onClick = { onAction(if (recording.paused) RecordingAction.RESUME else RecordingAction.PAUSE) },
                        modifier = Modifier.onGloballyPositioned { onControlPlaced(control, it) },
                    ) { Text(control.label) }
                }
                if (!recording.damaged) Button(
                    onClick = onStopAndSave,
                    modifier = Modifier.onGloballyPositioned { onControlPlaced(NotesScreenControl.STOP_RECORDING, it) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.StopCircle,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Stop recording")
                }
            }
        }
    }
}

@Composable
private fun VoiceWaveformStrip(
    levels: List<Float>,
    palette: NotesPalette,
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
            .background(palette.background)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        samples.forEach { level ->
            val heightFraction = level.coerceIn(0.12f, 1f)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height((22f * heightFraction).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(palette.foreground.copy(alpha = 0.25f + 0.75f * heightFraction)),
            )
        }
    }
}

@Composable
private fun VoiceStatusBanner(
    message: String,
    palette: NotesPalette,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = palette.elevated,
        border = BorderStroke(0.5.dp, palette.border),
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
                fontSize = 13.sp,
                color = palette.muted,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss status",
                    tint = palette.muted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun VoiceClipCard(
    clip: VoiceNoteClip,
    palette: NotesPalette,
    playback: VoicePlaybackUiState,
    isTranscribing: Boolean,
    retry: Boolean,
    available: Boolean,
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
        color = palette.elevated,
        border = BorderStroke(0.75.dp, palette.border),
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
                    color = palette.accent,
                    contentColor = palette.onAccent,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onTogglePlay),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause voice note" else "Play voice note",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Slider(
                        value = sliderFraction,
                        onValueChange = { fraction ->
                            onSeek((fraction * effectiveDuration.coerceAtLeast(1L)).toLong())
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = palette.foreground,
                            activeTrackColor = palette.foreground,
                            inactiveTrackColor = palette.border,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Voice note position" },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = NotesTranscriptionCodec.formatDuration(currentPosition),
                            fontSize = 11.5.sp,
                            color = palette.muted,
                        )
                        Text(
                            text = NotesTranscriptionCodec.formatDuration(effectiveDuration),
                            fontSize = 11.5.sp,
                            color = palette.muted,
                        )
                    }
                }

                IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete voice note",
                        tint = palette.muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (clip.transcript.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.background,
                    border = BorderStroke(0.5.dp, palette.divider),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Transcript",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.muted,
                        )
                        Text(
                            text = clip.transcript,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            color = palette.foreground,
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
                    enabled = available,
                    border = BorderStroke(0.75.dp, palette.border),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    if (isTranscribing) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = palette.foreground,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Cancel transcription", color = palette.foreground)
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            tint = palette.foreground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                clip.draftTranscript.isNotEmpty() -> "Review transcript"
                                retry -> "Try again"
                                clip.transcript.isBlank() -> "Generate transcript"
                                else -> "Re-transcribe"
                            },
                            color = palette.foreground,
                        )
                    }
                }
            }
        }
    }
}
