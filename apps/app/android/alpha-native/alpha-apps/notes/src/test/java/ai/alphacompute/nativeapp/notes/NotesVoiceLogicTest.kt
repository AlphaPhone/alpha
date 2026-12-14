package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesVoiceLogicTest {

    private fun createOfflineProbe(): BinderBrokerProbe = object : BinderBrokerProbe {
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
        override fun unbind() = Unit
    }

    private fun buildSyntheticWavBytes(
        sampleRate: Int,
        channels: Int,
        samplesPerChannel: Int,
    ): ByteArray {
        val pcmDataSize = samplesPerChannel * channels * 2
        val riffChunkSize = 36 + pcmDataSize
        val out = ByteArrayOutputStream(44 + pcmDataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(riffChunkSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(sampleRate * channels * 2)
        header.putShort((channels * 2).toShort())
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmDataSize)
        out.write(header.array())
        val body = ByteBuffer.allocate(pcmDataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samplesPerChannel) {
            val sample = ((i % 64) * 200).toShort()
            for (ch in 0 until channels) {
                body.putShort(sample)
            }
        }
        out.write(body.array())
        return out.toByteArray()
    }

    @Test
    fun databaseSchemaV2AndVoiceClipsCodecRoundTripSpecialCharacters() {
        assertTrue(NotesDbSchema.DB_VERSION >= 2)
        assertTrue(NotesDbSchema.CREATE_NOTES_TABLE_SQL.contains("voice_clips_json TEXT NOT NULL"))
        assertTrue(NotesDbSchema.ALTER_ADD_VOICE_CLIPS_SQL.contains("ALTER TABLE notes ADD COLUMN voice_clips_json"))

        val clips = listOf(
            VoiceNoteClip(
                id = "v-1",
                filePath = "/data/user/0/ai.alphacompute.native.notes/files/voice_notes/voice_1.m4a",
                durationMs = 12_400L,
                createdEpochSec = 1_764_700_111L,
                transcript = "Call \"Sam\" about {alpha} release\nLine two",
            ),
            VoiceNoteClip(
                id = "v-2",
                filePath = "/tmp/clip_2.m4a",
                durationMs = 4_000L,
                createdEpochSec = 1_764_700_222L,
                transcript = "",
            ),
        )
        val encoded = NotesDbSchema.serializeVoiceClips(clips)
        val decoded = NotesDbSchema.deserializeVoiceClips(encoded)
        assertEquals(clips, decoded)
    }

    @Test
    fun codecFormatsDurationResamplesWavChunksPcmAndParsesResponses() {
        assertEquals("0:00", NotesTranscriptionCodec.formatDuration(0L))
        assertEquals("0:09", NotesTranscriptionCodec.formatDuration(9_200L))
        assertEquals("2:05", NotesTranscriptionCodec.formatDuration(125_000L))

        assertTrue(NotesTranscriptionCodec.normalizeAmplitude(0) in 0.08f..0.1f)
        assertEquals(1.0f, NotesTranscriptionCodec.normalizeAmplitude(32_767), 0.01f)

        val wavBytes = buildSyntheticWavBytes(sampleRate = 32_000, channels = 2, samplesPerChannel = 3_200)
        val mono16k = requireNotNull(NotesTranscriptionCodec.parseWavToMono16kPcm(wavBytes))
        assertEquals(1_600 * 2, mono16k.size)

        val largePcm = ByteArray(NotesVoiceContract.MAX_WINDOW_PCM_BYTES + 12_000)
        val chunks = NotesTranscriptionCodec.chunkPcm16(largePcm)
        assertEquals(2, chunks.size)
        assertEquals(NotesVoiceContract.MAX_WINDOW_PCM_BYTES, chunks[0].size)
        assertEquals(12_000, chunks[1].size)

        val requestJson = NotesTranscriptionCodec.buildTranscriptionRequestBody(byteArrayOf(1, 2, 3, 4))
        assertEquals("""{"pcm":"AQIDBA=="}""", requestJson)

        val ok = NotesTranscriptionCodec.parseTranscriptionResponse(200, """{"text":"Ship native notes voice","local":true}""")
        assertTrue(ok is VoiceTranscriptionResult.Success)
        assertEquals("Ship native notes voice", (ok as VoiceTranscriptionResult.Success).text)
        assertTrue(ok.local)

        val busy = NotesTranscriptionCodec.parseTranscriptionResponse(429, """{"error":"LOCAL_TRANSCRIPTION_BUSY"}""")
        assertTrue(busy is VoiceTranscriptionResult.Unavailable)
        assertTrue((busy as VoiceTranscriptionResult.Unavailable).reason.contains("busy", ignoreCase = true))

        val unavail = NotesTranscriptionCodec.parseTranscriptionResponse(503, """{"error":"LOCAL_TRANSCRIPTION_UNAVAILABLE"}""")
        assertTrue(unavail is VoiceTranscriptionResult.Unavailable)
        assertTrue((unavail as VoiceTranscriptionResult.Unavailable).reason.contains("unavailable", ignoreCase = true))
    }

    @Test
    fun binderVoiceTranscriberPostsToNotesTranscriptionRouteAndHandlesOfflineCleanly() = runTest {
        val tempWav = File.createTempFile("alpha-note-voice-test-", ".wav")
        try {
            tempWav.writeBytes(buildSyntheticWavBytes(sampleRate = 16_000, channels = 1, samplesPerChannel = 1_600))

            val offlineTranscriber = BinderNotesVoiceTranscriber(probe = createOfflineProbe())
            val offlineResult = offlineTranscriber.transcribeFile(tempWav.absolutePath)
            assertTrue(offlineResult is VoiceTranscriptionResult.Unavailable)

            val capturedRequests = mutableListOf<BrokerRequestFrame>()
            val liveProbe = object : BinderBrokerProbe {
                override val isConnected: Boolean = true
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = true
                override fun unbind() = Unit
                override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                    capturedRequests += frame
                    return BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"text":"Pick up espresso beans on the way home.","local":true}""",
                    )
                }
            }
            val liveTranscriber = BinderNotesVoiceTranscriber(probe = liveProbe)
            val liveResult = liveTranscriber.transcribeFile(tempWav.absolutePath)
            assertTrue(liveResult is VoiceTranscriptionResult.Success)
            assertEquals("Pick up espresso beans on the way home.", (liveResult as VoiceTranscriptionResult.Success).text)
            assertEquals(1, capturedRequests.size)
            assertEquals("POST", capturedRequests.single().method)
            assertEquals(NotesVoiceContract.PATH_TRANSCRIPTION, capturedRequests.single().path)
            assertTrue(capturedRequests.single().bodyJson.orEmpty().startsWith("""{"pcm":"""))
        } finally {
            tempWav.delete()
        }
    }

    // spec/app/notes/trash.md, "A recording is erased only after its action ended, under that action's number, and only for an owner"
    @Test
    fun trashCleanupIsBoundToThisStorageDirectoryAndRecordingShape() {
        val folder = Files.createTempDirectory("notes-trash").toFile()
        try {
            val device = File(folder, "voice_notes").apply { mkdir() }
            val local = File(device, "voice_one.m4a").apply { writeText("local") }
            val other = File(folder, "voice_one.m4a").apply { writeText("other") }
            val retained = File(device, "other.txt").apply { writeText("keep") }
            val recorder = NotesVoiceRecorder(device, { error("No recording") }, { 0L })
            assertFalse(recorder.eraseDeleted(other.absolutePath))
            assertFalse(recorder.eraseDeleted(retained.absolutePath))
            assertTrue(recorder.eraseDeleted(local.absolutePath))
            assertTrue(recorder.eraseDeleted(local.absolutePath))
            assertFalse(local.exists())
            assertTrue(retained.exists())
            assertTrue(other.exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun recorderOwnsOnlyItsNewFileAndReleasesExactlyOnceAcrossStartupAndStopFailures() {
        val folder = Files.createTempDirectory("notes-recording").toFile()
        try {
            val old = File(folder, "voice_first.m4a").apply { writeText("saved") }
            var opened = 0
            var released = 0
            var elapsed = 0L
            var failure = "start"
            val recorder = NotesVoiceRecorder(folder, {
                opened++
                object : VoiceCapture {
                    override fun start(output: File) {
                        if (failure != "empty") output.writeText("new")
                        check(failure != "start")
                    }
                    override fun peak() = 12_000
                    override fun pause() = Unit
                    override fun resume() = Unit
                    override fun stop() = check(failure != "stop")
                    override fun release() { released++ }
                }
            }, { elapsed })
            assertFalse(recorder.start("first"))
            assertFalse(recorder.start("bad/name"))
            assertEquals(0, opened)
            assertFalse(recorder.start("second"))
            assertEquals(1, released)
            assertFalse(recorder.isRecording)
            for (fault in listOf("stop", "empty", "discard")) {
                failure = fault
                assertTrue(recorder.start("second"))
                assertFalse(recorder.start("third"))
                if (fault == "discard") recorder.cancelAndDelete()
                assertNull(recorder.stopAndSave())
                recorder.release()
                assertEquals(opened, released)
                assertEquals(listOf(old), folder.listFiles()!!.toList())
            }
            failure = ""
            assertTrue(recorder.start("second"))
            elapsed = 2_500L
            assertEquals(2_500L, recorder.elapsedMs())
            val finished = requireNotNull(recorder.stopAndSave())
            recorder.release()
            assertEquals(2_500L, finished.durationMs)
            assertEquals("new", File(finished.filePath).readText())
            assertEquals("saved", old.readText())
            assertEquals(5, released)
            val blocked = NotesVoiceRecorder(old, { error("No capture on a full disk") }, { 0L })
            assertFalse(blocked.start("clip"))
            val unavailable = NotesVoiceRecorder(folder, { throw IllegalStateException() }, { 0L })
            assertFalse(unavailable.start("clip"))
            assertFalse(File(folder, "voice_clip.m4a").exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"
    @Test
    fun pausesPreserveElapsedAudioAndFailedResumeCanStillSaveIt() {
        val folder = Files.createTempDirectory("voice-pause").toFile()
        try {
            var now = 30L
            var resumeBlocked = false
            val events = mutableListOf<String>()
            val recorder = NotesVoiceRecorder(folder, {
                object : VoiceCapture {
                    override fun start(output: File) { output.writeText("audio") }
                    override fun peak() = 1
                    override fun pause() { events.add("pause") }
                    override fun resume() { check(!resumeBlocked); events.add("resume") }
                    override fun stop() { events.add("stop") }
                    override fun release() { events.add("release") }
                }
            }, { now })
            assertFalse(recorder.changePause(true))
            assertTrue(recorder.start("test"))
            now += 1_500
            assertTrue(recorder.changePause(true))
            assertFalse(recorder.changePause(true))
            now += 85_000
            assertEquals(1_500L, recorder.elapsedMs())
            assertTrue(recorder.changePause(false))
            assertFalse(recorder.changePause(false))
            now += 2_500
            assertTrue(recorder.changePause(true))
            resumeBlocked = true
            now += 60_000
            assertFalse(recorder.changePause(false))
            val clip = requireNotNull(recorder.stopAndSave())
            assertEquals(4_000L, clip.durationMs)
            assertEquals("audio", File(clip.filePath).readText())
            assertEquals(listOf("pause", "resume", "pause", "stop", "release"), events)
        } finally {
            folder.deleteRecursively()
        }
    }

    // spec/app/notes/recording.md, "Story: Discard a recording"
    @Test
    fun onlyKeepIsOfferedToChatAndAnOldDiscardCannotReachTheNextQuestionOrTake() = runTest {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        val id = store.createNote(openInEditor = true)
        val assistant = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        val frames = NotesScreenFrames { current, control ->
            current === store.uiState.value && control == NotesScreenControl.STOP_RECORDING
        }
        fun recording() = requireNotNull(store.uiState.value.voiceRecording)
        fun frame() = frames.capture(store.uiState.value, setOf(NotesScreenControl.KEEP_RECORDING, NotesScreenControl.STOP_RECORDING))
        store.beginVoiceRecording(id)
        val first = recording()
        assertFalse(store.confirmVoiceDiscard(first))
        assertTrue(store.reviewVoiceDiscard(first, true))
        val shown = recording()
        store.setRecordingPaused(shown, true, true, 800)
        store.updateVoiceRecordingMeter(10_000L, 1f)
        store.setRecordingPaused(shown, false, true, 10_000)
        assertTrue(recording().paused)
        assertEquals(800L, recording().elapsedMs)
        val current = frame()
        val keep = requireNotNull(actions.offer(assistant, current)).targets.single()
        assertEquals("Keep", keep.label)
        assertEquals(true, actions.perform(assistant, current, keep.id, ScreenInput.Press))
        assertTrue(recording().paused)
        assertNull(recording().discardReview)
        assertTrue(store.reviewVoiceDiscard(recording(), true))
        assertFalse(store.confirmVoiceDiscard(shown))
        val reviewedAgain = recording()
        store.setRecordingPaused(reviewedAgain, true, false, 800)
        store.setRecordingPaused(reviewedAgain, false, false, 800)
        assertFalse(recording().paused)
        assertTrue(store.confirmVoiceDiscard(reviewedAgain))
        assertNull(store.uiState.value.voiceRecording)
        store.beginVoiceRecording(id)
        assertTrue(store.reviewVoiceDiscard(recording(), true))
        assertFalse(store.confirmVoiceDiscard(reviewedAgain))
        assertNotNull(recording().discardReview)
    }

    @Test
    fun delayedPermissionAndRecordingResultsStayWithTheOriginalVisitAndNote() {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        val id = store.createNote(initialTitle = "First")
        val visit = requireNotNull(store.uiState.value.editor).visit
        assertEquals(id, store.uiState.value.recordingTarget(visit))
        store.closeEditor()
        store.openNote(id)
        assertNull(store.uiState.value.recordingTarget(visit))
        val other = store.createNote(initialTitle = "Second")
        val editor = requireNotNull(store.uiState.value.editor)
        store.beginVoiceRecording(other)
        assertNull(store.uiState.value.recordingTarget(editor.visit))
        assertNull(store.finishVoiceRecording(id, "wrong", 500))
        assertEquals(other, store.uiState.value.voiceRecording?.noteId)
        store.deleteNote(other)
        assertNull(store.finishVoiceRecording(other, "gone", 500))
        assertNull(store.uiState.value.voiceRecording)
        assertEquals("Recording could not be saved.", store.uiState.value.voiceStatusMessage)
        assertTrue(store.uiState.value.notes.single().voiceClips.isEmpty())
    }

    @Test
    fun failedClipWritesRemainPlayableAndRetryWithoutDuplicatingOrDeletingTheRecording() {
        val db = InMemoryNotesPersistence()
        var full = false
        val persistence = object : NotesPersistence by db {
            override fun upsert(note: NoteEntry) {
                check(!full)
                db.upsert(note)
            }
        }
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()), persistence)
        val id = store.createNote()
        store.beginVoiceRecording(id)
        full = true
        assertNull(store.finishVoiceRecording(id, "file.m4a", 1_500L, "clip"))
        assertNull(store.uiState.value.voiceRecording)
        assertTrue(store.uiState.value.voiceStatusMessage.orEmpty().contains("not saved"))
        assertEquals("clip", store.uiState.value.editingNote?.voiceClips?.single()?.id)
        store.retryVoiceSaves()
        assertTrue(db.loadAll().isEmpty())
        assertEquals("clip", store.pendingVoiceSave()?.clips?.single()?.id)
        full = false
        store.retryVoiceSaves()
        store.retryVoiceSaves()
        assertEquals("clip", db.loadAll().single().voiceClips.single().id)
        full = true
        assertFalse(store.removeVoiceClip(id, "clip"))
        assertEquals("clip", store.uiState.value.editingNote?.voiceClips?.single()?.id)
        full = false
        assertTrue(store.removeVoiceClip(id, "clip"))
        assertTrue(db.loadAll().single().voiceClips.isEmpty())
    }

    @Test
    fun interruptedVoiceSaveSurvivesRotationOnlyForItsOriginalSessionNoteAndRevision() {
        fun session(owner: String, epoch: Long) = requireNotNull(
            ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${owner.repeat(64)}"}"""),
        )
        val source = File.createTempFile("notes-test-", ".m4a")
        try {
            val transport = ResilientAlphaAgentTransport(probe = createOfflineProbe())
            for (scenario in listOf("same", "other-owner", "new-session", "updated", "removed", "missing-audio")) {
                source.writeText("audio")
                val db = InMemoryNotesPersistence()
                val store = NotesStore(transport, object : NotesPersistence by db {
                    override fun upsert(note: NoteEntry) {
                        check(note.voiceClips.isEmpty())
                        db.upsert(note)
                    }
                })
                val id = store.createNote(initialTitle = "Recording")
                store.beginVoiceRecording(id)
                assertNull(store.finishVoiceRecording(id, source.absolutePath, 750L, "clip"))
                val pending = requireNotNull(store.pendingVoiceSave())
                val task = NotesTask()
                task.rememberEditor(store.uiState.value.editor, session("a", 1), pending)
                when (scenario) {
                    "updated" -> db.upsert(db.loadAll().single().copy(updatedEpochSec = pending.revision + 1))
                    "removed" -> db.delete(id)
                    "missing-audio" -> assertTrue(source.delete())
                }
                val rotated = NotesStore(transport, db)
                task.restoreEditor(rotated, null)
                assertNull(rotated.uiState.value.editor)
                val owner = when (scenario) {
                    "other-owner" -> session("b", 1)
                    "new-session" -> session("a", 2)
                    else -> session("a", 1)
                }
                task.restoreEditor(rotated, owner)
                task.restoreEditor(rotated, session("a", 1))
                rotated.retryVoiceSaves()
                val expected = if (scenario == "same") listOf("clip") else emptyList()
                assertEquals(scenario, expected, db.loadAll().flatMap { it.voiceClips }.map { it.id })
                assertEquals(scenario, expected, rotated.uiState.value.notes.flatMap { it.voiceClips }.map { it.id })
                assertNull(rotated.uiState.value.voiceRecording)
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun deletedClipCannotAppendItsDelayedTranscriptToTheNote() = runTest {
        val started = CompletableDeferred<Unit>()
        val transcript = CompletableDeferred<String>()
        val store = NotesStore(
            ResilientAlphaAgentTransport(probe = createOfflineProbe()),
            voiceTranscriber = object : NotesVoiceTranscriber {
                override suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult {
                    started.complete(Unit)
                    return VoiceTranscriptionResult.Success(transcript.await(), local = true)
                }
            },
        )
        val id = store.createNote(initialBody = "Keep")
        store.beginVoiceRecording(id)
        val clip = requireNotNull(store.finishVoiceRecording(id, "old.m4a", 1000L))
        val pending = async { store.transcribeVoiceClip(id, clip.id) }
        started.await()
        assertFalse(store.transcribeVoiceClip(id, clip.id))
        assertTrue(store.removeVoiceClip(id, clip.id))
        transcript.complete("Old words")
        assertFalse(pending.await())
        assertNull(store.uiState.value.transcribingClipId)
        assertEquals("Keep", store.uiState.value.editingNote?.body)
    }

    @Test
    fun storeVoiceRecordingLifecycleTranscriptionSearchPersistenceAndScreenActions() = runTest {
        val persistence = InMemoryNotesPersistence()
        val transport = ResilientAlphaAgentTransport(probe = createOfflineProbe())
        val fakeTranscriber = object : NotesVoiceTranscriber {
            override suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult {
                return VoiceTranscriptionResult.Success(
                    text = "Confirm dentist appointment at three pm.",
                    local = true,
                )
            }
        }
        val store = NotesStore(
            transport = transport,
            persistence = persistence,
            voiceTranscriber = fakeTranscriber,
        )

        val noteId = store.createNote(openInEditor = true)
        store.setRecordAudioPermission(true)
        assertTrue(store.uiState.value.hasRecordAudioPermission)

        val assistant = Any()
        val frames = NotesScreenFrames()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        fun frame() = frames.capture(store.uiState.value, setOf(NotesScreenControl.BACK))
        assertNotNull(actions.offer(assistant, frame()))

        store.beginVoiceRecording(noteId)
        assertNull(actions.offer(assistant, frame()))
        for (i in 0 until 60) {
            store.updateVoiceRecordingMeter(elapsedMs = i * 100L, normalizedLevel = (i % 10) / 10f)
        }
        val recording = requireNotNull(store.uiState.value.voiceRecording)
        assertTrue(recording.isRecording)
        assertEquals(NotesVoiceContract.MAX_WAVEFORM_BARS, recording.levels.size)

        val clip = requireNotNull(
            store.finishVoiceRecording(
                noteId = noteId,
                filePath = "/tmp/voice_dentist.m4a",
                durationMs = 6_200L,
                clipId = "clip-dentist",
            ),
        )
        assertNull(store.uiState.value.voiceRecording)
        assertNotNull(actions.offer(assistant, frame()))

        store.closeEditor()
        val preserved = store.uiState.value.notes.firstOrNull { it.id == noteId }
        assertNotNull(preserved)
        assertEquals(1, preserved!!.voiceClips.size)

        store.openNote(noteId)
        assertTrue(store.transcribeVoiceClip(noteId, clip.id))
        val updated = store.uiState.value.notes.first { it.id == noteId }
        assertEquals("Confirm dentist appointment at three pm.", updated.voiceClips.single().transcript)
        assertTrue(updated.body.contains("Confirm dentist appointment"))
        assertEquals(1, persistence.loadAll().first { it.id == noteId }.voiceClips.size)

        val searchMatches = NotesOrganizer.filterAndPartition(store.uiState.value.notes, "dentist")
        assertEquals(listOf(noteId), searchMatches.others.map { it.id })

        val shared = NotesShareFormatter.format(updated)
        assertTrue(shared.contains("Confirm dentist appointment at three pm."))

        val contextSnapshot = NotesContextBuilder.fromState(store.uiState.value)
        assertEquals("1", contextSnapshot.metadata["voiceClipCount"])

        store.updateVoicePlayback(
            VoicePlaybackUiState(
                clipId = clip.id,
                isPlaying = true,
                positionMs = 1_500L,
                durationMs = 6_200L,
            ),
        )
        store.removeVoiceClip(noteId, clip.id)
        assertTrue(store.uiState.value.notes.first { it.id == noteId }.voiceClips.isEmpty())
        assertNull(store.uiState.value.voicePlayback.clipId)
        assertFalse(store.uiState.value.voicePlayback.isPlaying)
    }
}
