package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class NotesActivity : ScreenActionActivity<NotesUiState>() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var database: AlphaNotesDatabase
    private lateinit var store: NotesStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        database = AlphaNotesDatabase(applicationContext)
        store = NotesStore(
            transport = transport,
            persistence = SqliteNotesPersistence(database),
        )
        handleIncomingIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState = store.uiState.collectAsState().value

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
                    onUpdateTitle = store::updateNoteTitle,
                    onUpdateBody = store::updateNoteBody,
                    onTogglePin = store::togglePin,
                    onSetTint = store::setNoteTint,
                    onToggleChecklistItem = store::toggleChecklistItem,
                    onAddChecklistItem = { noteId -> store.addChecklistItem(noteId) },
                    onUpdateChecklistItemText = store::updateChecklistItemText,
                    onRemoveChecklistItem = store::removeChecklistItem,
                    onConvertBodyToChecklist = store::convertBodyToChecklist,
                    onDeleteNote = store::deleteNote,
                    onAskAlpha = { noteId ->
                        lifecycleScope.launch { store.askAlphaAboutNote(noteId) }
                    },
                    onDismissAlphaAnalysis = store::dismissAlphaAnalysis,
                    onAppendAlphaAnalysis = store::appendAnalysisToNote,
                )
                SideEffect { screenRendered(uiState) }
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
    }

    override fun onStop() {
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        database.close()
        super.onDestroy()
    }

    override fun currentScreen() = store.uiState.value

    override fun describeScreen(state: NotesUiState) = store.notesScreenSurface(state)

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
            val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
            if (sharedText.isNotEmpty() || sharedSubject.isNotEmpty()) {
                store.createNote(initialTitle = sharedSubject, initialBody = sharedText, openInEditor = true)
            }
            return
        }
        val createTitle = intent.getStringExtra(EXTRA_CREATE_TITLE)?.trim().orEmpty()
        val createBody = intent.getStringExtra(EXTRA_CREATE_BODY)?.trim().orEmpty()
        if (createTitle.isNotEmpty() || createBody.isNotEmpty()) {
            store.createNote(initialTitle = createTitle, initialBody = createBody, openInEditor = false)
        }
    }

    companion object {
        const val EXTRA_CREATE_TITLE = "create_title"
        const val EXTRA_CREATE_BODY = "create_body"
    }
}
