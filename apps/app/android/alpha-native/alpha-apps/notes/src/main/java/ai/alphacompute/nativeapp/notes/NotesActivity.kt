package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class NotesActivity : ScreenActionActivity<NotesScreenFrame>() {
    private data class Placement(val visit: NotesEditorVisit?, val coordinates: LayoutCoordinates)

    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaNotesDatabase
    private lateinit var store: NotesStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedNotes: NotesUiState? = null
    private val drawnScreen = MutableStateFlow<NotesScreenFrame?>(null)
    private val placedControls = mutableMapOf<NotesScreenControl, Placement>()
    private var listViewport: LayoutCoordinates? = null
    private var listSnackbar: LayoutCoordinates? = null
    private val coverPlacements = mutableMapOf<NotesScreenCover, LayoutCoordinates>()
    private val screenFrames = NotesScreenFrames { expected, control ->
        drawnScreen.first { drawn ->
            (drawn != null && drawn.state === expected && control in drawn.visible) || store.uiState.value !== expected
        }
        val drawn = currentScreen()
        drawn != null && drawn.state === expected && control in drawn.visible
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "notes")
        database = AlphaNotesDatabase(applicationContext)
        store = NotesStore(
            transport = transport,
            persistence = SqliteNotesPersistence(database),
        )
        handleIncomingIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { NotesContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.editingNoteId != null) {
                    store.closeEditor()
                }

                NotesScreen(
                    uiState = uiState,
                    onSearchChange = store::updateSearch,
                    onSearchPillPlaced = { pill, visible ->
                        screenFrames.searchPills.placed(pill, visible)
                        currentScreen()
                    },
                    onToggleLayoutMode = store::toggleLayoutMode,
                    onOpenNote = store::openNote,
                    onCreateNote = { store.createNote() },
                    onCloseEditor = store::closeEditor,
                    onEditorMenuChange = store::setEditorMenuOpen,
                    onControlPlaced = ::controlPlaced,
                    onListPlaced = { coordinates ->
                        listViewport = coordinates
                        currentScreen()
                    },
                    onSnackbarPlaced = { coordinates ->
                        listSnackbar = coordinates
                        currentScreen()
                    },
                    onSavedCardPlaced = ::savedCardPlaced,
                    onCoverChanged = ::coverChanged,
                    onCoverControlPlaced = ::coverControlPlaced,
                    onUpdateTitle = store::updateNoteTitle,
                    onUpdateBody = store::updateNoteBody,
                    onTogglePin = store::togglePin,
                    onSetTint = store::setNoteTint,
                    onToggleChecklistItem = store::toggleChecklistItem,
                    onAddChecklistItem = { noteId -> store.addChecklistItem(noteId) },
                    onUpdateChecklistItemText = store::updateChecklistItemText,
                    onRemoveChecklistItem = store::removeChecklistItem,
                    onClearCompletedChecklist = store::clearCompletedChecklistItems,
                    onAddToChecklist = store::addToChecklist,
                    onDeleteNote = store::deleteNote,
                    onUndoDelete = store::undoDelete,
                    onDismissUndoDelete = store::dismissUndoDelete,
                    onAskAlpha = { visit ->
                        lifecycleScope.launch { store.askAlphaAboutNote(visit) }
                    },
                    onDismissAlphaAnalysis = { store.dismissAlphaAnalysis(it) },
                    onAppendAlphaAnalysis = store::appendAnalysisToNote,
                )
                SideEffect {
                    displayedNotes = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    protected override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenFrames.searchPills.foregroundChanged(topResumed)
    }

    override fun currentScreen(): NotesScreenFrame? {
        val state = displayedNotes?.takeIf { it === store.uiState.value }
        placedControls.entries.removeAll { (control, placed) ->
            (control is NotesScreenControl.ChecklistField || control is NotesScreenControl.ChecklistToggle ||
                control is NotesScreenControl.SavedCard) &&
                !placed.coordinates.isAttached
        }
        val viewport = listViewport?.visibleWindowBounds()
        val listObstructions = listOfNotNull(
            placedControls[NotesScreenControl.NEW_NOTE]?.coordinates?.visibleWindowBounds(),
            listSnackbar?.visibleWindowBounds(),
        )
        val visible = if (state == null) emptySet() else placedControls.filter { (control, placed) ->
            placed.visit === state.editor?.visit && placed.coordinates.isAttached && when (control) {
                is NotesScreenControl.SavedCard -> viewport != null && placed.coordinates.drawnInside(viewport, listObstructions)
                else -> !placed.coordinates.boundsInRoot().isEmpty
            }
        }.keys
        val placedCover = coverPlacements.entries.singleOrNull { (_, coordinates) ->
            coordinates.isAttached && !coordinates.boundsInRoot().isEmpty
        }?.key
        return screenFrames.capture(state, visible, placedCover).also { frame ->
            screenRendered(frame)
            drawnScreen.value = frame
        }
    }

    override fun describeScreen(state: NotesScreenFrame) = store.notesScreenSurface(state)

    private fun savedCardPlaced(card: NotesScreenControl.SavedCard, coordinates: LayoutCoordinates?) {
        if (coordinates == null) placedControls.remove(card) else placedControls[card] = Placement(null, coordinates)
        currentScreen()
    }

    private fun LayoutCoordinates.visibleWindowBounds(): Rect? =
        if (isAttached) boundsInWindow().takeUnless { it.isEmpty } else null

    private fun LayoutCoordinates.drawnInside(viewport: Rect, obstructions: List<Rect>): Boolean {
        val bounds = visibleWindowBounds() ?: return false
        return bounds.width + 1 >= size.width && bounds.height + 1 >= size.height &&
            bounds.left >= viewport.left && bounds.top >= viewport.top &&
            bounds.right <= viewport.right && bounds.bottom <= viewport.bottom &&
            obstructions.none(bounds::overlaps)
    }

    private fun controlPlaced(control: NotesScreenControl, visit: NotesEditorVisit?, coordinates: LayoutCoordinates) {
        if (control is NotesScreenControl.ChecklistToggle) {
            placedControls.remove(control.copy(checked = !control.checked))
        }
        placedControls[control] = Placement(visit, coordinates)
        currentScreen()
    }

    private fun coverControlPlaced(cover: NotesScreenCover, coordinates: LayoutCoordinates) {
        coverPlacements[cover] = coordinates
        currentScreen()
    }

    private fun coverChanged(cover: NotesScreenCover, mounted: Boolean) {
        if (!mounted) coverPlacements.remove(cover)
        screenFrames.coverChanged(cover, mounted)
        currentScreen()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            NotesAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = NotesIntentParser.parse(
            action = intent.action,
            mimeType = intent.type,
            subjectExtra = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            textExtra = intent.getStringExtra(Intent.EXTRA_TEXT),
            createTitleExtra = intent.getStringExtra(EXTRA_CREATE_TITLE),
            createBodyExtra = intent.getStringExtra(EXTRA_CREATE_BODY),
            useStylusMode = intent.getBooleanExtra(NotesIntentParser.EXTRA_USE_STYLUS_MODE, false),
        ) ?: return
        store.createNote(
            initialTitle = parsed.title,
            initialBody = parsed.body,
            openInEditor = parsed.openInEditor,
        )
    }

    companion object {
        const val EXTRA_CREATE_TITLE = "create_title"
        const val EXTRA_CREATE_BODY = "create_body"
    }
}
