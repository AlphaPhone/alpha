package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
    onAskAlpha: (NotesEditorVisit) -> Unit,
    onDismissAlphaAnalysis: (NotesAnalysis.Ready) -> Unit,
    onAppendAlphaAnalysis: (NotesAnalysis.Ready) -> Unit,
) {
    val editingNote = uiState.editingNote
    val editor = uiState.editor
    if (editingNote == null || editor == null) {
        NotesHomeScreen(
            uiState = uiState,
            onSearchChange = onSearchChange,
            onSearchPillPlaced = onSearchPillPlaced,
            onToggleLayoutMode = onToggleLayoutMode,
            onOpenNote = onOpenNote,
            onToggleChecklistItem = onToggleChecklistItem,
            onCreateNote = onCreateNote,
            onUndoDelete = onUndoDelete,
            onDismissUndoDelete = onDismissUndoDelete,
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
                onAskAlpha = { onAskAlpha(editor.visit) },
                onDismissAlphaAnalysis = { ready?.let(onDismissAlphaAnalysis) },
                onAppendAlphaAnalysis = { ready?.let(onAppendAlphaAnalysis) },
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

@Composable
private fun NotesHomeScreen(
    uiState: NotesUiState,
    onSearchChange: (String) -> Unit,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onToggleLayoutMode: () -> Unit,
    onOpenNote: (String) -> Unit,
    onToggleChecklistItem: (String, String) -> Unit,
    onCreateNote: () -> Unit,
    onUndoDelete: () -> Unit,
    onDismissUndoDelete: () -> Unit,
    onNewNotePlaced: (LayoutCoordinates) -> Unit,
    onListPlaced: (LayoutCoordinates) -> Unit,
    onSnackbarPlaced: (LayoutCoordinates) -> Unit,
    onSavedCardPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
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

    val partitions = remember(uiState.notes, uiState.searchQuery) {
        NotesOrganizer.filterAndPartition(uiState.notes, uiState.searchQuery)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState, modifier = Modifier.onGloballyPositioned(onSnackbarPlaced))
        },
        topBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                MaterialPillSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = onSearchChange,
                    placeholder = NOTES_SEARCH_LABEL,
                    onPlaced = onSearchPillPlaced,
                    trailingContent = {
                        IconButton(onClick = onToggleLayoutMode) {
                            Icon(
                                imageVector = if (uiState.isGridMode) Icons.Outlined.ViewAgenda else Icons.Outlined.GridView,
                                contentDescription = notesLayoutLabel(uiState.isGridMode),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateNote,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.navigationBarsPadding().onGloballyPositioned(onNewNotePlaced),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = NotesScreenControl.NEW_NOTE.label,
                )
            }
        },
    ) { innerPadding ->
        if (partitions.pinned.isEmpty() && partitions.others.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (uiState.searchQuery.isBlank()) "No notes yet" else "No matching notes",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(if (uiState.isGridMode) 2 else 1),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .onGloballyPositioned(onListPlaced),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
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
                            position = index + 1,
                            onPlaced = onSavedCardPlaced,
                            onClick = { onOpenNote(note.id) },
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
                            position = partitions.pinned.size + index + 1,
                            onPlaced = onSavedCardPlaced,
                            onClick = { onOpenNote(note.id) },
                            onToggleItem = { itemId -> onToggleChecklistItem(note.id, itemId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteGridCard(
    note: NoteEntry,
    position: Int,
    onPlaced: (NotesScreenControl.SavedCard, LayoutCoordinates?) -> Unit,
    onClick: () -> Unit,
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
            .clickable(onClick = onClick)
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
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteEditorScreen(
    note: NoteEntry,
    editor: NotesEditor,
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
    onAskAlpha: () -> Unit,
    onDismissAlphaAnalysis: () -> Unit,
    onAppendAlphaAnalysis: () -> Unit,
) {
    val context = LocalContext.current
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
                if (editor.analysis is NotesAnalysis.Pending) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        bottomBar = {
            Surface(
                color = surfaceColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding(),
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
