package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesLogicTest {

    private fun createStore(): NotesStore {
        val transport = ResilientAlphaAgentTransport(
            probe = object : BinderBrokerProbe {
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
            },
        )
        return NotesStore(transport)
    }

    @Test
    fun togglingChecklistItemUpdatesUncheckedAndCheckedPartitions() {
        val store = createStore()
        val before = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertEquals(4, before.uncheckedItems.size)
        assertEquals(2, before.checkedItems.size)

        store.toggleChecklistItem("note-groceries", "g1")
        val after = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertEquals(3, after.uncheckedItems.size)
        assertEquals(3, after.checkedItems.size)
        assertTrue(after.checkedItems.any { it.id == "g1" })

        // Toggle back to unchecked
        store.toggleChecklistItem("note-groceries", "g1")
        val reverted = store.uiState.value.notes.first { it.id == "note-groceries" }
        assertEquals(4, reverted.uncheckedItems.size)
    }

    @Test
    fun pinningAndUnpinningMovesNotesBetweenPinnedAndOthersSections() {
        val store = createStore()
        val initialPartitions = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "")
        assertEquals(2, initialPartitions.pinned.size)
        assertEquals(4, initialPartitions.others.size)

        // Pin "Tokyo Flight Checklist"
        store.togglePin("note-packing")
        val afterPin = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "")
        assertEquals(3, afterPin.pinned.size)
        assertEquals("note-packing", afterPin.pinned.first().id)

        // Unpin "Weekend Market"
        store.togglePin("note-groceries")
        val afterUnpin = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "")
        assertEquals(2, afterUnpin.pinned.size)
        assertTrue(afterUnpin.others.any { it.id == "note-groceries" })
    }

    @Test
    fun searchMatchesChecklistItemsAndEmptyNoteDiscardsOnClose() {
        val store = createStore()
        val matches = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "sourdough")
        assertEquals("note-groceries", matches.pinned.single().id)
        assertTrue(matches.others.isEmpty())

        val createdId = store.createNote()
        assertEquals(createdId, store.uiState.value.editingNoteId)
        store.closeEditor()
        assertNull(store.uiState.value.notes.firstOrNull { it.id == createdId })
    }

    @Test
    fun askAlphaOverflowProducesGroundedAnalysisAndAppendsCleanly() = runTest {
        val store = createStore()
        store.openNote("note-packing")
        store.askAlphaAboutNote("note-packing")

        val analysis = store.uiState.value.alphaAnalysis
        assertNotNull(analysis)
        assertFalse(AntiSlopGuard.containsCannedAck(analysis!!.summary))
        assertTrue(analysis.summary.contains("3 open checklist item"))

        store.appendAnalysisToNote("note-packing")
        assertNull(store.uiState.value.alphaAnalysis)
        val updated = store.uiState.value.notes.first { it.id == "note-packing" }
        assertTrue(updated.body.contains("Tokyo Flight Checklist"))
    }
}
