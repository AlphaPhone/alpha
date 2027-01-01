package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.AssistantAgentReply
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesLogicTest {

    private fun fixtureNotes(): List<NoteEntry> = listOf(
        NoteEntry(
            id = "note-groceries",
            title = "Weekend Market",
            body = "",
            checklist = listOf(
                ChecklistItem("g1", "Sourdough loaf", checked = false),
                ChecklistItem("g2", "Honeycrisp apples", checked = false),
                ChecklistItem("g3", "Oat milk", checked = false),
                ChecklistItem("g4", "Fresh basil", checked = false),
                ChecklistItem("g5", "Espresso beans", checked = true),
                ChecklistItem("g6", "Sparkling water", checked = true),
            ),
            isPinned = true,
            tint = NoteTint.SAGE,
            updatedEpochSec = 1_764_708_900L,
            editedLabel = "Edited 2:10 PM",
        ),
        NoteEntry(
            id = "note-design-sync",
            title = "4:30 Design Sync",
            body = "Review type scale and insets.",
            isPinned = true,
            tint = NoteTint.MIST,
            updatedEpochSec = 1_764_707_400L,
            editedLabel = "Edited 1:45 PM",
        ),
        NoteEntry(
            id = "note-packing",
            title = "Flight Checklist",
            body = "",
            checklist = listOf(
                ChecklistItem("p1", "Passport", checked = true),
                ChecklistItem("p2", "65W USB-C charger", checked = false),
                ChecklistItem("p3", "SIM ejector pin", checked = false),
                ChecklistItem("p4", "Earbuds", checked = false),
            ),
            isPinned = false,
            tint = NoteTint.SAND,
            updatedEpochSec = 1_764_700_000L,
            editedLabel = "Edited 11:40 AM",
        ),
        NoteEntry(
            id = "note-coffee",
            title = "Pour-over recipe",
            body = "18g grind, 300g water.",
            isPinned = false,
            tint = NoteTint.DEFAULT,
            updatedEpochSec = 1_764_640_000L,
            editedLabel = "Edited Yesterday",
        ),
    )

    private fun createStore(
        persistence: NotesPersistence = InMemoryNotesPersistence(),
        probe: BinderBrokerProbe = object : BinderBrokerProbe {
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() = Unit
        },
        initialSeedNotes: List<NoteEntry> = emptyList(),
        trashClock: () -> Long = System::currentTimeMillis,
        eraseClip: (String) -> Boolean = { false },
    ): NotesStore {
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        return NotesStore(transport, persistence, initialSeedNotes = initialSeedNotes, trashClock = trashClock, eraseDeviceClip = eraseClip)
    }

    // spec/app/notes/editor.md, "Story: Write a note"
    @Test
    fun emptyDraftSurvivesOnlyItsEditorAndCannotDeleteAnExistingNoteOnClose() {
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence)
        val id = store.createNote()
        store.addToChecklist(id)
        store.updateNoteTitle(id, "  ")
        assertTrue(persistence.loadAll().isEmpty())
        assertTrue(createStore(persistence).uiState.value.notes.isEmpty())
        val task = NotesTask()
        task.rememberEditor(store.uiState.value.editor, null, blank = store.blankForRotation())
        val rotated = createStore(persistence)
        task.restoreEditor(rotated, null)
        assertEquals(id, rotated.uiState.value.editingNoteId)
        assertEquals(1, rotated.uiState.value.editingNote?.checklist?.size)
        rotated.deleteNote(id)
        assertNull(rotated.uiState.value.editor)
        assertTrue(rotated.uiState.value.notes.isEmpty())
        assertTrue(persistence.loadTrash().isEmpty())

        val saved = rotated.createNote(initialTitle = "Saved")
        rotated.updateNoteTitle(saved, "")
        rotated.closeEditor()
        assertEquals(saved, createStore(persistence).uiState.value.notes.single().id)
        assertTrue(persistence.loadTrash().isEmpty())
    }

    // spec/app/notes/editor.md, "More over a new note offers Share, Pin and Delete"
    @Test
    fun pinAndShareNameOnlyBlankNewNotesAcrossTheListAndTrash() {
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence)
        val first = store.createNote()
        store.togglePin(first)
        store.closeEditor()
        assertEquals("New note", persistence.loadAll().single().title)
        assertTrue(persistence.loadAll().single().isPinned)
        val old = store.createNote(initialTitle = "new note #5")
        store.deleteNote(old)
        store.createNote()
        val shown = requireNotNull(store.uiState.value.editingNote)
        assertEquals("New note 6", store.prepareShare(shown)?.title)
        assertNull(store.prepareShare(shown))
        store.closeEditor()
        val kept = store.createNote(initialTitle = "My title")
        store.togglePin(kept)
        assertEquals("My title", store.prepareShare(requireNotNull(store.uiState.value.editingNote))?.title)
        assertEquals(setOf("New note", "New note 6", "My title"), persistence.loadAll().map { it.title }.toSet())
    }

    @Test
    fun deviceEditorRestorationIsSingleUseAndNeverReplaysTheOriginalShare() {
        val task = NotesTask()
        val persistence = InMemoryNotesPersistence()
        val original = createStore(persistence)
        val noteId = original.createNote(initialBody = "shared once")
        original.setEditorMenuOpen(true)
        val previous = requireNotNull(original.uiState.value.editor)
        task.rememberEditor(previous, null)
        val restored = createStore(persistence)
        task.restoreEditor(restored, null)
        val state = restored.uiState.value
        assertEquals(noteId, state.notes.single().id)
        assertEquals(noteId, state.editingNoteId)
        assertFalse(requireNotNull(state.editor).menuOpen)
        assertTrue(state.editor?.visit !== previous.visit)
        restored.closeEditor()
        task.restoreEditor(restored, null)
        assertNull(restored.uiState.value.editor)
    }

    @Test
    fun restoredAccountEditorRequiresSameIdentityAndPreservesPrivateVisit() {
        fun session(owner: String, epoch: Long) = requireNotNull(
            ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${owner.repeat(64)}"}"""),
        )
        val editor = NotesEditor("note-groceries", visit = NotesEditorVisit(publishesDetails = false))
        val store = createStore(initialSeedNotes = fixtureNotes())
        val task = NotesTask()
        for (other in listOf(session("b", 1), session("a", 2))) {
            task.rememberEditor(editor, session("a", 1))
            task.restoreEditor(store, null)
            assertNull(store.uiState.value.editor)
            task.restoreEditor(store, other)
            task.restoreEditor(store, session("a", 1))
            assertNull(store.uiState.value.editor)
        }
        task.rememberEditor(editor, session("a", 1))
        task.restoreEditor(store, session("a", 1))
        val restored = requireNotNull(store.uiState.value.editor)
        assertEquals(editor.noteId, restored.noteId)
        assertFalse(restored.visit.publishesDetails)
    }

    @Test
    fun freshStoreStartsEmptyWithoutSeededDemoNotes() {
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence = persistence)
        assertTrue(store.uiState.value.notes.isEmpty())
        assertTrue(persistence.loadAll().isEmpty())
    }

    @Test
    fun sqliteSchemaAndChecklistCodecRoundTripSpecialCharacters() {
        assertTrue(NotesDbSchema.CREATE_NOTES_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS notes"))
        assertTrue(NotesDbSchema.CREATE_NOTES_TABLE_SQL.contains("checklist_json TEXT NOT NULL"))
        assertTrue(NotesDbSchema.CREATE_META_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS meta"))

        val items = listOf(
            ChecklistItem("c1", "Buy \"oat\" milk", checked = false),
            ChecklistItem("c2", "Pack 65W charger\n+ cable", checked = true),
            ChecklistItem("c3", "", checked = false),
        )
        val encoded = NotesDbSchema.serializeChecklist(items)
        val decoded = NotesDbSchema.deserializeChecklist(encoded)
        assertEquals(items, decoded)
        assertEquals(NoteTint.SAGE, NotesDbSchema.parseTint("SAGE"))
        assertEquals(NoteTint.DEFAULT, NotesDbSchema.parseTint("unknown"))
    }

    @Test
    fun durablePersistenceSurvivesSimulatedProcessRestart() {
        val sharedDb = InMemoryNotesPersistence()
        val firstLaunch = createStore(sharedDb, initialSeedNotes = fixtureNotes())
        val noteId = firstLaunch.createNote(initialTitle = "Persisted Across Kill", initialBody = "SQLite verified")
        firstLaunch.togglePin(noteId)
        firstLaunch.setNoteTint(noteId, NoteTint.MIST)
        firstLaunch.toggleChecklistItem("note-groceries", "g1")

        val relaunched = createStore(sharedDb)
        val reloaded = relaunched.uiState.value.notes.firstOrNull { it.id == noteId }
        assertNotNull("Newly created note must survive restart", reloaded)
        assertEquals("Persisted Across Kill", reloaded!!.title)
        assertEquals("SQLite verified", reloaded.body)
        assertTrue(reloaded.isPinned)
        assertEquals(NoteTint.MIST, reloaded.tint)

        val groceries = relaunched.uiState.value.notes.first { it.id == "note-groceries" }
        assertTrue(groceries.checkedItems.any { it.id == "g1" })
    }

    @Test
    fun togglingChecklistItemUpdatesUncheckedAndCheckedPartitions() {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val before = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertEquals(4, before.uncheckedItems.size)
        assertEquals(2, before.checkedItems.size)

        store.toggleChecklistItem("note-groceries", "g1")
        val after = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertEquals(3, after.uncheckedItems.size)
        assertEquals(3, after.checkedItems.size)
        assertTrue(after.checkedItems.any { it.id == "g1" })

        store.toggleChecklistItem("note-groceries", "g1")
        val reverted = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertEquals(4, reverted.uncheckedItems.size)
    }

    @Test
    fun pinningAndUnpinningMovesNotesBetweenPinnedAndOthersSections() {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val initialPartitions = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "")
        assertEquals(2, initialPartitions.pinned.size)
        assertEquals(2, initialPartitions.others.size)

        store.togglePin("note-packing")
        val afterPin = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "")
        assertEquals(3, afterPin.pinned.size)
        assertEquals("note-packing", afterPin.pinned.first().id)

        store.togglePin("note-groceries")
        val afterUnpin = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "")
        assertEquals(2, afterUnpin.pinned.size)
        assertTrue(afterUnpin.others.any { it.id == "note-groceries" })
    }

    @Test
    fun searchMatchesChecklistItemsAndEmptyNoteDiscardsOnClose() {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val matches = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "sourdough")
        assertEquals("note-groceries", matches.pinned.single().id)
        assertTrue(matches.others.isEmpty())

        val createdId = store.createNote()
        assertEquals(createdId, store.uiState.value.editingNoteId)
        store.closeEditor()
        assertNull(store.uiState.value.notes.firstOrNull { it.id == createdId })
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun namedActionsWorkOnlyOnTheCurrentNotesListAndOnlyOnce() = runTest {
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence, initialSeedNotes = fixtureNotes())
        val assistant = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        val drawn = Channel<NotesScreenFrame?>()
        val frames = NotesScreenFrames { state, control ->
            drawn.receive()?.let { it.state === state && control in it.visible } == true
        }
        val toolbar = setOf<NotesScreenControl>(NotesScreenControl.SEARCH, NotesScreenControl.LIST_OPTIONS, NotesScreenControl.NEW_NOTE)
        var placed = toolbar
        fun frame() = frames.capture(store.uiState.value, placed)
        fun offer() = actions.offer(assistant, frame())
        suspend fun perform(caller: Any, id: String, input: ScreenInput) =
            requireNotNull(actions.perform(caller, frame(), id, input))
        fun ScreenActions.Offer.target(role: String) = targets.single { it.role == role }
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id
        fun press(id: String) = async(start = CoroutineStart.UNDISPATCHED) {
            perform(assistant, id, ScreenInput.Press)
        }
        var searchDrawing: SearchPillDrawing? = SearchPillDrawing("", emptyHintVisible = true)
        val pill = MountedSearchPill { searchDrawing }
        frames.searchPills.foregroundChanged(true)
        val initial = requireNotNull(offer())
        assertTrue(initial.targets.none { it.role == "field" || it.label == "Grid view" })
        frames.listCoverChanged(NotesListCover.BLOCKED, true)
        assertNull(offer())
        frames.listCoverChanged(NotesListCover.BLOCKED, false)
        assertFalse(perform(assistant, initial.id("Search notes"), ScreenInput.Press))
        val expanding = press(requireNotNull(offer()).id("Search notes"))
        assertFalse(expanding.isCompleted)
        placed = setOf(NotesScreenControl.CLOSE_SEARCH)
        frames.searchPills.placed(pill, true)
        drawn.send(frame())
        assertTrue(expanding.await())
        val list = requireNotNull(offer())
        assertEquals(list, offer())

        assertFalse(perform(Any(), list.target("field").id, ScreenInput.Fill("sourdough")))
        assertFalse(perform(assistant, list.target("button").id, ScreenInput.Fill("sourdough")))
        assertFalse(perform(assistant, list.target("field").id, ScreenInput.Fill("sourdough\nextra")))
        assertFalse(perform(assistant, list.target("field").id, ScreenInput.Fill("x".repeat(4001))))
        assertEquals("", store.uiState.value.searchQuery)
        val filling = async(start = CoroutineStart.UNDISPATCHED) {
            perform(assistant, list.target("field").id, ScreenInput.Fill("sourdough"))
        }
        assertEquals("sourdough", store.uiState.value.searchQuery)
        assertFalse(filling.isCompleted)
        searchDrawing = SearchPillDrawing("sourdough", clearVisible = true)
        frame()
        assertTrue(filling.await())
        val filtered = NotesOrganizer.filterAndPartition(store.uiState.value.notes, store.uiState.value.searchQuery)
        assertEquals(listOf("note-groceries"), (filtered.pinned + filtered.others).map { it.id })
        assertFalse(perform(assistant, list.target("field").id, ScreenInput.Fill("replay")))

        val clippedField = requireNotNull(offer()).target("field").id
        searchDrawing = null
        assertFalse(perform(assistant, clippedField, ScreenInput.Fill("outside the viewport")))
        assertEquals("sourdough", store.uiState.value.searchQuery)
        searchDrawing = SearchPillDrawing("sourdough", clearVisible = true)
        val staleField = requireNotNull(offer()).target("field").id
        val leaving = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), staleField, ScreenInput.Fill("design"))
        }
        assertEquals("design", store.uiState.value.searchQuery)
        assertFalse(leaving.isCompleted)
        frames.searchPills.foregroundChanged(false)
        assertNull(leaving.await())
        store.updateSearch("sourdough")
        frames.searchPills.foregroundChanged(true)
        val filteredList = requireNotNull(offer())
        store.openNote("note-groceries")
        assertFalse(perform(assistant, filteredList.id("Close search"), ScreenInput.Press))
        assertNull(offer())
        store.closeEditor()
        assertFalse(perform(assistant, filteredList.id("Close search"), ScreenInput.Press))
        val closing = press(requireNotNull(offer()).id("Close search"))
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(closing.isCompleted)
        frames.searchPills.placed(pill, false)
        placed = toolbar
        drawn.send(frame())
        assertTrue(closing.await())

        suspend fun openOptions(all: Boolean = false): ScreenActions.Offer {
            val opening = press(requireNotNull(offer()).id("Notes options"))
            assertNull(offer())
            frames.listCoverChanged(NotesListMode.OPTIONS, true)
            assertNull(offer())
            val layout = NotesScreenControl.Layout(store.uiState.value.isGridMode)
            placed = toolbar + layout
            if (all) placed = placed + NotesScreenControl.SELECT + NotesScreenControl.NEW_FOLDER + NotesScreenControl.TRASH
            drawn.send(frame())
            assertTrue(opening.await())
            return requireNotNull(offer()).also {
                assertEquals("notes-list-options", it.layer)
                val expected = if (all) setOf("Select", "New folder", "Recently deleted", layout.label) else setOf(layout.label)
                assertEquals(expected, it.targets.map { target -> target.label }.toSet())
                assertEquals(expected.size, it.targets.size)
            }
        }
        suspend fun chooseLayout(id: String) {
            val switching = press(id)
            assertFalse(switching.isCompleted)
            assertNull(offer())
            placed = toolbar
            frames.listCoverChanged(NotesListMode.OPTIONS, false)
            drawn.send(frame())
            assertTrue(switching.await())
        }
        val staleLayout = openOptions().id("Grid view")
        store.openNote("note-groceries")
        frames.listCoverChanged(NotesListMode.OPTIONS, false)
        assertFalse(perform(assistant, staleLayout, ScreenInput.Press))
        store.closeEditor()
        placed = toolbar
        val reopened = openOptions()
        assertFalse(perform(assistant, staleLayout, ScreenInput.Press))
        assertFalse(store.uiState.value.isGridMode)
        chooseLayout(reopened.id("Grid view"))
        assertTrue(store.uiState.value.isGridMode)
        val gridView = openOptions()
        assertFalse(perform(assistant, reopened.id("Grid view"), ScreenInput.Press))
        chooseLayout(gridView.id("List view"))
        assertFalse(store.uiState.value.isGridMode)

        fun swapCover(old: NotesListCover) {
            val panel = store.uiState.value.listMode as NotesListMode.Panel
            frames.listCoverChanged(panel, true)
            assertNull(offer())
            frames.listCoverChanged(old, false)
            val snapshot = NotesContextBuilder.fromState(store.uiState.value)
            assertEquals(panel.heading, snapshot.summary)
            assertTrue(snapshot.metadata.isEmpty())
            assertNull(snapshot.focusedEntityId)
        }
        suspend fun enterOption(label: String, vararg controls: NotesScreenControl): ScreenActions.Offer {
            val entering = press(openOptions(all = true).id(label))
            placed = toolbar + controls.toSet()
            swapCover(NotesListMode.OPTIONS)
            assertFalse(entering.isCompleted)
            drawn.send(frame())
            assertTrue(entering.await())
            return requireNotNull(offer())
        }
        suspend fun returnToList(id: String) {
            val panel = store.uiState.value.listMode as NotesListMode.Panel
            val leaving = press(id)
            placed = toolbar
            assertNull(offer())
            frames.listCoverChanged(panel, false)
            drawn.send(frame())
            assertTrue(leaving.await())
        }

        val saved = persistence.loadAll()
        val emptySelection = enterOption("Select", NotesScreenControl.DONE)
        assertEquals("notes-selection", emptySelection.layer)
        val done = emptySelection.targets.single()
        val selecting = store.uiState.value.listMode
        val selected = NotesListMode.Selecting(setOf("note-groceries"))
        store.showListMode(selected)
        swapCover(selecting as NotesListMode.Selecting)
        assertNull(offer())
        assertFalse(perform(assistant, done.id, ScreenInput.Press))
        store.showListMode(NotesListMode.Selecting())
        swapCover(selected)
        returnToList(requireNotNull(offer()).id("Done"))

        val trash = enterOption("Recently deleted", NotesScreenControl.TRASH_HEADING)
        assertEquals("notes-trash", trash.layer)
        val heading = trash.targets.single()
        assertEquals("heading", heading.role)
        assertFalse(perform(assistant, heading.id, ScreenInput.Press))
        assertFalse(perform(assistant, heading.id, ScreenInput.Fill("private")))
        placed = placed + NotesScreenControl.CLOSE_TRASH
        val closeTrash = requireNotNull(offer()).targets.single()
        assertEquals("Close recently deleted", closeTrash.label)
        returnToList(closeTrash.id)
        assertFalse(perform(assistant, closeTrash.id, ScreenInput.Press))

        suspend fun newFolder() = enterOption("New folder", NotesScreenControl.FOLDER_NAME, NotesScreenControl.CANCEL)
        val draft = newFolder()
        assertEquals("notes-folder-draft", draft.layer)
        assertEquals(setOf("Folder name", "Cancel"), draft.targets.map { it.label }.toSet())
        val field = draft.target("field").id
        val initialDraft = store.uiState.value.listMode as NotesListMode.NewFolder
        val name = "  Private plans  "
        val editing = async(start = CoroutineStart.UNDISPATCHED) {
            perform(assistant, field, ScreenInput.Fill(name))
        }
        assertEquals(name, (store.uiState.value.listMode as NotesListMode.NewFolder).name)
        assertNull(offer())
        swapCover(initialDraft)
        assertFalse(editing.isCompleted)
        drawn.send(frame())
        assertTrue(editing.await())
        val edited = requireNotNull(offer())
        assertFalse(perform(assistant, draft.id("Cancel"), ScreenInput.Press))
        assertTrue(persistence.loadFolders().isEmpty())
        returnToList(edited.id("Cancel"))
        val fresh = newFolder()
        assertFalse(perform(assistant, field, ScreenInput.Fill("stale")))
        assertFalse(perform(assistant, edited.id("Cancel"), ScreenInput.Press))
        assertEquals("", (store.uiState.value.listMode as NotesListMode.NewFolder).name)
        returnToList(fresh.id("Cancel"))
        assertTrue(persistence.loadFolders().isEmpty())
        assertEquals(saved, persistence.loadAll())

        store.updateSearch("sourdough")
        placed = setOf(NotesScreenControl.CLOSE_SEARCH)
        frames.searchPills.placed(pill, true)
        val beforePause = requireNotNull(offer())
        actions.invalidate()
        assertFalse(perform(assistant, beforePause.target("field").id, ScreenInput.Fill("")))
        val visible = requireNotNull(offer())
        val emptying = async(start = CoroutineStart.UNDISPATCHED) {
            perform(assistant, visible.target("field").id, ScreenInput.Fill(""))
        }
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(emptying.isCompleted)
        searchDrawing = SearchPillDrawing("", clearVisible = true)
        frame()
        runCurrent()
        assertFalse(emptying.isCompleted)
        searchDrawing = SearchPillDrawing("", emptyHintVisible = true)
        frame()
        assertTrue(emptying.await())

        fun clearSearch() = requireNotNull(offer()).targets.singleOrNull { it.label == CLEAR_SEARCH_LABEL }
        assertNull(clearSearch())
        store.updateSearch(" ")
        searchDrawing = SearchPillDrawing(" ", clearVisible = true)
        val clippedClear = requireNotNull(clearSearch())
        searchDrawing = null
        assertFalse(perform(assistant, clippedClear.id, ScreenInput.Press))
        assertEquals(" ", store.uiState.value.searchQuery)
        searchDrawing = SearchPillDrawing(" ", clearVisible = true)
        val clear = requireNotNull(clearSearch())
        val clearing = async(start = CoroutineStart.UNDISPATCHED) { perform(assistant, clear.id, ScreenInput.Press) }
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(clearing.isCompleted)
        searchDrawing = SearchPillDrawing("", emptyHintVisible = true)
        frame()
        assertTrue(clearing.await())
        assertNull(clearSearch())
        assertFalse(perform(assistant, clear.id, ScreenInput.Press))

        val first = store.uiState.value.notes.single { it.id == "note-groceries" }
        val second = store.uiState.value.notes.single { it.id == "note-design-sync" }
        val blankId = store.createNote(openInEditor = false)
        val blank = store.uiState.value.notes.single { it.id == blankId }
        val firstCard = NotesScreenControl.SavedCard(first, 1)
        val secondCard = NotesScreenControl.SavedCard(second, 2)
        placed = setOf(secondCard, NotesScreenControl.SavedCard(blank, 3))
        fun ScreenActions.Offer.savedCards() = targets.filter { it.label.startsWith("Open note in position ") }
        val oneVisible = requireNotNull(offer())
        assertEquals(listOf("Open note in position 2"), oneVisible.savedCards().map { it.label })
        store.updateSearch("Design Sync")
        assertFalse(perform(assistant, oneVisible.savedCards().single().id, ScreenInput.Press))
        placed = setOf(NotesScreenControl.SavedCard(second, 1))
        assertEquals(listOf("Open note in position 1"), requireNotNull(offer()).savedCards().map { it.label })

        store.updateSearch("")
        placed = setOf(firstCard, secondCard)
        val beforeClipping = requireNotNull(offer())
        assertEquals(listOf("Open note in position 1", "Open note in position 2"), beforeClipping.savedCards().map { it.label })
        placed = setOf(firstCard)
        assertFalse(perform(assistant, beforeClipping.savedCards()[1].id, ScreenInput.Press))
        placed = setOf(firstCard, NotesScreenControl.SavedCard(second, 2))
        assertFalse(perform(assistant, beforeClipping.savedCards()[1].id, ScreenInput.Press))

        val beforeUndo = requireNotNull(offer())
        store.deleteNote(blankId)
        assertFalse(perform(assistant, beforeUndo.savedCards()[1].id, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).savedCards().isEmpty())
        assertEquals(blankId, store.uiState.value.recentlyDeletedNote?.id)
        store.undoDelete()
        val beforeOpen = persistence.loadAll()
        val row = requireNotNull(offer()).savedCards().last()
        val opened = async(start = CoroutineStart.UNDISPATCHED) { perform(assistant, row.id, ScreenInput.Press) }
        assertFalse(opened.isCompleted)
        assertEquals(second, store.uiState.value.editingNote)
        val context = NotesContextBuilder.fromState(store.uiState.value)
        assertEquals(listOf("/notes/editor", "Note editor", null, emptyMap<String, String>()),
            listOf(context.route, context.summary, context.focusedEntityId, context.metadata))
        val wire = context.toBoundedSnapshotJson()
        assertTrue(listOf(second.id, second.title, second.body).none { wire.contains(it) })
        placed = setOf(NotesScreenControl.BACK)
        drawn.send(frame())
        assertTrue(opened.await())
        store.closeEditor()
        assertEquals(beforeOpen, persistence.loadAll())
        assertFalse(perform(assistant, row.id, ScreenInput.Press))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun editorControlsKeepTheCurrentVisibleNoteAndUseItsAutosave() = runTest {
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence)
        val assistant = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        var drawTint = false
        var drawnToggle: NotesScreenControl.ChecklistToggle? = null
        var editReceipt = CompletableDeferred<NotesScreenFrame?>()
        var menuReceipt = CompletableDeferred<NotesScreenFrame?>()
        val frames = NotesScreenFrames { state, control ->
            when (control) {
                NotesScreenControl.MORE_OPTIONS, NotesScreenControl.CLOSE_OPTIONS, NotesScreenControl.OPTIONS_DRAWN ->
                    menuReceipt.await()?.let { it.state === state && control in it.visible } == true
                NotesScreenControl.BACK, NotesScreenControl.LIST_OPTIONS, NotesScreenControl.CLOSE_SEARCH,
                NotesScreenControl.TITLE, NotesScreenControl.BODY, is NotesScreenControl.ChecklistField ->
                    editReceipt.await()?.let { it.state === state && control in it.visible } == true
                is NotesScreenControl.Tint -> drawTint && state.editingNote?.tint == control.tint
                is NotesScreenControl.ChecklistToggle -> control == drawnToggle &&
                    state.editingNote?.checklist?.any { it.id == control.itemId && it.checked == control.checked } == true
                else -> false
            }
        }
        var placed: Set<NotesScreenControl> = setOf(NotesScreenControl.NEW_NOTE, NotesScreenControl.LIST_OPTIONS)
        var placedOptions: NotesScreenCover.Options? = null
        fun frame() = frames.capture(store.uiState.value, placed, placedOptions)
        fun offer() = actions.offer(assistant, frame())
        suspend fun perform(action: String, input: ScreenInput) = requireNotNull(actions.perform(assistant, frame(), action, input))
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id
        suspend fun afterDraw(action: String, input: ScreenInput, draw: () -> Unit = {}): Boolean? {
            editReceipt = CompletableDeferred()
            val pending = async(start = CoroutineStart.UNDISPATCHED) { actions.perform(assistant, frame(), action, input) }
            assertFalse(pending.isCompleted)
            assertFalse(perform(action, input))
            draw()
            editReceipt.complete(frame())
            return pending.await()
        }

        val list = requireNotNull(offer())
        assertEquals(listOf("Notes options", "New note"), list.targets.map { it.label })
        val toolbar = placed
        val options = async(start = CoroutineStart.UNDISPATCHED) { perform(list.id("Notes options"), ScreenInput.Press) }
        frames.listCoverChanged(NotesListMode.OPTIONS, true)
        placed = toolbar + NotesScreenControl.NEW_FOLDER + NotesScreenControl.TRASH
        menuReceipt.complete(frame())
        assertTrue(options.await())
        assertEquals(listOf("New folder", "Recently deleted"), requireNotNull(offer()).targets.map { it.label })
        store.showListMode(NotesListMode.LIST)
        frames.listCoverChanged(NotesListMode.OPTIONS, false)
        placed = toolbar
        menuReceipt = CompletableDeferred()
        assertFalse(perform(list.id("New note"), ScreenInput.Press))
        assertEquals(true, afterDraw(requireNotNull(offer()).id("New note"), ScreenInput.Press) {
            placed = setOf(NotesScreenControl.BACK)
        })
        val noteId = requireNotNull(store.uiState.value.editingNoteId)
        assertEquals(noteId, store.blankForRotation()?.id)
        assertTrue(persistence.loadAll().isEmpty())
        placed = setOf(NotesScreenControl.BACK, NotesScreenControl.MORE_OPTIONS, NotesScreenControl.TITLE)
        val clipped = requireNotNull(offer())
        assertEquals("notes-editor", clipped.layer)
        assertEquals(setOf("Back" to "button", "More options" to "button", "Title" to "field"), clipped.targets.map { it.label to it.role }.toSet())

        val opened = async(start = CoroutineStart.UNDISPATCHED) { perform(clipped.id("More options"), ScreenInput.Press) }
        assertNull(offer())
        val popup = NotesScreenCover.Options(requireNotNull(store.uiState.value.editor).visit)
        frames.coverChanged(popup, true)
        assertNull(offer())
        placedOptions = popup
        assertFalse(opened.isCompleted)
        menuReceipt.complete(frame())
        assertTrue(opened.await())
        val firstMenu = requireNotNull(offer())
        assertEquals("notes-editor-options", firstMenu.layer)
        assertEquals(listOf("Close note options" to "button"), firstMenu.targets.map { it.label to it.role })
        assertFalse(perform(firstMenu.id("Close note options"), ScreenInput.Fill("private draft")))

        store.setEditorMenuOpen(false)
        assertNull(offer())
        frames.coverChanged(popup, false)
        assertFalse(perform(clipped.id("Title"), ScreenInput.Fill("stale menu target")))
        val beforeOwnerOpenedMenu = requireNotNull(offer())
        store.setEditorMenuOpen(true)
        val reopenedPopup = NotesScreenCover.Options(requireNotNull(store.uiState.value.editor).visit)
        frames.coverChanged(reopenedPopup, true)
        assertNull(offer())
        placedOptions = reopenedPopup
        val currentMenu = requireNotNull(offer())
        assertFalse(perform(firstMenu.id("Close note options"), ScreenInput.Press))
        menuReceipt = CompletableDeferred()
        val closed = async(start = CoroutineStart.UNDISPATCHED) { perform(currentMenu.id("Close note options"), ScreenInput.Press) }
        assertNull(offer())
        assertFalse(closed.isCompleted)
        frames.coverChanged(reopenedPopup, false)
        menuReceipt.complete(frame())
        assertTrue(closed.await())
        assertEquals(noteId, store.uiState.value.editingNoteId)
        assertTrue(requireNotNull(store.uiState.value.editingNote).title.isEmpty())
        assertTrue(persistence.loadAll().isEmpty())
        assertFalse(perform(beforeOwnerOpenedMenu.id("Title"), ScreenInput.Fill("stale owner menu target")))

        placed = placed + NotesScreenControl.BODY
        val visible = requireNotNull(offer())
        assertEquals(true, afterDraw(visible.id("Title"), ScreenInput.Fill("Prototype note")))
        assertFalse(perform(visible.id("Back"), ScreenInput.Press))
        val titled = requireNotNull(offer())
        val body = "A locally saved example\nSecond line"
        assertFalse(perform(titled.id("Note"), ScreenInput.Fill("Not\u0000saved")))
        assertEquals(true, afterDraw(titled.id("Note"), ScreenInput.Fill(body)))
        assertNull(afterDraw(requireNotNull(offer()).id("Note"), ScreenInput.Fill("Covered edit")) {
            placed = placed - NotesScreenControl.BODY
        })
        assertEquals("Covered edit", persistence.loadAll().single { it.id == noteId }.body)
        placed = placed + NotesScreenControl.BODY
        assertNull(afterDraw(requireNotNull(offer()).id("Note"), ScreenInput.Fill(body)) {
            store.updateNoteBody(noteId, "Owner edit")
            store.updateNoteBody(noteId, body)
        })
        assertNull(afterDraw(requireNotNull(offer()).id("Title"), ScreenInput.Fill("Prototype note")) {
            store.closeEditor()
            store.openNote(noteId)
        })
        val saved = persistence.loadAll().single { it.id == noteId }
        assertEquals("Prototype note" to body, saved.title to saved.body)

        val sage = NotesScreenControl.Tint(NoteTint.SAGE)
        val mist = NotesScreenControl.Tint(NoteTint.MIST)
        val otherNotes = persistence.loadAll().filterNot { it.id == noteId }
        placed = setOf(sage, mist)
        val colors = requireNotNull(offer())
        assertEquals(mapOf(sage.label to "button", mist.label to "button"), colors.targets.associate { it.label to it.role })
        assertNull(actions.perform(assistant, frame(), colors.id(sage.label), ScreenInput.Press))
        assertEquals(NoteTint.SAGE, persistence.loadAll().single { it.id == noteId }.tint)
        assertFalse(perform(colors.id(mist.label), ScreenInput.Press))
        drawTint = true
        val afterSage = requireNotNull(offer())
        assertEquals(mapOf(sage.label to "selected", mist.label to "button"), afterSage.targets.associate { it.label to it.role })
        assertFalse(perform(afterSage.id(sage.label), ScreenInput.Press))
        assertTrue(perform(afterSage.id(mist.label), ScreenInput.Press))
        assertEquals(NoteTint.MIST, persistence.loadAll().single { it.id == noteId }.tint)
        assertEquals(
            mapOf(sage.label to "button", mist.label to "selected"),
            requireNotNull(offer()).targets.associate { it.label to it.role },
        )
        assertEquals(otherNotes, persistence.loadAll().filterNot { it.id == noteId })

        val editorButtons = setOf(NotesScreenControl.MORE_OPTIONS, NotesScreenControl.CHECKLIST)
        placed = editorButtons + NotesScreenControl.PIN
        val editorActions = requireNotNull(offer())
        assertEquals(setOf("More options", "Add checklist"), editorActions.targets.map { it.label }.toSet())
        val visit = requireNotNull(store.uiState.value.editor).visit
        for ((label, pinned) in listOf("Pin note" to true, "Unpin note" to false)) {
            store.setEditorMenuOpen(true)
            val optionsCover = NotesScreenCover.Options(visit)
            frames.coverChanged(optionsCover, true)
            placedOptions = optionsCover
            placed = editorButtons + NotesScreenControl.PIN
            val menu = requireNotNull(offer())
            assertEquals("notes-editor-options", menu.layer)
            assertEquals(setOf("Close note options", label), menu.targets.map { it.label }.toSet())
            placed = editorButtons
            assertFalse(perform(menu.id(label), ScreenInput.Press))
            assertEquals(listOf("Close note options"), requireNotNull(offer()).targets.map { it.label })
            assertEquals(!pinned, persistence.loadAll().single { it.id == noteId }.isPinned)

            placed = editorButtons + NotesScreenControl.PIN
            val press = requireNotNull(offer()).id(label)
            menuReceipt = CompletableDeferred()
            val change = async(start = CoroutineStart.UNDISPATCHED) { perform(press, ScreenInput.Press) }
            assertNull(offer())
            assertFalse(change.isCompleted)
            frames.coverChanged(optionsCover, false)
            placedOptions = null
            placed = editorButtons
            menuReceipt.complete(frame())
            assertTrue(change.await())
            assertFalse(perform(press, ScreenInput.Press))
            assertEquals(visit, store.uiState.value.editor?.visit)
            assertEquals(noteId, store.uiState.value.editingNoteId)
            assertEquals(pinned, persistence.loadAll().single { it.id == noteId }.isPinned)
            assertEquals(otherNotes, persistence.loadAll().filterNot { it.id == noteId })
            assertFalse(perform(editorActions.id("Add checklist"), ScreenInput.Press))
        }
        assertEquals(true, afterDraw(requireNotNull(offer()).id("Add checklist"), ScreenInput.Press) {
            val first = requireNotNull(store.uiState.value.editingNote).checklist.first()
            placed = setOf(NotesScreenControl.ADD_ITEM, NotesScreenControl.ChecklistField(first.id))
        })
        assertEquals(true, afterDraw(requireNotNull(offer()).id("List item"), ScreenInput.Press) {
            val added = requireNotNull(store.uiState.value.editingNote).checklist.last()
            placed = setOf(NotesScreenControl.ChecklistField(added.id))
        })
        val checklist = persistence.loadAll().single { it.id == noteId }.checklist
        val unchecked = NotesScreenControl.ChecklistToggle(checklist[1].id, checked = false)
        val checked = unchecked.copy(checked = true)
        placed = setOf(
            NotesScreenControl.BACK,
            NotesScreenControl.ChecklistField(checklist[1].id),
            unchecked,
        )
        val checklistControls = placed
        val beforeCover = requireNotNull(offer())
        placed = setOf(NotesScreenControl.BACK)
        assertFalse(perform(beforeCover.id("Check item 2"), ScreenInput.Press))
        assertFalse(perform(beforeCover.id("Checklist item 2"), ScreenInput.Fill("Covered")))
        assertEquals(listOf("Back"), requireNotNull(offer()).targets.map { it.label })
        assertEquals(checklist, persistence.loadAll().single { it.id == noteId }.checklist)
        placed = checklistControls
        val drawnChecklist = requireNotNull(offer())
        assertEquals(
            setOf("Back" to "button", "Checklist item 2" to "field", "Check item 2" to "button"),
            drawnChecklist.targets.map { it.label to it.role }.toSet(),
        )
        assertNull(afterDraw(drawnChecklist.id("Checklist item 2"), ScreenInput.Fill("First draft")) {
            placed = setOf(NotesScreenControl.BACK, NotesScreenControl.ChecklistField(checklist[0].id))
        })
        placed = checklistControls
        assertEquals(true, afterDraw(requireNotNull(offer()).id("Checklist item 2"), ScreenInput.Fill("Pack the adapter")))
        assertFalse(perform(drawnChecklist.id("Check item 2"), ScreenInput.Press))
        drawnToggle = checked
        assertTrue(perform(requireNotNull(offer()).id("Check item 2"), ScreenInput.Press))
        val withCompletedRow = persistence.loadAll().single { it.id == noteId }
        assertEquals(listOf(checked.itemId), withCompletedRow.checkedItems.map { it.id })
        assertEquals(listOf(checklist[0].id, checklist[2].id), withCompletedRow.uncheckedItems.map { it.id })

        placed = (placed - unchecked) + checked
        drawnToggle = unchecked
        val completed = requireNotNull(offer())
        assertTrue(perform(completed.id("Uncheck item 2"), ScreenInput.Press))
        assertTrue(persistence.loadAll().single { it.id == noteId }.checkedItems.isEmpty())

        placed = (placed - checked) + unchecked
        drawnToggle = null
        val visibleBeforeMovingOffscreen = requireNotNull(offer())
        assertNull(actions.perform(assistant, frame(), visibleBeforeMovingOffscreen.id("Check item 2"), ScreenInput.Press))
        val settled = persistence.loadAll().single { it.id == noteId }
        assertEquals(withCompletedRow.checklist, settled.checklist)
        assertEquals(listOf("A locally saved example", "Pack the adapter", ""), settled.checklist.map { it.text })
        placed = setOf(NotesScreenControl.BACK, NotesScreenControl.ChecklistField(checklist[0].id))
        assertFalse(perform(drawnChecklist.id("Checklist item 2"), ScreenInput.Fill("Retired checklist field")))
        assertEquals(setOf("Back", "Checklist item 1"), requireNotNull(offer()).targets.map { it.label }.toSet())

        val registeredBack = requireNotNull(offer())
        assertEquals(true, afterDraw(registeredBack.id("Back"), ScreenInput.Press) { placed = toolbar })
        assertNull(store.uiState.value.editingNoteId)
        assertEquals(settled, persistence.loadAll().single { it.id == noteId })
        store.openNote(noteId)
        placed = setOf(NotesScreenControl.BACK, NotesScreenControl.DONE)
        val done = requireNotNull(offer()).id("Done")
        assertFalse(perform(done, ScreenInput.Fill("other")))
        assertEquals(true, afterDraw(done, ScreenInput.Press) { placed = toolbar })
        assertNull(store.uiState.value.editingNoteId)
        assertEquals(settled, persistence.loadAll().single { it.id == noteId })
        placed = setOf(NotesScreenControl.NEW_NOTE)
        assertEquals(true, afterDraw(requireNotNull(offer()).id("New note"), ScreenInput.Press) {
            placed = setOf(NotesScreenControl.BACK, NotesScreenControl.DONE)
        })
        val blankId = requireNotNull(store.uiState.value.editingNoteId)
        assertFalse(perform(registeredBack.id("Back"), ScreenInput.Press))
        assertFalse(perform(done, ScreenInput.Press))
        assertEquals(true, afterDraw(requireNotNull(offer()).id("Back"), ScreenInput.Press) { placed = toolbar })
        assertFalse(persistence.loadAll().any { it.id == blankId })
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun noteAnalysisReturnsToTheSameEditorVisitAndAppendsOnce() = runTest {
        val replies = Channel<CompletableDeferred<String>>(Channel.UNLIMITED)
        val liveProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val reply = CompletableDeferred<String>()
                replies.send(reply)
                return BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = reply.await(),
                )
            }
        }
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence, liveProbe, fixtureNotes())
        val initial = persistence.loadAll().associate { it.id to it.body }
        store.openNote("note-packing")
        fun editor() = requireNotNull(store.uiState.value.editor)
        val retiredVisit = editor().visit
        val retired = async { store.askAlphaAboutNote(retiredVisit) }
        val retiredReply = replies.receive()
        store.openNote("note-coffee")
        val coffeeVisit = editor().visit
        val coffee = async { store.askAlphaAboutNote(coffeeVisit) }
        val coffeeReply = replies.receive()
        retiredReply.complete("""{"summary":"A delayed result from the packing list."}""")
        retired.await()
        assertTrue(editor().analysis is NotesAnalysis.Pending)
        assertEquals(initial, persistence.loadAll().associate { it.id to it.body })
        coffeeReply.complete("""{"summary":"Warm the cup before starting the pour-over."}""")
        coffee.await()
        val oldCoffee = requireNotNull(editor().readyAnalysis)
        store.openNote("note-coffee")
        store.appendAnalysisToNote(oldCoffee)
        assertEquals(initial, persistence.loadAll().associate { it.id to it.body })
        store.askAlphaAboutNote(coffeeVisit)
        assertTrue(replies.tryReceive().isFailure)

        store.openNote("note-packing")
        val assistant = Any()
        val dismissedEditor = CompletableDeferred<NotesScreenFrame?>()
        val frames = NotesScreenFrames { state, control ->
            dismissedEditor.await()?.let { it.state === state && control in it.visible } == true
        }
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        var placedCover: NotesScreenCover.Analysis? = null
        fun frame() = frames.capture(store.uiState.value, setOf(NotesScreenControl.MORE_OPTIONS), placedCover)
        fun offer() = actions.offer(assistant, frame())
        val beforeAnalysis = requireNotNull(offer())
        val currentVisit = editor().visit
        val current = async { store.askAlphaAboutNote(currentVisit) }
        replies.receive().complete("""{"summary":"3 flight items left to pack before departure.","actionItems":["Pack 65W USB-C GaN charger","Pack SIM ejector pin"]}""")
        current.await()
        val ready = requireNotNull(editor().readyAnalysis)
        assertFalse(AntiSlopGuard.containsCannedAck(ready.result.summary))
        assertEquals("3 flight items left to pack before departure.", ready.result.summary)
        assertNull(offer())
        assertFalse(store.dismissAlphaAnalysis(oldCoffee))
        store.appendAnalysisToNote(oldCoffee)
        assertEquals(initial, persistence.loadAll().associate { it.id to it.body })

        store.appendAnalysisToNote(ready)
        store.appendAnalysisToNote(ready)
        assertNull(editor().readyAnalysis)
        assertEquals(false, actions.perform(assistant, frame(), beforeAnalysis.targets.single().id, ScreenInput.Press))
        val saved = persistence.loadAll().associate { it.id to it.body }
        assertEquals("3 flight items left to pack before departure.\n• Pack 65W USB-C GaN charger\n• Pack SIM ejector pin", saved["note-packing"])
        assertEquals(initial - "note-packing", saved - "note-packing")

        val preparingSheet = async { store.askAlphaAboutNote(currentVisit) }
        replies.receive().complete("""{"summary":"Keep these analysis details on the phone."}""")
        preparingSheet.await()
        val popup = NotesScreenCover.Analysis(currentVisit, requireNotNull(editor().readyAnalysis))
        frames.coverChanged(popup, true)
        assertNull(offer())
        placedCover = popup
        val analysisSheet = requireNotNull(offer())
        assertEquals("notes-editor-analysis", analysisSheet.layer)
        val close = analysisSheet.targets.single()
        assertEquals("Close note analysis" to "button", close.label to close.role)
        val dismissed = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), close.id, ScreenInput.Press)
        }
        assertNull(offer())
        assertFalse(dismissed.isCompleted)
        frames.coverChanged(popup, false)
        dismissedEditor.complete(frame())
        assertEquals(true, dismissed.await())
        assertEquals(currentVisit, editor().visit)
        assertEquals(saved, persistence.loadAll().associate { it.id to it.body })
        val returned = requireNotNull(offer())
        assertEquals("More options", returned.targets.single().label)
        assertEquals(false, actions.perform(assistant, frame(), close.id, ScreenInput.Press))
    }

    @Test
    fun contextBuilderOmitsRawBodyAndAgentOpenNavigatesCreatesAndReportsMissing() = runTest {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val created = store.createNote(
            initialTitle = "Budget",
            initialBody = "Confidential account number 998877",
            openInEditor = true,
        )
        val snapshot = NotesContextBuilder.fromState(store.uiState.value)
        val wireJson = snapshot.toBoundedSnapshotJson()
        assertEquals("notes", snapshot.view)
        assertEquals("editor", snapshot.screen)
        assertEquals(created, snapshot.focusedEntityId)
        assertEquals("Budget", snapshot.summary)
        assertFalse(wireJson.contains("998877"))

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openExisting = VerifiedAgentOpen(
            uri = "alpha://notes/note/note-packing",
            claimId = "n-1",
            ticket = 1,
            nonce = "x-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openExisting))
        assertEquals("note-packing", store.uiState.value.editingNoteId)
        assertEquals(true to null, replies.last())

        store.beginVoiceRecording("note-packing")
        val inProgress = store.uiState.value
        val reopen = VerifiedAgentOpen(
            uri = "alpha://notes/list",
            claimId = "during-take",
            ticket = 1,
            nonce = "during-take",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertFalse(NotesAgentOpenHandler.apply(store, reopen))
        assertFalse(replies.last().first)
        assertEquals(inProgress, store.uiState.value)
        store.cancelVoiceRecording()

        val countBeforeTitleParam = store.uiState.value.notes.size
        val openExistingWithTitleParam = VerifiedAgentOpen(
            uri = "alpha://notes/note/note-packing?title=Ignored",
            claimId = "n-1b",
            ticket = 1,
            nonce = "x-1b",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openExistingWithTitleParam))
        assertEquals("note-packing", store.uiState.value.editingNoteId)
        assertEquals(countBeforeTitleParam, store.uiState.value.notes.size)
        assertEquals(true to null, replies.last())

        val openListWithTitleParam = VerifiedAgentOpen(
            uri = "alpha://notes/list?title=Ignored",
            claimId = "n-1c",
            ticket = 1,
            nonce = "x-1c",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openListWithTitleParam))
        assertNull(store.uiState.value.editingNoteId)
        assertEquals(countBeforeTitleParam, store.uiState.value.notes.size)
        assertEquals(true to null, replies.last())

        val openNew = VerifiedAgentOpen(
            uri = "alpha://native_notes/new?title=Grocery+List",
            claimId = "n-2",
            ticket = 2,
            nonce = "x-2",
            payload = """{"body":"Oat milk"}""",
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openNew))
        assertEquals("Grocery List", store.uiState.value.editingNote?.title)
        assertEquals("Oat milk", store.uiState.value.editingNote?.body)

        val openMissing = VerifiedAgentOpen(
            uri = "alpha://notes/note/does-not-exist",
            claimId = "n-3",
            ticket = 3,
            nonce = "x-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertFalse(NotesAgentOpenHandler.apply(store, openMissing))
        assertEquals(false to "NotFound", replies.last())
    }

    @Test
    fun shareFormatterFormatsTitleBodyAndChecklistMarkers() {
        val note = NoteEntry(
            id = "n-share",
            title = "Trip Prep",
            body = "Leave by 6 AM.",
            checklist = listOf(
                ChecklistItem("i1", "Passport", checked = true),
                ChecklistItem("i2", "Charger", checked = false),
                ChecklistItem("i3", "   ", checked = false),
            ),
            updatedEpochSec = 10L,
            editedLabel = "Now",
        )
        assertEquals(
            "Trip Prep\n\nLeave by 6 AM.\n\n[x] Passport\n[ ] Charger",
            NotesShareFormatter.format(note),
        )
    }

    @Test
    fun deleteSupportsSingleStepUndoAndClearCompletedPersistsCleanly() {
        val persistence = InMemoryNotesPersistence()
        val store = createStore(persistence = persistence, initialSeedNotes = fixtureNotes())
        val initialCount = store.uiState.value.notes.size

        store.deleteNote("note-groceries")
        assertEquals(initialCount - 1, store.uiState.value.notes.size)
        assertNull(store.uiState.value.notes.firstOrNull { it.id == "note-groceries" })
        assertEquals("note-groceries", store.uiState.value.recentlyDeletedNote?.id)
        assertFalse(persistence.loadAll().any { it.id == "note-groceries" })

        store.undoDelete()
        assertEquals(initialCount, store.uiState.value.notes.size)
        assertNull(store.uiState.value.recentlyDeletedNote)
        assertTrue(persistence.loadAll().any { it.id == "note-groceries" })

        store.clearCompletedChecklistItems("note-groceries")
        val cleaned = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertTrue(cleaned.checkedItems.isEmpty())
        assertEquals(4, cleaned.uncheckedItems.size)
        val persisted = persistence.loadAll().first { it.id == "note-groceries" }
        assertTrue(persisted.checkedItems.isEmpty())
        assertEquals(4, persisted.uncheckedItems.size)
    }

    @Test
    fun closingBlankChecklistNoteDiscardsEmptyNoteAndAskAlphaFailureResetsLoading() = runTest {
        val persistence = InMemoryNotesPersistence()
        val throwingTransport = object : AlphaAgentTransport {
            override val connectionState: StateFlow<AgentConnectionState> =
                MutableStateFlow(AgentConnectionState())
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun refreshRuntimeStatus() = Unit
            override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
                throw IllegalStateException("unavailable")
            }
            override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
            override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
                throw IllegalStateException("broker failure")
            }
        }
        val store = NotesStore(throwingTransport, persistence, initialSeedNotes = fixtureNotes())

        val blankChecklistId = store.createNote()
        store.addToChecklist(blankChecklistId)
        assertEquals(1, store.uiState.value.editingNote!!.checklist.size)
        store.closeEditor()
        assertNull(store.uiState.value.notes.firstOrNull { it.id == blankChecklistId })
        assertFalse(persistence.loadAll().any { it.id == blankChecklistId })

        store.openNote("note-packing")
        val visit = requireNotNull(store.uiState.value.editor).visit
        store.askAlphaAboutNote(visit)
        assertEquals(NotesAnalysis.Idle, store.uiState.value.editor?.analysis)
    }

    @Test
    fun notesIntentParserHandlesCreateNoteRoleIntentStylusExtraAndShareText() {
        val bareCreateNote = requireNotNull(
            NotesIntentParser.parse(
                action = NotesIntentParser.ACTION_CREATE_NOTE,
                mimeType = null,
                subjectExtra = null,
                textExtra = null,
                createTitleExtra = null,
                createBodyExtra = null,
                useStylusMode = true,
            ),
        )
        assertEquals("", bareCreateNote.title)
        assertEquals("", bareCreateNote.body)
        assertTrue(bareCreateNote.openInEditor)
        assertTrue(bareCreateNote.useStylusMode)

        val prefilledCreateNote = requireNotNull(
            NotesIntentParser.parse(
                action = NotesIntentParser.ACTION_CREATE_NOTE,
                mimeType = "text/plain",
                subjectExtra = "Quick Idea",
                textExtra = "Sketch widget layout",
                createTitleExtra = null,
                createBodyExtra = null,
                useStylusMode = false,
            ),
        )
        assertEquals("Quick Idea", prefilledCreateNote.title)
        assertEquals("Sketch widget layout", prefilledCreateNote.body)
        assertTrue(prefilledCreateNote.openInEditor)
        assertFalse(prefilledCreateNote.useStylusMode)

        val store = createStore()
        val createdId = store.createNote(
            initialTitle = prefilledCreateNote.title,
            initialBody = prefilledCreateNote.body,
            openInEditor = prefilledCreateNote.openInEditor,
        )
        assertEquals(createdId, store.uiState.value.editingNoteId)
        assertEquals("Quick Idea", store.uiState.value.editingNote?.title)
        assertEquals("Sketch widget layout", store.uiState.value.editingNote?.body)

        val plainShare = requireNotNull(
            NotesIntentParser.parse(
                action = NotesIntentParser.ACTION_SEND,
                mimeType = "text/plain",
                subjectExtra = "Excerpt",
                textExtra = "Body line",
                createTitleExtra = null,
                createBodyExtra = null,
            ),
        )
        assertEquals("Excerpt", plainShare.title)
        assertEquals("Body line", plainShare.body)
        assertTrue(plainShare.openInEditor)

        val backgroundCreate = requireNotNull(
            NotesIntentParser.parse(
                action = "android.intent.action.MAIN",
                mimeType = null,
                subjectExtra = null,
                textExtra = null,
                createTitleExtra = "Saved",
                createBodyExtra = "Quietly",
            ),
        )
        assertEquals("Saved", backgroundCreate.title)
        assertEquals("Quietly", backgroundCreate.body)
        assertFalse(backgroundCreate.openInEditor)

        assertNull(
            NotesIntentParser.parse(
                action = "android.intent.action.MAIN",
                mimeType = null,
                subjectExtra = null,
                textExtra = null,
                createTitleExtra = null,
                createBodyExtra = null,
            ),
        )

        val parameterizedShare = requireNotNull(
            NotesIntentParser.parse(
                action = NotesIntentParser.ACTION_SEND,
                mimeType = "TEXT/PLAIN; charset=utf-8",
                subjectExtra = "Charset Note",
                textExtra = "Shared from browser",
                createTitleExtra = null,
                createBodyExtra = null,
            ),
        )
        assertEquals("Charset Note", parameterizedShare.title)
        assertEquals("Shared from browser", parameterizedShare.body)
        assertTrue(parameterizedShare.openInEditor)

        assertNull(
            NotesIntentParser.parse(
                action = NotesIntentParser.ACTION_SEND,
                mimeType = "image/png",
                subjectExtra = "Image",
                textExtra = "Ignored",
                createTitleExtra = null,
                createBodyExtra = null,
            ),
        )
    }

    @Test
    fun checklistSerializerRoundTripsBracesEscapedQuotesAndLiteralCheckedText() {
        val items = listOf(
            ChecklistItem(id = "c1", text = "Fix {api} JSON {\"checked\":true}", checked = false),
            ChecklistItem(id = "c2", text = "Ship [v2] release with } brace", checked = true),
            ChecklistItem(id = "c3", text = "", checked = true),
        )
        val encoded = NotesDbSchema.serializeChecklist(items)
        val decoded = NotesDbSchema.deserializeChecklist(encoded)
        assertEquals(items, decoded)
    }

    @Test
    fun databaseSchemaV4AddsTrashAndKeepsFolderMigration() {
        assertEquals(4, NotesDbSchema.DB_VERSION)
        assertTrue(NotesDbSchema.CREATE_TRASH_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS trash"))
        assertTrue(NotesDbSchema.CREATE_TRASH_TABLE_SQL.contains("deleted_at TEXT NOT NULL"))
        assertTrue(NotesDbSchema.CREATE_NOTES_TABLE_SQL.contains("folder_id TEXT DEFAULT NULL"))
        assertTrue(NotesDbSchema.ALTER_ADD_FOLDER_ID_SQL.contains("ALTER TABLE notes ADD COLUMN folder_id"))
        assertTrue(NotesDbSchema.CREATE_FOLDERS_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS folders"))
        assertEquals("f-trips", NotesDbSchema.normalizeStoredFolderId("  f-trips  "))
        assertNull(NotesDbSchema.normalizeStoredFolderId("   "))
        assertNull(NotesDbSchema.normalizeStoredFolderId("bad\u0000id"))
    }

    // spec/app/notes/trash.md, "Only the owner recovers a note, only before its three days are up, and only while storage works"
    @Test
    fun deviceTrashSurvivesRestartAndRefusesExpiredOrCollidingRestores() = runTest {
        val db = InMemoryNotesPersistence()
        var time = 1000L
        fun open() = createStore(db, trashClock = { time })
        val first = open()
        val folder = requireNotNull(first.createFolder("Later"))
        val id = first.createNote(initialTitle = "Original", folderId = folder.id, openInEditor = false)
        first.deleteNote(id)
        val entry = first.uiState.value.trashedNotes.single()
        first.dismissUndoDelete()
        first.deleteFolder(folder.id)
        val second = open()
        assertEquals(entry, second.uiState.value.trashedNotes.single())
        assertNull(second.uiState.value.recentlyDeletedNote)
        assertTrue(createStore().uiState.value.trashedNotes.isEmpty())
        val collision = entry.note.copy(title = "Newer")
        db.upsert(collision)
        assertFalse(second.restoreTrashedNote(id, entry.deletedAtIso))
        assertEquals(collision, db.loadAll().single())
        assertEquals(entry, db.loadTrash().single())
        db.delete(id)
        time += 3L * 86_400_000 - 1
        assertTrue(second.restoreTrashedNote(id, entry.deletedAtIso))
        assertEquals(entry.note.copy(folderId = null), open().uiState.value.notes.single())
        second.deleteNote(id)
        assertFalse(second.restoreTrashedNote(id, entry.deletedAtIso))
        time += 3L * 86_400_000
        second.undoDelete()
        assertTrue(db.loadAll().isEmpty())
        second.maintainDeviceTrash()
        assertTrue(second.uiState.value.trashedNotes.isEmpty())
        assertNull(second.uiState.value.recentlyDeletedNote)
        time = 1000L
        assertTrue(open().uiState.value.trashedNotes.isEmpty())
    }

    // spec/app/notes/trash.md, "Only the owner confirms, only what was shown, and only while storage works"
    @Test
    fun deviceTrashReviewBindsEveryDeletionAndRetiresUndo() = runTest {
        val db = InMemoryNotesPersistence()
        val store = createStore(db, trashClock = { 1000L })
        val one = store.createNote(initialTitle = "One", openInEditor = false)
        val two = store.createNote(initialTitle = "Two", openInEditor = false)
        store.deleteNote(one)
        val old = store.uiState.value.trashedNotes
        val single = NotesTrashReview(old, null, old.single())
        val all = single.copy(target = null)
        store.deleteNote(two)
        assertFalse(store.eraseReviewed(single))
        assertFalse(store.eraseReviewed(all))
        assertEquals(2, db.loadTrash().size)
        val current = all.copy(entries = store.uiState.value.trashedNotes)
        assertFalse(store.eraseReviewed(current) { false })
        assertTrue(store.eraseReviewed(current.copy(target = current.entries.first())))
        store.undoDelete()
        assertTrue(db.loadAll().isEmpty())
        assertEquals(old, db.loadTrash())
        assertFalse(store.eraseReviewed(current))
        assertTrue(store.emptyTrash())
        assertTrue(createStore(db).uiState.value.trashedNotes.isEmpty())
    }

    // spec/app/notes/trash.md, "A recording is erased only after its note was, and only as the action wrote it down"
    @Test
    fun failedMoveRollsBackAndOnlyCommittedErasuresQueueClipCleanupAfterRestart() = runTest {
        val db = InMemoryNotesPersistence()
        val clip = VoiceNoteClip("take", "/device/voice_take.m4a", 900L, 100L)
        val note = fixtureNotes().first().copy(voiceClips = listOf(clip))
        db.upsert(note)
        val broken = object : NotesPersistence by db {
            override fun delete(noteId: String) {
                db.delete(noteId)
                error("Interrupted")
            }
        }
        val failed = createStore(broken)
        failed.deleteNote(note.id)
        assertEquals(note, db.loadAll().single())
        assertTrue(db.loadTrash().isEmpty())
        val cleaned = mutableListOf<String>()
        val store = createStore(db, eraseClip = { cleaned.add(it); false })
        store.deleteNote(note.id)
        assertTrue(cleaned.isEmpty())
        assertTrue(store.emptyTrash())
        assertTrue(db.loadTrash().isEmpty())
        assertEquals(listOf(clip.filePath), cleaned)
        val resumed = createStore(db, eraseClip = { cleaned.add(it) })
        resumed.maintainDeviceTrash()
        assertEquals(listOf(clip.filePath, clip.filePath), cleaned)
    }

    @Test
    fun folderLifecycleFilterCreateRenameDeleteAndRestartPersistence() {
        val sharedDb = InMemoryNotesPersistence()
        val store = createStore(persistence = sharedDb, initialSeedNotes = fixtureNotes())

        assertNull(store.createFolder("   "))
        assertNull(store.createFolder("x".repeat(NoteFolderRules.MAX_NAME_LENGTH + 1)))
        val trips = requireNotNull(store.createFolder("  Summer   Trips "))
        assertEquals("Summer Trips", trips.name)
        assertTrue(NoteFolderRules.isValidFolderId(trips.id))
        assertNull(store.createFolder("summer trips"))

        val work = requireNotNull(store.createFolder("Work"))
        assertEquals(listOf(trips.id, work.id), store.uiState.value.folders.map { it.id })

        assertTrue(store.moveNoteToFolder("note-packing", trips.id))
        assertTrue(store.moveNoteToFolder("note-groceries", trips.id))
        assertTrue(store.moveNoteToFolder("note-design-sync", work.id))
        assertFalse(store.moveNoteToFolder("note-coffee", "missing-folder"))

        store.selectFolder(trips.id)
        val tripsPartition = NotesOrganizer.filterAndPartition(
            store.uiState.value.notes,
            "",
            store.uiState.value.selectedFolderId,
        )
        assertEquals(listOf("note-groceries"), tripsPartition.pinned.map { it.id })
        assertEquals(listOf("note-packing"), tripsPartition.others.map { it.id })

        val filteredSearch = NotesOrganizer.filterAndPartition(
            store.uiState.value.notes,
            "passport",
            store.uiState.value.selectedFolderId,
        )
        assertTrue(filteredSearch.pinned.isEmpty())
        assertEquals(listOf("note-packing"), filteredSearch.others.map { it.id })

        val createdInFolder = store.createNote(initialTitle = "Hotel Confirmation", initialBody = "Check-in 3 PM", openInEditor = false)
        assertEquals(trips.id, store.uiState.value.notes.first { it.id == createdInFolder }.folderId)

        assertNull(store.renameFolder(trips.id, "WORK"))
        val renamed = requireNotNull(store.renameFolder(trips.id, "Holidays"))
        assertEquals(trips.id, renamed.id)
        assertEquals("Holidays", renamed.name)
        assertEquals(3, NotesOrganizer.folderNoteCounts(store.uiState.value.notes)[trips.id])

        val relaunched = createStore(persistence = sharedDb)
        assertEquals(listOf("Holidays", "Work"), relaunched.uiState.value.folders.map { it.name })
        assertEquals(trips.id, relaunched.uiState.value.notes.first { it.id == "note-packing" }.folderId)
        assertEquals(work.id, relaunched.uiState.value.notes.first { it.id == "note-design-sync" }.folderId)

        relaunched.selectFolder(trips.id)
        assertTrue(relaunched.deleteFolder(trips.id))
        assertNull(relaunched.uiState.value.selectedFolderId)
        assertEquals(listOf(work.id), relaunched.uiState.value.folders.map { it.id })
        assertNull(relaunched.uiState.value.notes.first { it.id == "note-packing" }.folderId)
        assertEquals(work.id, relaunched.uiState.value.notes.first { it.id == "note-design-sync" }.folderId)

        assertTrue(relaunched.moveNoteToFolder("note-design-sync", null))
        assertNull(relaunched.uiState.value.notes.first { it.id == "note-design-sync" }.folderId)
    }

    @Test
    fun agentOpenClearsFolderFilterForHiddenNoteAndSupportsFolderDeepLinks() = runTest {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val trips = requireNotNull(store.createFolder("Trips"))
        val work = requireNotNull(store.createFolder("Work"))
        assertTrue(store.moveNoteToFolder("note-packing", trips.id))
        assertTrue(store.moveNoteToFolder("note-design-sync", work.id))

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openFolder = VerifiedAgentOpen(
            uri = "alpha://notes/folder/Trips",
            claimId = "f-1",
            ticket = 1,
            nonce = "fn-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openFolder))
        assertEquals(trips.id, store.uiState.value.selectedFolderId)
        assertEquals(true to null, replies.last())

        val openOtherNote = VerifiedAgentOpen(
            uri = "alpha://notes/note/note-design-sync",
            claimId = "f-2",
            ticket = 2,
            nonce = "fn-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openOtherNote))
        assertEquals("note-design-sync", store.uiState.value.editingNoteId)
        assertNull(store.uiState.value.selectedFolderId)

        val openMissingFolder = VerifiedAgentOpen(
            uri = "alpha://notes/folder/Nonexistent",
            claimId = "f-3",
            ticket = 3,
            nonce = "fn-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertFalse(NotesAgentOpenHandler.apply(store, openMissingFolder))
        assertEquals(false to "NotFound", replies.last())

        val createInWork = VerifiedAgentOpen(
            uri = "alpha://notes/new?title=Standup&folder=Work",
            claimId = "f-4",
            ticket = 4,
            nonce = "fn-4",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, createInWork))
        assertEquals(work.id, store.uiState.value.editingNote?.folderId)
        assertEquals("Standup", store.uiState.value.editingNote?.title)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun contextBuilderAndScreenActionsRespectActiveFolderFilter() = runTest {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val trips = requireNotNull(store.createFolder("Trips"))
        assertTrue(store.moveNoteToFolder("note-packing", trips.id))
        store.selectFolder(trips.id)

        val listCtx = NotesContextBuilder.fromState(store.uiState.value)
        assertEquals("1", listCtx.metadata["folderCount"])
        assertEquals(trips.id, listCtx.metadata["selectedFolderId"])
        assertEquals("Trips", listCtx.metadata["selectedFolderName"])
        assertTrue(listCtx.summary.contains("filtered"))

        val assistant = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        val drawn = Channel<NotesScreenFrame?>()
        val frames = NotesScreenFrames { state, control ->
            drawn.receive()?.let { it.state === state && control in it.visible } == true
        }
        val packing = store.uiState.value.notes.first { it.id == "note-packing" }
        var placed = setOf<NotesScreenControl>(NotesScreenControl.SavedCard(packing, 1))
        var popup: NotesScreenCover.Options? = null
        fun frame() = frames.capture(store.uiState.value, placed, popup)
        fun offer() = actions.offer(assistant, frame())
        fun press(id: String) = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), id, ScreenInput.Press)
        }
        fun id(label: String) = requireNotNull(offer()).targets.single { it.label == label }.id
        assertEquals(
            listOf("Open note in position 1"),
            requireNotNull(offer()).targets.filter { it.label.startsWith("Open note in position ") }.map { it.label },
        )

        store.openNote("note-packing")
        val editorCtx = NotesContextBuilder.fromState(store.uiState.value)
        assertEquals(trips.id, editorCtx.metadata["folderId"])
        assertEquals("Trips", editorCtx.metadata["folderName"])
        assertFalse(editorCtx.toBoundedSnapshotJson().contains("Passport"))

        val editor = setOf(NotesScreenControl.MORE_OPTIONS, NotesScreenControl.MOVE_CHIP, NotesScreenControl.TITLE)
        placed = editor
        val staleTitle = id("Title")
        suspend fun closeMoveSheet() {
            val sheet = requireNotNull(store.uiState.value.moveSheet)
            assertNull(offer())
            frames.listCoverChanged(sheet, true)
            assertNull(offer())
            placed = placed + NotesScreenControl.CLOSE_MOVE
            val shown = requireNotNull(offer())
            assertEquals("notes-move", shown.layer)
            assertEquals("Close move to folder", shown.targets.single().label)
            assertTrue(NotesContextBuilder.fromState(store.uiState.value).metadata.isEmpty())
            drawn.send(frame())
            frames.listCoverChanged(NotesListCover.BLOCKED, true)
            assertNull(offer())
            frames.listCoverChanged(NotesListCover.BLOCKED, false)
            assertEquals(false, press(shown.targets.single().id).await())
            val closing = press(id("Close move to folder"))
            assertNull(store.uiState.value.moveSheet)
            assertNull(offer())
            frames.listCoverChanged(sheet, false)
            placed = editor
            drawn.send(frame())
            assertEquals(true, closing.await())
            assertEquals(packing, store.uiState.value.editingNote)
        }
        val chip = press(id("Move to folder"))
        assertFalse(chip.isCompleted)
        closeMoveSheet()
        assertEquals(true, chip.await())
        assertEquals(false, actions.perform(assistant, frame(), staleTitle, ScreenInput.Fill("stale title")))

        store.setEditorMenuOpen(true)
        val options = NotesScreenCover.Options(requireNotNull(store.uiState.value.editor).visit)
        popup = options
        frames.coverChanged(options, true)
        assertTrue(requireNotNull(offer()).targets.none { it.label == "Move to folder" })
        placed = placed + NotesScreenControl.MOVE_MENU
        val menu = press(id("Move to folder"))
        assertNull(offer())
        frames.coverChanged(options, false)
        popup = null
        closeMoveSheet()
        assertEquals(true, menu.await())

        store.closeEditor()
        store.selectFolder(null)
        val empty = requireNotNull(store.createFolder("Private plans"))
        val second = NotesScreenControl.FolderChip(empty.id, 2)
        placed = setOf(second, NotesScreenControl.FolderChip(trips.id, 2))
        val onlyVisible = requireNotNull(offer()).targets.single()
        assertEquals("Open folder in position 2", onlyVisible.label)
        placed = emptySet()
        assertEquals(false, press(onlyVisible.id).await())
        placed = setOf(second)
        val opening = press(id("Open folder in position 2"))
        assertEquals(empty.id, store.uiState.value.selectedFolderId)
        val snapshot = NotesContextBuilder.fromState(store.uiState.value).toBoundedSnapshotJson()
        assertFalse(snapshot.contains(empty.name))
        assertFalse(snapshot.contains(empty.id))
        assertFalse(opening.isCompleted)
        placed = setOf(NotesScreenControl.CLEAR_FOLDER, NotesScreenControl.SHOW_ALL)
        drawn.send(frame())
        assertEquals(true, opening.await())
        val staleFilter = id("Clear folder filter")
        val all = press(id("Show all notes"))
        placed = setOf(NotesScreenControl.LIST_OPTIONS)
        drawn.send(frame())
        assertEquals(true, all.await())
        assertNull(store.uiState.value.selectedFolderId)
        store.selectFolder(trips.id)
        placed = setOf(NotesScreenControl.CLEAR_FOLDER, NotesScreenControl.SHOW_ALL)
        assertEquals(false, press(staleFilter).await())
        assertEquals("Clear folder filter", requireNotNull(offer()).targets.single().label)
        val clear = press(id("Clear folder filter"))
        placed = setOf(NotesScreenControl.LIST_OPTIONS)
        drawn.send(frame())
        assertEquals(true, clear.await())
        assertNull(store.uiState.value.selectedFolderId)

        store.updateSearch("Flight")
        val pill = MountedSearchPill { SearchPillDrawing("Flight", clearVisible = true) }
        frames.searchPills.foregroundChanged(true)
        frames.searchPills.placed(pill, true)
        placed = setOf(NotesScreenControl.CLOSE_SEARCH, NotesScreenControl.SavedCard(packing, 1))
        val search = id(NOTES_SEARCH_LABEL)
        val holding = requireNotNull(store.showMoveSheet(packing.id)?.moveSheet)
        frames.listCoverChanged(holding, true)
        placed = placed + NotesScreenControl.CLOSE_MOVE
        val close = requireNotNull(offer()).targets.single()
        assertEquals("Close move to folder", close.label)
        assertEquals(false, actions.perform(assistant, frame(), search, ScreenInput.Fill("covered")))
        val returning = press(close.id)
        assertFalse(returning.isCompleted)
        frames.listCoverChanged(holding, false)
        placed = placed - NotesScreenControl.CLOSE_MOVE
        drawn.send(frame())
        assertEquals(true, returning.await())
        assertEquals("Flight", store.uiState.value.searchQuery)
        assertEquals(packing, store.uiState.value.notes.single { it.id == packing.id })
    }

    @Test
    fun agentOpenSupportsFolderCreateMoveRestoreAndTitleLookup() = runTest {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val replies = mutableListOf<Pair<Boolean, String?>>()

        val createFolder = VerifiedAgentOpen(
            uri = "alpha://notes/folder-create?name=Travel",
            claimId = "claim-1",
            ticket = 1,
            nonce = "nonce-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, createFolder))
        val travelFolder = store.resolveFolderByIdOrName("Travel")
        assertNotNull(travelFolder)
        assertEquals(true to null, replies.last())

        val moveNote = VerifiedAgentOpen(
            uri = "alpha://notes/move?title=Flight%20Checklist&folder=Travel",
            claimId = "claim-2",
            ticket = 2,
            nonce = "nonce-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, moveNote))
        assertEquals(travelFolder?.id, store.uiState.value.notes.first { it.id == "note-packing" }.folderId)

        val openByTitle = VerifiedAgentOpen(
            uri = "alpha://notes/open?title=Flight%20Checklist",
            claimId = "claim-3",
            ticket = 3,
            nonce = "nonce-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, openByTitle))
        assertEquals("note-packing", store.uiState.value.editingNoteId)

        store.deleteNote("note-packing")
        assertFalse(store.uiState.value.notes.any { it.id == "note-packing" })

        val restoreNote = VerifiedAgentOpen(
            uri = "alpha://notes/restore?title=Flight%20Checklist",
            claimId = "claim-4",
            ticket = 4,
            nonce = "nonce-4",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(NotesAgentOpenHandler.apply(store, restoreNote))
        assertTrue(store.uiState.value.notes.any { it.id == "note-packing" })
    }

    @Test
    fun notesHomeBackActionPrioritizesMultiSelectThenSearchBeforeExiting() {
        assertEquals(
            NotesHomeBackAction.CLEAR_SELECTION,
            resolveNotesHomeBackAction(isSelecting = true, searchExpanded = true, searchQuery = "trip"),
        )
        assertEquals(
            NotesHomeBackAction.CLEAR_SELECTION,
            resolveNotesHomeBackAction(isSelecting = true, searchExpanded = false, searchQuery = ""),
        )
        assertEquals(
            NotesHomeBackAction.CLOSE_SEARCH,
            resolveNotesHomeBackAction(isSelecting = false, searchExpanded = true, searchQuery = ""),
        )
        assertEquals(
            NotesHomeBackAction.CLOSE_SEARCH,
            resolveNotesHomeBackAction(isSelecting = false, searchExpanded = false, searchQuery = "groceries"),
        )
        assertEquals(
            NotesHomeBackAction.PASS_THROUGH,
            resolveNotesHomeBackAction(isSelecting = false, searchExpanded = false, searchQuery = ""),
        )
    }

    @Test
    fun contextPublishesCanonicalNoteSelectedObjectAndRedactsOwnerOnlyOrUnpublishedVisits() {
        val ordinary = NoteEntry(
            id = "note-7",
            title = "Packing",
            body = "Passport",
            updatedEpochSec = 1_700_000_007L,
            editedLabel = "Now",
        )
        val ownerOnly = ordinary.copy(id = "note-secret", sourceKind = NoteSourceKind.LINK)
        val visibleCtx = NotesContextBuilder.fromState(
            NotesUiState(
                notes = listOf(ordinary, ownerOnly),
                editor = NotesEditor(noteId = ordinary.id, visit = NotesEditorVisit(publishesDetails = true)),
            ),
        )
        assertEquals("saved-note", visibleCtx.selectedObject?.kind)
        assertEquals("note-7", visibleCtx.selectedObject?.id)
        assertEquals("1700000007", visibleCtx.selectedObject?.revision)
        assertFalse(visibleCtx.sensitive)

        val ownerOnlyCtx = NotesContextBuilder.fromState(
            NotesUiState(
                notes = listOf(ordinary, ownerOnly),
                editor = NotesEditor(noteId = ownerOnly.id, visit = NotesEditorVisit(publishesDetails = true)),
            ),
        )
        assertTrue(ownerOnlyCtx.sensitive)
        assertNull(ownerOnlyCtx.selectedObject)
        assertFalse(ownerOnlyCtx.toBoundedSnapshotJson().contains("selectedObject"))

        val hiddenVisitCtx = NotesContextBuilder.fromState(
            NotesUiState(
                notes = listOf(ordinary),
                editor = NotesEditor(noteId = ordinary.id, visit = NotesEditorVisit(publishesDetails = false)),
            ),
        )
        assertNull(hiddenVisitCtx.selectedObject)
    }
}
