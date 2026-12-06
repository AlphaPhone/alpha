package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.app.DirectAction
import android.app.KeyguardManager
import android.app.VoiceInteractor
import android.content.LocusId
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BadParcelableException
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import java.util.function.Consumer
import kotlinx.coroutines.launch

class NotesActivity : ComponentActivity() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaNotesDatabase
    private lateinit var store: NotesStore
    private lateinit var screenActions: NotesScreenActions<VoiceInteractor>
    private var topResumed = false
    private var isActivityResumed by mutableStateOf(false)
    private var displayedNotes: NotesUiState? = null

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
        screenActions = NotesScreenActions(store)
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
                SideEffect { displayedNotes = uiState }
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

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        if (!isTopResumedActivity) screenActions.invalidate()
    }

    override fun onStop() {
        topResumed = false
        screenActions.invalidate()
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun onGetDirectActions(cancellationSignal: CancellationSignal, callback: Consumer<List<DirectAction>>) {
        val caller = screenActionCaller(cancellationSignal)
        val offer = caller?.takeUnless { cancellationSignal.isCanceled }?.let(screenActions::offer)
        callback.accept(if (offer == null) emptyList() else listOf(
            screenDirectAction(offer.searchId, offer.revision, "field", NOTES_SEARCH_LABEL),
            screenDirectAction(offer.layoutId, offer.revision, "button", offer.layoutLabel),
        ))
    }

    override fun onPerformDirectAction(
        actionId: String,
        arguments: Bundle,
        cancellationSignal: CancellationSignal,
        resultListener: Consumer<Bundle>,
    ) {
        val caller = screenActionCaller(cancellationSignal)
        val input = if (caller == null) null else readScreenInput(arguments)
        val applied = caller != null && input != null && !cancellationSignal.isCanceled &&
            screenActions.perform(caller, actionId, input)
        resultListener.accept(Bundle().apply { putString("status", if (applied) "applied" else "refused") })
    }

    private fun screenActionCaller(cancellationSignal: CancellationSignal): VoiceInteractor? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !topResumed ||
            isFinishing || isDestroyed || cancellationSignal.isCanceled ||
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0 ||
            displayedNotes !== store.uiState.value
        ) return null
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return null
        if (keyguard.isKeyguardLocked || keyguard.isDeviceLocked) return null
        val caller = voiceInteractor ?: return null
        val callerPackage = if (caller.isDestroyed) null else runCatching { caller.packageName }.getOrNull()
        if (callerPackage != ALPHA_ASSISTANT_PACKAGE ||
            packageManager.checkSignatures(packageName, ALPHA_ASSISTANT_PACKAGE) != PackageManager.SIGNATURE_MATCH
        ) return null
        return caller
    }

    private fun screenDirectAction(id: String, revision: Long, role: String, label: String): DirectAction =
        DirectAction.Builder(id).setLocusId(LocusId("notes-list")).setExtras(Bundle().apply {
            putString("protocol", "ai.alphacompute.screen.v1")
            putString("view", "notes")
            putString("layer", "notes-list")
            putLong("revision", revision)
            putString("role", role)
            putString("label", label)
        }).build()

    private fun readScreenInput(arguments: Bundle): NotesScreenInput? = try {
        when {
            arguments.isEmpty -> NotesScreenInput.Press
            arguments.size() == 1 -> arguments.getString("value")?.let { NotesScreenInput.Fill(it) }
            else -> null
        }
    } catch (_: BadParcelableException) {
        null
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            NotesAgentOpenHandler.apply(store, verified)
            return
        }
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
        private const val ALPHA_ASSISTANT_PACKAGE = "ai.alphacompute.alphaphone"
        const val EXTRA_CREATE_TITLE = "create_title"
        const val EXTRA_CREATE_BODY = "create_body"
    }
}
