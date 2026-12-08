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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class NotesActivity : ScreenActionActivity<NotesScreenFrame>() {
    private data class Placement(val noteId: String?, val coordinates: LayoutCoordinates)

    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaNotesDatabase
    private lateinit var store: NotesStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedNotes: NotesUiState? = null
    private val drawnScreen = MutableStateFlow<NotesScreenFrame?>(null)
    private val placedControls = mutableMapOf<NotesScreenControl, Placement>()
    private var placedOptions: Pair<NotesScreenCover.Options, LayoutCoordinates>? = null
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
                    onToggleLayoutMode = store::toggleLayoutMode,
                    onOpenNote = store::openNote,
                    onCreateNote = { store.createNote() },
                    onCloseEditor = store::closeEditor,
                    onEditorMenuChange = store::setEditorMenuOpen,
                    onControlPlaced = ::controlPlaced,
                    onCoverChanged = ::coverChanged,
                    onOptionsPlaced = ::optionsPlaced,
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

    override fun currentScreen(): NotesScreenFrame? {
        val state = displayedNotes?.takeIf { it === store.uiState.value }
        placedControls.entries.removeAll { (control, placed) ->
            (control is NotesScreenControl.ChecklistField || control is NotesScreenControl.ChecklistToggle) &&
                !placed.coordinates.isAttached
        }
        val visible = if (state == null) emptySet() else placedControls.filterValues { placed ->
            placed.noteId == state.editingNoteId && placed.coordinates.isAttached &&
                !placed.coordinates.boundsInRoot().isEmpty
        }.keys
        val options = placedOptions?.takeIf { (_, coordinates) ->
            coordinates.isAttached && !coordinates.boundsInRoot().isEmpty
        }?.first
        return screenFrames.capture(state, visible, options).also { frame ->
            screenRendered(frame)
            drawnScreen.value = frame
        }
    }

    override fun describeScreen(state: NotesScreenFrame) = store.notesScreenSurface(state)

    private fun controlPlaced(control: NotesScreenControl, noteId: String?, coordinates: LayoutCoordinates) {
        if (control is NotesScreenControl.ChecklistToggle) {
            placedControls.remove(control.copy(checked = !control.checked))
        }
        placedControls[control] = Placement(noteId, coordinates)
        currentScreen()
    }

    private fun optionsPlaced(cover: NotesScreenCover.Options, coordinates: LayoutCoordinates) {
        placedOptions = cover to coordinates
        currentScreen()
    }

    private fun coverChanged(cover: NotesScreenCover, mounted: Boolean) {
        if (!mounted && placedOptions?.first === cover) placedOptions = null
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
