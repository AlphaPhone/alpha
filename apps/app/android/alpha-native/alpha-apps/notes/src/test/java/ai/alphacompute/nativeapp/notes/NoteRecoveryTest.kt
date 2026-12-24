package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteRecoveryTest {
    private val frame = byteArrayOf(-1, -15, 96, 64, 1, 31, -4, 42)
    private fun store(disk: NotesPersistence = InMemoryNotesPersistence()) = NotesStore(ResilientAlphaAgentTransport(probe = object : BinderBrokerProbe {
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = false
        override fun unbind() = Unit
    }), disk)

    private fun temp(block: (File) -> Unit) {
        val root = Files.createTempDirectory("notes-checkpoint").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun onlyCompleteCommittedFramesSurviveAndResumeNeverDuplicatesOrSkipsThem() = temp { root ->
        val journal = NoteJournal(root)
        val file = journal.begin("one", "local", false)
        file.writeBytes(frame + frame.take(3).toByteArray())
        journal.checkpoint(false)
        file.appendBytes(frame.drop(3).toByteArray())
        journal.bind("canonical")
        journal.checkpoint(false)
        file.appendBytes(frame)
        File(root, ".recording/audio.aac").appendBytes(frame) // Writer died between sync and journal replacement.
        val next = NoteJournal(root)
        assertEquals(InterruptedTake("one", "canonical", 128L, false), next.recover(emptyList()))
        assertTrue(runCatching { next.begin("two", "canonical", true) }.isFailure)
        assertTrue(runCatching { next.begin("two", "canonical", false) }.isFailure)
        next.begin("one", "canonical", true).writeBytes(frame)
        next.checkpoint(true)
        val kept = checkNotNull(next.submit())
        assertEquals(192L, kept.durationMs)
        assertArrayEquals(frame + frame + frame, File(kept.filePath).readBytes())
        assertNull(next.submit())
    }

    @Test
    fun aStoreReceiptAfterProcessDeathSuppressesASecondKeepAndKeepsTheAudio() = temp { root ->
        val before = NoteJournal(root)
        before.begin("a", "draft", false).writeBytes(frame)
        before.checkpoint(true)
        val submitted = checkNotNull(before.submit())
        val absent = NoteJournal(root)
        assertEquals("a", absent.recover(emptyList())?.clip)
        val retry = checkNotNull(absent.submit())
        assertEquals(submitted, retry)
        val receipt = VoiceNoteClip("a", retry.filePath, retry.durationMs, 12L)
        assertNull(NoteJournal(root).recover(listOf(receipt)))
        assertArrayEquals(frame, File(retry.filePath).readBytes())
        assertNull(NoteJournal(root).recover(emptyList()))
    }

    @Test
    fun missingAndDamagedAudioOrJournalAreDiscardOnlyAndDiscardMustBeDurable() = temp { root ->
        val recorder = NotesVoiceRecorder(root, { error("No microphone") }, { 0L }, NoteJournal(root))
        for (damage in listOf("missing", "audio", "journal")) {
            val journal = NoteJournal(root)
            journal.begin("a", "draft", false).writeBytes(frame)
            journal.checkpoint(true)
            val audio = File(root, ".recording/audio.aac")
            when (damage) {
                "missing" -> assertTrue(audio.delete())
                "audio" -> audio.writeBytes(frame.copyOf().apply { this[7]++ })
                else -> File(root, ".recording/journal").writeText("partial")
            }
            val store = store()
            store.offerInterrupted(recorder)
            val state = store.uiState.value
            val shown = checkNotNull(state.voiceRecording)
            assertTrue(shown.damaged)
            assertNull(store.recoverable(checkNotNull(state.editor).visit))
            store.keepInterrupted(shown, recorder)
            assertEquals(state, store.uiState.value)
            assertTrue(store.reviewVoiceDiscard(shown, true))
            val reviewed = checkNotNull(store.uiState.value.voiceRecording)
            assertFalse(store.confirmVoiceDiscard(reviewed) { false })
            assertFalse(store.confirmVoiceDiscard(reviewed, recorder::discard))
            assertTrue(store.reviewVoiceDiscard(checkNotNull(store.uiState.value.voiceRecording), true))
            assertTrue(store.confirmVoiceDiscard(checkNotNull(store.uiState.value.voiceRecording), recorder::discard))
            assertNull(NoteJournal(root).recover(emptyList()))
        }
    }

    // spec/app/notes/recording.md, "A recording can be recovered after a crash, and can be found damaged"
    @Test
    fun deletingARecordingThatCouldNotBeStoredLeavesNothingToPickUp() = temp { root ->
        val disk = InMemoryNotesPersistence()
        var full = false
        val store = store(object : NotesPersistence by disk {
            override fun upsert(note: NoteEntry) {
                check(!full)
                disk.upsert(note)
            }
        })
        val recorder = NotesVoiceRecorder(root, { error("No microphone") }, { 0L }, NoteJournal(root))
        store.voiceStored = recorder::stored
        val id = store.createNote(initialTitle = "Talk")
        NoteJournal(root).apply { begin("a", id, false).writeBytes(frame) }.checkpoint(true)
        store.offerInterrupted(recorder)
        full = true
        store.keepInterrupted(checkNotNull(store.uiState.value.voiceRecording), recorder)
        val clip = checkNotNull(store.pendingVoiceSave()).clips.single()
        full = false
        assertTrue(store.removeVoiceClip(id, "a"))
        assertTrue(recorder.eraseDeleted(clip.filePath))
        store.offerInterrupted(recorder)
        assertNull(store.uiState.value.voiceRecording)
        assertEquals(listOf(id), store.uiState.value.notes.map { it.id })
        assertNull(NoteJournal(root).recover(emptyList()))
    }

    @Test
    fun anEmptyTakeDisappearsAndARetiredTakeCanOnlyBeCleanedUp() = temp { root ->
        NoteJournal(root).begin("old", "draft", false).writeBytes(frame)
        assertNull(NoteJournal(root).recover(emptyList()))
        val journal = NoteJournal(root)
        journal.begin("new", "draft", false).writeBytes(frame)
        journal.checkpoint(true)
        Files.move(File(root, ".recording").toPath(), File(root, ".retired").toPath())
        assertNull(NoteJournal(root).recover(emptyList()))
        assertFalse(File(root, ".retired").exists())
    }

    @Test
    fun anotherWindowCannotRecoverOrRetireALiveJournalOrReplayControlAfterHandoff() = temp { root ->
        fun window() = NotesVoiceRecorder(root, {
            object : VoiceCapture {
                override fun start(output: File) = output.writeBytes(frame)
                override fun peak() = 0
                override fun pause() = Unit
                override fun resume() = Unit
                override fun stop() = Unit
                override fun release() = Unit
            }
        }, { 0L }, NoteJournal(root))
        val first = window()
        val second = window()
        assertTrue(first.start("a", "first"))
        assertNull(second.recover(emptyList()))
        assertFalse(second.start("b", "second"))
        assertFalse(second.discard())
        first.interrupt()
        assertEquals("a", second.recover(emptyList())?.clip)
        assertTrue(second.start("a", "first", 64L))
        assertFalse(first.discard())
        assertNull(first.submitRecovered())
        assertNull(first.recover(emptyList()))
        val kept = checkNotNull(second.stopAndSave())
        assertNull(first.recover(emptyList()))
        second.stored(VoiceNoteClip("wrong", kept.filePath, kept.durationMs, 0))
        assertFalse(first.start("new", "different"))
        second.stored(VoiceNoteClip("a", kept.filePath, kept.durationMs, 0))
        assertTrue(first.start("new", "different"))
        assertFalse(second.discard())
        assertTrue(first.discard())
        first.cancelAndDelete()
        assertArrayEquals(frame + frame, File(kept.filePath).readBytes())
    }

    @Test
    fun crashAndOwnerLossReturnPausedOnlyToTheCorrectStoreAndResumeNeedsAFreshForegroundGesture() = temp { root ->
        val store = store()
        val id = store.createNote(initialTitle = "First")
        val visit = checkNotNull(store.uiState.value.editor).visit
        var opens = 0
        var elapsed = 0L
        fun engine() = NotesVoiceRecorder(root, {
            object : VoiceCapture {
                override fun start(output: File) {
                    opens++
                    output.writeBytes(frame)
                }
                override fun peak() = 123
                override fun stop() = Unit
                override fun release() = Unit
                override fun pause() = Unit
                override fun resume() = Unit
            }
        }, { elapsed }, NoteJournal(root))
        val front = TakeRoom(current = true, allowed = true, front = true, busy = false)
        val first = NoteTake(store, engine(), visit, "one")
        assertTrue(first.begin(front, false))
        elapsed += 25_000L
        assertTrue(first.update(front, true, true))
        assertFalse(first.update(front.copy(current = false), true, true))
        first.finish(interrupted = true)
        assertTrue(checkNotNull(store.uiState.value.editingNote).voiceClips.isEmpty())
        assertNull(NoteJournal(File(root, "owner-b")).recover(emptyList()))
        store.createNote(initialTitle = "Unrelated")
        val second = engine()
        store.voiceStored = second::stored
        store.offerInterrupted(second)
        val state = store.uiState.value
        assertEquals(id, state.editingNoteId)
        assertTrue(checkNotNull(state.voiceRecording).paused)
        assertFalse(second.isRecording)
        val resumed = NoteTake(store, second, checkNotNull(state.editor).visit, "one")
        assertFalse(resumed.begin(front.copy(front = false), false))
        assertFalse(resumed.begin(front.copy(allowed = false), false))
        assertFalse(resumed.begin(front.copy(busy = true), false))
        assertEquals(1, opens)
        assertTrue(resumed.begin(front, false))
        assertEquals(2, opens)
        resumed.control(RecordingAction.PAUSE, first.receipt, front)
        assertFalse(checkNotNull(resumed.active).paused)
        resumed.finish()
        val kept = checkNotNull(store.uiState.value.editingNote).voiceClips.single()
        assertArrayEquals(frame + frame, File(kept.filePath).readBytes())
        assertNull(NoteJournal(root).recover(emptyList()))
    }
}
