package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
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
    ): NotesStore {
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        return NotesStore(transport, persistence, initialSeedNotes = initialSeedNotes)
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
    @Test
    fun namedActionsWorkOnlyOnTheCurrentNotesListAndOnlyOnce() {
        val store = createStore(initialSeedNotes = fixtureNotes())
        val assistant = Any()
        val actions = NotesScreenActions<Any>(store)
        val list = requireNotNull(actions.offer(assistant))
        assertEquals(list, actions.offer(assistant))

        assertFalse(actions.perform(Any(), list.searchId, NotesScreenInput.Fill("sourdough")))
        assertFalse(actions.perform(assistant, list.layoutId, NotesScreenInput.Fill("sourdough")))
        assertFalse(actions.perform(assistant, list.searchId, NotesScreenInput.Fill("sourdough\nextra")))
        assertFalse(actions.perform(assistant, list.searchId, NotesScreenInput.Fill("x".repeat(4001))))
        assertEquals("", store.uiState.value.searchQuery)
        assertTrue(actions.perform(assistant, list.searchId, NotesScreenInput.Fill("sourdough")))
        val filtered = NotesOrganizer.filterAndPartition(store.uiState.value.notes, store.uiState.value.searchQuery)
        assertEquals(listOf("note-groceries"), (filtered.pinned + filtered.others).map { it.id })
        assertFalse(actions.perform(assistant, list.searchId, NotesScreenInput.Fill("replay")))

        val filteredList = requireNotNull(actions.offer(assistant))
        store.openNote("note-groceries")
        assertFalse(actions.perform(assistant, filteredList.layoutId, NotesScreenInput.Press))
        store.closeEditor()
        assertFalse(actions.perform(assistant, filteredList.layoutId, NotesScreenInput.Press))
        assertTrue(store.uiState.value.isGridMode)

        store.openNote("note-groceries")
        assertNull(actions.offer(assistant))
        store.closeEditor()
        val reopened = requireNotNull(actions.offer(assistant))
        assertTrue(actions.perform(assistant, reopened.layoutId, NotesScreenInput.Press))
        assertFalse(store.uiState.value.isGridMode)
        val singleColumn = requireNotNull(actions.offer(assistant))
        assertEquals("Grid view", singleColumn.layoutLabel)
        assertFalse(actions.perform(assistant, reopened.layoutId, NotesScreenInput.Press))
        assertTrue(actions.perform(assistant, singleColumn.layoutId, NotesScreenInput.Press))
        assertTrue(store.uiState.value.isGridMode)

        val beforePause = requireNotNull(actions.offer(assistant))
        actions.invalidate()
        assertFalse(actions.perform(assistant, beforePause.searchId, NotesScreenInput.Fill("")))
        val visible = requireNotNull(actions.offer(assistant))
        assertTrue(actions.perform(assistant, visible.searchId, NotesScreenInput.Fill("")))
        assertEquals("", store.uiState.value.searchQuery)
    }

    @Test
    fun askAlphaOverflowUsesLiveBinderWhenConnectedAndAppendsCleanly() = runTest {
        val liveProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"summary":"3 flight items left to pack before departure.","actionItems":["Pack 65W USB-C GaN charger","Pack SIM ejector pin"]}""",
                )
            }
        }
        val store = createStore(probe = liveProbe, initialSeedNotes = fixtureNotes())
        store.openNote("note-packing")
        store.askAlphaAboutNote("note-packing")

        val analysis = store.uiState.value.alphaAnalysis
        assertNotNull(analysis)
        assertFalse(AntiSlopGuard.containsCannedAck(analysis!!.summary))
        assertEquals("3 flight items left to pack before departure.", analysis.summary)

        store.appendAnalysisToNote("note-packing")
        assertNull(store.uiState.value.alphaAnalysis)
        val updated = store.uiState.value.notes.first { it.id == "note-packing" }
        assertTrue(updated.body.contains("3 flight items left"))
    }

    @Test
    fun contextBuilderOmitsRawBodyAndAgentOpenNavigatesCreatesAndReportsMissing() {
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
}
