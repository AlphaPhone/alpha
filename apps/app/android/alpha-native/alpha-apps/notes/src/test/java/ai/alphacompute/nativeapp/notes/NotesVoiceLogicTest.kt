package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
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

    private fun session(owner: String, epoch: Long) = requireNotNull(
        ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${owner.repeat(64)}"}"""),
    )

    private class TestNoteInput : NoteInput {
        var allowedNow = true
        var opens = 0
        var stops = 0
        var held = false
        var closed = false
        var focusGranted = true
        var interruptOnRequest = false
        var focusLoss: (() -> Unit)? = null
        override fun allowed() = allowedNow && !closed
        override fun requestFocus(interrupted: () -> Unit): Boolean {
            focusLoss = interrupted
            if (interruptOnRequest) interrupted()
            return focusGranted
        }
        override fun releaseFocus() { focusLoss = null }
        override fun start() { check(focusLoss != null); opens++; held = true }
        override fun stop() { stops++ }
        override fun releaseMic() { held = false; releaseFocus() }
        override fun close() { releaseMic(); closed = true }
    }

    // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
    @Test fun refusedOrInterruptedFocusCannotOpenOrDeliverADictation() {
        for (whenLost in listOf("refused", "opening", "listening", "stopping")) {
            val mic = TestNoteInput().apply {
                focusGranted = whenLost != "refused"
                interruptOnRequest = whenLost == "opening"
            }
            val visit = NoteBodyDictation({ mic }, { true }, { error("Unexpected insertion") }, {})
            visit.start()
            val started = whenLost == "listening" || whenLost == "stopping"
            if (started) {
                visit.ready()
                if (whenLost == "stopping") visit.stop()
                checkNotNull(mic.focusLoss).invoke()
            }
            visit.ended()
            visit.result("Do not keep")
            assertEquals(if (started) 1 else 0, mic.opens)
            assertTrue(mic.closed)
            assertNull(mic.focusLoss)
            assertTrue(visit.stage === BodyStage.Closed || visit.stage === BodyStage.Unavailable)
        }
    }

    // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
    @Test fun speechEndReleasesFocusButPermissionLossStillDropsTheReview() {
        for (manual in listOf(true, false)) {
            val mic = TestNoteInput()
            val visit = NoteBodyDictation({ mic }, { true }, { error("Unexpected insertion") }, {})
            visit.start()
            visit.ready()
            if (manual) visit.stop()
            assertNotNull(mic.focusLoss)
            visit.ended()
            assertEquals(BodyStage.Decoding, visit.stage)
            assertNull(mic.focusLoss)
            assertFalse(mic.closed)
            visit.result("Review only")
            val review = visit.stage as BodyStage.Review
            mic.allowedNow = false
            visit.add(review)
            assertEquals(BodyStage.Closed, visit.stage)
            assertTrue(mic.closed)
        }
    }

    // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
    @Test fun nativeBodyDictationNeedsAnExactReviewAndDoesNotCreateOrChangeARecording() {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        store.createNote(initialTitle = "Original", initialBody = "Previous text")
        val before = store.uiState.value
        val owner = session("a", 1)
        val target = checkNotNull(NoteBodyTarget.from(before, owner))
        val mic = TestNoteInput()
        val visit = NoteBodyDictation({ mic }, { target.matches(store.uiState.value, owner) }, { target.append(store, owner, it) }, {})
        visit.result("Before start")
        visit.start()
        visit.start()
        visit.ready()
        visit.stop()
        visit.stop()
        assertEquals(1, mic.opens)
        assertEquals(1, mic.stops)
        val words = "Keep the full transcript. ".repeat(50)
        visit.result(words)
        val review = visit.stage as BodyStage.Review
        assertFalse(mic.held)
        assertFalse(mic.closed)
        visit.result("Late words")
        visit.failed()
        visit.add(BodyStage.Review(words))
        assertTrue(before === store.uiState.value)
        visit.add(review)
        visit.add(review)
        assertTrue(mic.closed)
        assertEquals(BodyStage.Closed, visit.stage)
        val written = checkNotNull(store.uiState.value.editingNote)
        assertEquals("Original", written.title)
        assertEquals("Previous text\n" + words, written.body)
        assertTrue(written.voiceClips.isEmpty())
        assertNull(store.uiState.value.voiceRecording)
    }

    // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
    @Test fun leavingLosingAccessAndCancellingNeverAcceptEvenACompletedTranscript() {
        for (stage in listOf("listening", "decoding", "review", "revoked", "cancel", "blank", "failed")) {
            val mic = TestNoteInput()
            var current = true
            val visit = NoteBodyDictation({ mic }, { current }, { error("Unexpected insertion") }, {})
            visit.start()
            visit.ready()
            if (stage == "listening") current = false
            visit.ended()
            when (stage) {
                "decoding" -> current = false
                "cancel" -> visit.cancel()
                "blank" -> visit.result("   ")
                "failed" -> visit.failed()
            }
            visit.result("Unsent")
            val review = visit.stage as? BodyStage.Review
            if (stage == "review") current = false
            if (stage == "revoked") mic.allowedNow = false
            if (review != null) visit.add(review)
            assertTrue(mic.closed)
            assertFalse(mic.held)
            assertTrue(visit.stage === BodyStage.Closed || visit.stage === BodyStage.Unavailable)
            visit.cancel()
            visit.result("Too late")
            assertEquals(BodyStage.Closed, visit.stage)
        }
    }

    // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
    @Test fun privateOrChangedEditorsAndAudioVisitsNeverAcquireTheBodyTarget() {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        val id = store.createNote(initialBody = "Text")
        val state = store.uiState.value
        val note = checkNotNull(state.editingNote)
        val owner = session("a", 1)
        val target = checkNotNull(NoteBodyTarget.from(state, owner))
        assertFalse(target.matches(state.copy(notes = listOf(note.copy())), owner))
        assertNull(NoteBodyTarget.from(state.copy(editor = NotesEditor(id, visit = NotesEditorVisit(false))), owner))
        assertNull(NoteBodyTarget.from(state.copy(transcribingClipId = "clip"), owner))
        assertNull(NoteBodyTarget.from(state.copy(voicePlayback = VoicePlaybackUiState(clipId = "clip")), owner))
        for (other in listOf(
            note.copy(sourceKind = NoteSourceKind.LINK),
            note.copy(sourceKind = NoteSourceKind.UNVERIFIED),
            note.copy(sourceKind = NoteSourceKind.VOICE),
            note.copy(checklist = listOf(ChecklistItem("first", "Item"))),
            note.copy(voiceClips = listOf(VoiceNoteClip("clip", "path", 500L, 0L))),
        )) assertNull(NoteBodyTarget.from(state.copy(notes = listOf(other)), owner))
        store.closeEditor()
        store.openNote(id)
        target.append(store, owner, "Must not be inserted")
        assertEquals("Text", store.uiState.value.editingNote?.body)
        val next = checkNotNull(NoteBodyTarget.from(store.uiState.value, owner))
        store.updateNoteBody(id, "Edited")
        next.append(store, owner, "Must not replace the edit")
        assertEquals("Edited", store.uiState.value.editingNote?.body)
    }

    // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
    @Test fun deviceNotesStayEditableButDictationRequiresTheOriginalResidentVisit() {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        val id = store.createNote(initialBody = "Original")
        val state = store.uiState.value
        assertNull(NoteBodyTarget.from(state, null))
        val owner = session("a", 1)
        val target = checkNotNull(NoteBodyTarget.from(state, owner))
        for (replacement in listOf(null, session("a", 1), session("a", 2), session("b", 1))) {
            var live: ResidentSession? = owner
            val mic = TestNoteInput()
            val visit = NoteBodyDictation(
                { mic }, { target.matches(store.uiState.value, live) },
                { target.append(store, live, it) }, {},
            )
            visit.start()
            visit.ready()
            visit.result("Private words")
            val review = visit.stage as BodyStage.Review
            live = replacement
            visit.add(review)
            assertEquals(BodyStage.Closed, visit.stage)
            assertTrue(mic.closed)
            target.append(store, live, "Late words")
            assertTrue(store.uiState.value === state)
        }
        store.updateNoteBody(id, "Typed while offline")
        assertEquals("Typed while offline", store.uiState.value.editingNote?.body)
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
    fun nativeWindowsDeliverOnlyBoundedMonoWavToTheLocalRecognizer() {
        assertEquals("0:00", NotesTranscriptionCodec.formatDuration(0L))
        assertEquals("0:09", NotesTranscriptionCodec.formatDuration(9_200L))
        assertEquals("2:05", NotesTranscriptionCodec.formatDuration(125_000L))

        assertTrue(NotesTranscriptionCodec.normalizeAmplitude(0) in 0.08f..0.1f)
        assertEquals(1.0f, NotesTranscriptionCodec.normalizeAmplitude(32_767), 0.01f)

        val wavBytes = buildSyntheticWavBytes(sampleRate = 32_000, channels = 2, samplesPerChannel = 3_200)
        val source = ByteBuffer.wrap(wavBytes, 44, wavBytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = ShortArray(source.remaining()).also { source.get(it) }
        val mono16k = NotesTranscriptionCodec.downmixAndResampleToMono16k(samples, samples.size, 32_000, 2)
        assertEquals(1_600 * 2, mono16k.size)
        val delivered = mutableListOf<ByteArray>()
        val sizes = mutableListOf<Int>()
        NoteSpeechWindows({ true }) { wav ->
            val input = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
            assertEquals(16_000, input.getInt(24))
            assertEquals(wav.size - 44, input.getInt(40))
            sizes += wav.size - 44
            delivered += wav
            "part-" + sizes.size
        }.use {
            it.append(mono16k)
            it.append(ByteArray(NotesVoiceContract.MAX_WINDOW_PCM_BYTES))
            assertEquals("part-1 part-2", it.finish())
        }
        assertEquals(listOf(NotesVoiceContract.MAX_WINDOW_PCM_BYTES, mono16k.size), sizes)
        assertTrue(delivered.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test
    fun staleVisitsAndInvalidEnvelopeTypesCannotSupplyWords() {
        var active = true
        NoteSpeechWindows({ active }) {
            active = false
            "late result"
        }.use {
            it.append(byteArrayOf(1, 2))
            assertTrue(runCatching { it.finish() }.isFailure)
        }
        val receipt = """{"ok":true,"result":{"text":"spoken","local":true,"execution":"device","requestId":"current"}}"""
        assertEquals("spoken", savedNoteReply(receipt, "current"))
        assertNull(savedNoteReply(receipt.replace("true", "\"true\""), "current"))
        assertNull(savedNoteReply(receipt.replace("\"spoken\"", "7"), "current"))
        assertNull(savedNoteReply(receipt, "new"))
        assertNull(savedNoteReply(receipt.replace("device", "cloud"), "current"))
        assertNull(savedNoteReply(receipt.replace("\"local\":true", "\"local\":false"), "current"))
        assertNull(savedNoteReply("""{"ok":true,"result":{"text":"wrong"}}""", "current"))
    }

    @Test
    fun retiringOneVisitBeforeTheDecoderReturnsCannotPublishTheTranscriptOnReopen() = runTest {
        val started = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<String>()
        val store = NotesStore(
            ResilientAlphaAgentTransport(probe = createOfflineProbe()),
            voiceTranscriber = object : NotesVoiceTranscriber {
                override suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult {
                    started.complete(Unit)
                    return VoiceTranscriptionResult.Success(answer.await(), true)
                }
            },
        )
        val id = store.createNote()
        store.beginVoiceRecording(id)
        val clip = checkNotNull(store.finishVoiceRecording(id, "local.m4a", 500))
        val action = async { store.transcribeVoiceClip(id, clip.id) }
        started.await()
        store.cancelTranscription()
        assertEquals(clip.id, store.uiState.value.retryTranscription)
        store.closeEditor()
        store.openNote(id)
        answer.complete("hidden")
        assertFalse(action.await())
        val note = checkNotNull(store.uiState.value.editingNote)
        assertEquals("", note.voiceClips.single().draftTranscript)
        assertEquals("", note.body)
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
            val clip = VoiceNoteClip("one", local.absolutePath, 500L, 0L)
            assertEquals(local, recorder.ownedAudio(clip))
            assertNull(recorder.ownedAudio(clip.copy(id = "different")))
            assertNull(recorder.ownedAudio(clip.copy(filePath = other.absolutePath)))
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

    // spec/app/notes/recording.md, "A native recording stays under its own notification when Notes leaves the foreground"
    @Test
    fun backgroundRecordingRequiresTheCurrentOwnerNoticeAndMicrophone() {
        val flags = listOf(false, true)
        for (owner in flags) for (allowed in flags) for (service in flags) for (notice in flags) {
            val room = TakeRoom(owner, allowed, front = false, busy = false)
            assertFalse(room.mayOpen)
            assertEquals(owner && allowed && service && notice, room.mayContinue(service, notice))
            assertEquals(owner && allowed, room.copy(front = true).mayContinue(service, notice))
        }
    }

    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"
    @Test
    fun notificationControlsFollowOneTakeThroughWindowChangesCallsAndOwnerLoss() {
        val folder = Files.createTempDirectory("notes-background").toFile()
        try {
            val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
            store.createNote(initialTitle = "First")
            val editor = requireNotNull(store.uiState.value.editor)
            var now = 1L
            val events = mutableListOf<String>()
            val recorder = NotesVoiceRecorder(folder, {
                object : VoiceCapture {
                    override fun start(output: File) { events.add("start"); output.writeText("audio") }
                    override fun peak() = 0
                    override fun pause() { events.add("pause") }
                    override fun resume() { events.add("resume") }
                    override fun stop() { events.add("stop") }
                    override fun release() { events.add("release") }
                }
            }, { now })
            val front = TakeRoom(current = true, allowed = true, front = true, busy = false)
            val away = front.copy(front = false)
            val run = NoteTake(store, recorder, editor.visit, "first")
            assertFalse(run.begin(away, false))
            assertFalse(run.begin(front.copy(busy = true), false))
            assertFalse(run.begin(front.copy(current = false), false))
            assertTrue(events.isEmpty())
            assertTrue(run.begin(front, false))
            assertFalse(run.begin(front, false))
            val start = run.receipt
            assertTrue(store.reviewVoiceDiscard(requireNotNull(run.active), true))
            run.leave()
            assertNull(requireNotNull(run.active).discardReview)
            assertTrue(run.update(away, true, true))
            now += 1_500
            run.control(RecordingAction.PAUSE, start, away)
            val paused = run.receipt
            assertTrue(requireNotNull(run.active).paused)
            run.control(RecordingAction.RESUME, paused, away)
            run.control(RecordingAction.RESUME, paused, front.copy(allowed = false))
            run.control(RecordingAction.RESUME, paused, front.copy(current = false))
            assertEquals(listOf("start", "pause"), events)
            now += 30_000
            run.control(RecordingAction.RESUME, paused, front)
            run.control(RecordingAction.PAUSE, start, front)
            assertFalse(requireNotNull(run.active).paused)
            now += 1_000
            assertTrue(run.update(away.copy(busy = true), true, true))
            assertTrue(requireNotNull(run.active).resumeBlocked)
            val blocked = run.receipt
            assertTrue(run.update(front, true, true))
            assertFalse(requireNotNull(run.active).resumeBlocked)
            run.control(RecordingAction.RESUME, blocked, front)
            assertTrue(requireNotNull(run.active).paused)
            assertFalse(run.update(away.copy(current = false), true, true))
            run.finish()
            run.finish()
            assertEquals(listOf("start", "pause", "resume", "pause", "stop", "release"), events)
            val note = requireNotNull(store.uiState.value.editingNote)
            assertEquals(2_500L, note.voiceClips.single().durationMs)

            val next = NoteTake(store, recorder, requireNotNull(store.uiState.value.editor).visit, "second")
            assertTrue(next.begin(front, true))
            assertTrue(store.uiState.value.voiceStatusMessage.orEmpty().contains("stops when you leave"))
            next.control(RecordingAction.PAUSE, start, front)
            run.finish(discarded = true)
            assertFalse(requireNotNull(next.active).paused)
            assertFalse(next.update(away, false, false))
            next.finish()
            assertEquals(listOf("first", "second"), store.uiState.value.editingNote?.voiceClips?.map { it.id })
        } finally {
            folder.deleteRecursively()
        }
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

    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"
    @Test
    fun chatConfirmsOnlyTheDrawnOppositeButtonAfterTheSameTakeAcknowledgesTheCommand() = runTest {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        val id = store.createNote()
        store.setRecordAudioPermission(true)
        store.beginVoiceRecording(id)
        val pause = NotesScreenControl.PAUSE_RECORDING
        val resume = NotesScreenControl.RESUME_RECORDING
        val stop = NotesScreenControl.STOP_RECORDING
        var drawn = true
        var respond = true
        var replace = false
        val commands = mutableListOf<RecordingAction>()
        val frames = NotesScreenFrames(pressRecording = { shown, action ->
            commands.add(action)
            if (replace) store.beginVoiceRecording(id)
            if (respond) store.setRecordingPaused(
                if (replace) checkNotNull(store.uiState.value.voiceRecording) else shown,
                action == RecordingAction.PAUSE, false, 1_000L,
            )
        }) { state, expected ->
            drawn && state === store.uiState.value && expected == if (state.voiceRecording?.paused == true) resume else pause
        }
        val caller = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        fun frame(button: NotesScreenControl) = frames.capture(store.uiState.value, setOf(button, stop))
        fun offer(button: NotesScreenControl) = checkNotNull(actions.offer(caller, frame(button))).targets.single()
        suspend fun press(button: NotesScreenControl, target: String) =
            actions.perform(caller, frame(button), target, ScreenInput.Press)
        assertNull(actions.offer(caller, frame(stop)))
        assertNull(actions.offer(caller, frame(resume)))
        val first = offer(pause)
        assertEquals("Pause", first.label)
        assertEquals(true, press(pause, first.id))
        assertEquals(false, press(pause, first.id))
        val stale = offer(resume)
        assertEquals("Resume", stale.label)
        store.setRecordingPaused(checkNotNull(store.uiState.value.voiceRecording), true, true, 1_000L)
        assertEquals(false, press(resume, stale.id))
        assertNull(actions.offer(caller, frame(resume)))
        store.setRecordingPaused(checkNotNull(store.uiState.value.voiceRecording), true, false, 1_000L)
        assertEquals(true, press(resume, offer(resume).id))
        respond = false
        assertEquals(false, press(pause, offer(pause).id))
        respond = true
        drawn = false
        assertNull(press(pause, offer(pause).id))
        drawn = true
        replace = true
        assertEquals(false, press(resume, offer(resume).id))
        assertEquals(
            listOf(RecordingAction.PAUSE, RecordingAction.RESUME, RecordingAction.PAUSE, RecordingAction.PAUSE, RecordingAction.RESUME),
            commands,
        )
    }

    @Test
    fun chatHasNoControlOnColdRecoveryOrMissingPermissionAndCannotReplayAnEarlierTake() = runTest {
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()))
        val id = store.createNote()
        store.beginVoiceRecording(id)
        val frames = NotesScreenFrames(pressRecording = { _, _ -> error("No command should reach a microphone") })
        val caller = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        fun frame() = frames.capture(store.uiState.value, setOf(NotesScreenControl.PAUSE_RECORDING))
        assertNull(actions.offer(caller, frame()))
        store.setRecordAudioPermission(true)
        val first = frame()
        val old = checkNotNull(actions.offer(caller, first)).targets.single()
        store.beginVoiceRecording(id)
        assertEquals(false, actions.perform(caller, first, old.id, ScreenInput.Press))
        val state = store.uiState.value
        val recovered = checkNotNull(state.voiceRecording).copy(paused = true, recoveredClip = "clip")
        assertNull(actions.offer(caller, frames.capture(
            state.copy(voiceRecording = recovered), setOf(NotesScreenControl.RESUME_RECORDING),
        )))
        assertNull(actions.offer(caller, frames.capture(
            state, setOf(NotesScreenControl.PAUSE_RECORDING, NotesScreenControl.RESUME_RECORDING),
        )))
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

    // spec/app/notes/voice.md, "The owner reads the new transcript, and adding it writes it to the note only as it was shown"
    @Test
    fun failedOwnerAddKeepsThePrivateDraftAndCannotPublishAChange() {
        val db = InMemoryNotesPersistence()
        val clip = VoiceNoteClip("speech", "/local", 500L, 3L, draftTranscript = "Private draft")
        val note = NoteEntry(id = "voice", title = "Review", body = "", voiceClips = listOf(clip),
            updatedEpochSec = 4L, editedLabel = "Now")
        db.upsert(note)
        val full = object : NotesPersistence by db {
            override fun upsert(note: NoteEntry) = error("No storage")
        }
        val store = NotesStore(ResilientAlphaAgentTransport(probe = createOfflineProbe()), full)
        store.openNote(note.id)
        val entry = checkNotNull(store.uiState.value.editingNote)
        assertFalse(store.addTranscript(entry, entry.voiceClips.single(), checkNotNull(store.uiState.value.editor).visit))
        assertEquals(note, store.uiState.value.editingNote)
        assertEquals(note, db.loadAll().single())
        assertTrue(store.pendingDirtyNoteIds().isEmpty())
        assertFalse(NotesShareFormatter.format(note).contains("Private draft"))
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
        val staged = checkNotNull(store.uiState.value.editingNote)
        val waiting = staged.voiceClips.single()
        val visit = checkNotNull(store.uiState.value.editor).visit
        assertEquals("Confirm dentist appointment at three pm.", waiting.draftTranscript)
        assertTrue(staged.body.isEmpty())
        assertTrue(NotesShareFormatter.format(staged).isEmpty())
        assertTrue(store.pendingDirtyNoteIds().isEmpty())
        val restored = NotesDbSchema.deserializeVoiceClips(NotesDbSchema.serializeVoiceClips(staged.voiceClips))
        assertEquals(waiting, restored.single())
        store.closeEditor()
        store.openNote(noteId)
        assertFalse(store.addTranscript(staged, waiting, visit))
        val current = checkNotNull(store.uiState.value.editor).visit
        assertTrue(store.addTranscript(staged, waiting, current))
        assertFalse(store.addTranscript(staged, waiting, current))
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
