package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
