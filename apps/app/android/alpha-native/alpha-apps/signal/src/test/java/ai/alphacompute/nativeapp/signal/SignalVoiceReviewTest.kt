package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.ChatVoiceMedia
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalVoiceReviewTest {
    private class Fixture(scope: CoroutineScope) : ChatVoiceMedia {
        var allowed = true
        var elapsed = 1000L
        var releases = 0
        var playing = false
        var preparing: CompletableDeferred<Unit>? = null
        var startedCount = 0
        var recordingError = false
        var playbackError = false
        var data = byteArrayOf(-1, -15, 80, 64, 1, 31, -4, 0)
        var automaticStop = false
        val attached = mutableListOf<PendingSignalAttachment>()
        val errors = mutableListOf<String>()
        val voice = SignalVoiceReview(scope, this, { allowed }, attached::add, { errors.add(it) }, { elapsed })

        override suspend fun recordAac(
            stop: CompletableDeferred<Unit>,
            maxBytes: Int,
            maxDurationMs: Int,
            allowed: () -> Boolean,
            started: () -> Unit,
        ): ByteArray {
            try {
                assertEquals(4 * 1024 * 1024, maxBytes)
                assertEquals(90_000, maxDurationMs)
                preparing?.await()
                check(allowed())
                startedCount++
                started()
                if (recordingError) throw IOException("mic unavailable")
                if (automaticStop) elapsed += maxDurationMs else stop.await()
                return data
            } finally {
                releases++
            }
        }

        override suspend fun play(bytes: ByteArray, maxDurationMs: Int, allowed: () -> Boolean) {
            check(allowed())
            assertTrue(bytes === data)
            if (playbackError) throw IOException("unsupported audio")
            playing = true
            try {
                awaitCancellation()
            } finally {
                playing = false
            }
        }

        suspend fun record(duration: Long = 1_000) {
            voice.start()
            yield()
            elapsed += duration
            voice.stop(voice.stage as SignalVoiceStage.Recording)
            yield()
        }
    }

    @Test
    fun previewAndAttachAreSeparateFromExplicitSendAndCannotReplaceTheCaption() = runTest {
        val f = Fixture(this)
        f.record()
        val review = f.voice.stage as SignalVoiceStage.Review
        assertTrue(f.attached.isEmpty())
        assertEquals(1, f.releases)
        f.voice.togglePlayback(review)
        yield()
        assertTrue(f.playing)
        f.voice.attach(review)
        assertTrue(f.attached.isEmpty())
        f.voice.togglePlayback(f.voice.stage as SignalVoiceStage.Review)
        yield()
        assertFalse(f.playing)
        val ready = f.voice.stage as SignalVoiceStage.Review
        f.voice.attach(ready)
        f.voice.attach(ready)
        assertTrue(f.attached.single().voiceNote)
        assertEquals("audio/aac", f.attached.single().contentType)
        assertNull(f.voice.stage)
        val chat = SignalChat("chat", "DirectChat", "Maya")
        val draft = SignalUiState(activeChatId = chat.id, chats = listOf(chat), pendingAttachments = f.attached)
        assertFalse(draft.canSendMessage)
        assertTrue(draft.copy(composerText = "Caption").canSendMessage)
    }

    @Test
    fun pauseBeforeOrDuringCaptureAndRevocationDuringPreviewReleaseResourcesAndDiscardBytes() = runTest {
        val f = Fixture(this)
        f.voice.start()
        f.voice.cancel()
        yield()
        assertEquals(0, f.releases)
        f.voice.start()
        yield()
        f.voice.cancel()
        yield()
        assertEquals(1, f.releases)
        f.record()
        val prior = f.voice.stage as SignalVoiceStage.Review
        f.voice.togglePlayback(prior)
        yield()
        f.allowed = false
        assertFalse(f.voice.checkAccess())
        yield()
        assertFalse(f.playing)
        assertNull(f.voice.stage)
        f.voice.start()
        assertNull(f.voice.stage)
        f.allowed = true
        f.record()
        f.voice.attach(prior)
        assertTrue(f.attached.isEmpty())
        f.voice.cancel()
    }

    @Test
    fun ownerChangedDuringMicrophonePreparationCannotStartTheRecorder() = runTest {
        val f = Fixture(this)
        val prepared = CompletableDeferred<Unit>()
        f.preparing = prepared
        f.voice.start()
        yield()
        assertEquals(SignalVoiceStage.Starting, f.voice.stage)
        f.allowed = false
        prepared.complete(Unit)
        yield()
        assertEquals(0, f.startedCount)
        assertEquals(1, f.releases)
        assertNull(f.voice.stage)
        assertTrue(f.errors.isEmpty())
    }

    @Test
    fun changedOwnerOrVisitAfterStopCannotStageAnEarlierRecording() = runTest {
        val f = Fixture(this)
        f.voice.start()
        yield()
        val live = f.voice.stage as SignalVoiceStage.Recording
        f.elapsed += 1000
        f.voice.stop(live)
        f.allowed = false
        yield()
        assertNull(f.voice.stage)
        assertEquals(1, f.releases)
        assertTrue(f.attached.isEmpty())
        assertTrue(f.errors.isEmpty())
    }

    @Test
    fun durationLimitMovesToReviewAndCancelDoesNotAttach() = runTest {
        val f = Fixture(this)
        f.automaticStop = true
        f.voice.start()
        yield()
        val review = f.voice.stage as SignalVoiceStage.Review
        assertEquals(90_000L, review.durationMs)
        assertEquals(1, f.releases)
        f.voice.cancel()
        f.voice.attach(review)
        assertTrue(f.attached.isEmpty())
    }

    @Test
    fun invalidEncodingOversizeShortAndFailedCapturesDoNotBlockAnotherAttempt() = runTest {
        val f = Fixture(this)
        val valid = f.data
        f.data = "not a voice message".toByteArray()
        f.record()
        assertNull(f.voice.stage)
        f.data = valid.copyOf(SignalStore.MAX_MESSAGE_ATTACHMENT_BYTES + 1)
        f.record()
        assertNull(f.voice.stage)
        f.data = valid
        f.record(30)
        assertNull(f.voice.stage)
        f.recordingError = true
        f.voice.start()
        yield()
        assertNull(f.voice.stage)
        assertEquals(4, f.releases)
        assertEquals(4, f.errors.size)
        f.recordingError = false
        f.record()
        f.playbackError = true
        f.voice.togglePlayback(f.voice.stage as SignalVoiceStage.Review)
        yield()
        assertEquals(5, f.errors.size)
        assertNull(f.voice.stage)
        assertTrue(f.attached.isEmpty())
    }

    @Test
    fun recordingRequiresAConfirmedWritableChatWithoutAConflictingAction() {
        val chat = SignalChat("chat", "DirectChat", "Maya")
        val ready = SignalUiState(
            status = SignalStatus(SignalConnectionState.CONNECTED, connected = true, linking = false),
            activeChatId = chat.id,
            chats = listOf(chat),
        )
        assertTrue(ready.canRecordVoice)
        assertFalse(ready.copy(status = null).canRecordVoice)
        assertFalse(ready.copy(checkingIdentity = true).canRecordVoice)
        assertFalse(ready.copy(unreachable = true).canRecordVoice)
        assertFalse(ready.copy(chats = listOf(chat.copy(safetyState = "Changed"))).canRecordVoice)
        assertFalse(ready.copy(chats = listOf(chat.copy(adminOnly = true))).canRecordVoice)
        assertFalse(ready.copy(chats = listOf(chat.copy(blocked = true))).canRecordVoice)
        assertFalse(ready.copy(sendingMessage = true).canRecordVoice)
        assertFalse(ready.copy(settingsOpen = true).canRecordVoice)
        val item = PendingSignalAttachment("local", "text/plain", "memo.txt", byteArrayOf(1))
        assertFalse(ready.copy(pendingAttachments = listOf(item)).canRecordVoice)
    }
}
