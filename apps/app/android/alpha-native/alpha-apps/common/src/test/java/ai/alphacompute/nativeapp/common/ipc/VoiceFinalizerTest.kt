// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaVoiceContinuation
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.ResultReceiver
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [FrameworkResultReceiver::class])
class VoiceFinalizerTest {
    private class Capture(prepare: (VoiceFinalizer) -> Unit = {}) {
        var stops = 0
        var releases = 0
        var levels = 0
        val words = mutableListOf<String?>()
        val listener = VoiceFinalizer(
            object : RecognitionListener {
                override fun onResults(results: Bundle?) = error("Detached result reached the old composer")
                override fun onError(error: Int) = throw AssertionError("Detached failure reached the old composer")
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) { levels++ }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
            { stops++ },
            { releases++ },
        )
        val unclaimed = mutableListOf<String?>()
        val ticket = listener.also(prepare).detach { unclaimed.add(it) }
        val source = AlphaVoiceContinuation.source(Intent().also(ticket::attach))
        fun receive() = AlphaVoiceContinuation.Pending(source) { words.add(it) }
        fun transcript(value: String) = listener.onResults(Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(value))
        })
    }

    @Test
    fun resultCanArriveOnEitherSideOfTheSwitchAndIsConsumedOnlyOnce() {
        for (before in listOf(false, true)) {
            val capture = Capture()
            if (before) {
                capture.transcript("first phrase")
                capture.listener.onError(SpeechRecognizer.ERROR_CLIENT)
            }
            assertTrue(capture.ticket.isPending)
            capture.receive()
            shadowOf(Looper.getMainLooper()).idle()
            if (!before) capture.transcript("first phrase")
            capture.transcript("late result")
            capture.listener.onError(SpeechRecognizer.ERROR_CLIENT)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(capture.ticket.isPending)
            assertEquals(listOf("first phrase"), capture.words)
            assertTrue(capture.unclaimed.isEmpty())
            assertEquals(1, capture.stops)
            assertEquals(1, capture.releases)
        }
    }

    @Test
    fun destroyingTheSourceBeforeOrAfterTheRequestKeepsOnlyTheDispatchedTranscript() {
        val main = shadowOf(Looper.getMainLooper())
        for (claimed in listOf(false, true)) {
            val capture = Capture { it.onRmsChanged(8f) }
            capture.ticket.onDispatched()
            if (claimed) {
                capture.receive()
                main.idle()
            }
            capture.ticket.releaseHost()
            if (!claimed) capture.receive()
            capture.listener.onRmsChanged(9f)
            capture.listener.onEndOfSpeech()
            main.idleFor(Duration.ofSeconds(7))
            assertEquals(1, capture.levels)
            assertEquals(0, capture.releases)
            capture.transcript("before activity destruction")
            capture.transcript("duplicate")
            main.idle()
            assertEquals(listOf("before activity destruction"), capture.words)
            assertEquals(1, capture.releases)
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    fun discardingASupersededCaptureDoesNotRestorePartialOrFinalWords() {
        val main = shadowOf(Looper.getMainLooper())
        for (completed in listOf(false, true)) {
            val capture = Capture()
            capture.ticket.onDispatched()
            if (completed) capture.transcript("old words")
            capture.ticket.discard()
            assertFalse(capture.ticket.isPending)
            capture.ticket.close()
            capture.transcript("late words")
            capture.receive()
            main.idle()
            assertTrue(capture.unclaimed.isEmpty())
            assertEquals(listOf(null), capture.words)
            assertEquals(1, capture.releases)
        }
    }

    @Test
    fun hostDestructionDoesNotBypassCancellationRejectionOrConnectionTimeout() {
        val main = shadowOf(Looper.getMainLooper())
        val failedStart = Capture()
        failedStart.ticket.releaseHost()
        assertEquals(listOf(null), failedStart.unclaimed)
        failedStart.receive()
        main.idle()
        assertEquals(listOf(null), failedStart.words)
        assertEquals(1, failedStart.releases)

        val cancelled = Capture()
        cancelled.ticket.onDispatched()
        cancelled.receive()
        main.idle()
        cancelled.ticket.close()
        cancelled.ticket.releaseHost()
        cancelled.transcript("late")
        main.idle()
        assertEquals(listOf(null), cancelled.words)
        assertTrue(cancelled.unclaimed.isEmpty())
        assertEquals(1, cancelled.releases)

        val refused = Capture()
        refused.ticket.onDispatched()
        refused.ticket.releaseHost()
        AlphaVoiceContinuation.decline(refused.source)
        main.idle()
        assertFalse(refused.ticket.isPending)
        assertEquals(1, refused.releases)
        assertEquals(listOf(null), refused.unclaimed)

        for (dispatched in listOf(false, true)) {
            val oldHost = Capture()
            oldHost.transcript("keep these words")
            if (dispatched) {
                oldHost.ticket.onDispatched()
                AlphaVoiceContinuation.decline(oldHost.source)
                AlphaVoiceContinuation.decline(oldHost.source)
            } else {
                oldHost.ticket.close()
            }
            main.idle()
            assertEquals(listOf("keep these words"), oldHost.unclaimed)
            assertEquals(1, oldHost.releases)
        }

        val orphan = Capture { it.onEndOfSpeech() }
        orphan.ticket.onDispatched()
        orphan.ticket.releaseHost()
        main.idleFor(Duration.ofSeconds(6))
        assertEquals(1, orphan.releases)
        assertEquals(listOf(null), orphan.unclaimed)
        orphan.receive()
        orphan.transcript("late")
        main.idle()
        assertEquals(listOf(null), orphan.words)
    }

    @Test
    fun onlyAnAttachedRecognizerThatEndedAudioCanWaitForOfflineDecoding() {
        val main = shadowOf(Looper.getMainLooper())
        val orphan = Capture { it.onEndOfSpeech() }
        val early = Capture { it.onEndOfSpeech() }
        val later = Capture()
        val stalled = Capture()
        for (capture in listOf(early, later, stalled)) capture.receive()
        main.idle()
        later.listener.onEndOfSpeech()
        stalled.listener.onEndOfSpeech()
        main.idleFor(Duration.ofSeconds(7))
        assertEquals(1, orphan.releases)
        assertFalse(orphan.ticket.isPending)
        for (capture in listOf(early, later)) {
            assertTrue(capture.ticket.isPending)
            assertEquals(0, capture.releases)
            capture.transcript("quiet words")
            main.idle()
            assertEquals(listOf("quiet words"), capture.words)
            assertEquals(1, capture.releases)
        }
        stalled.listener.onEndOfSpeech()
        main.idleFor(Duration.ofSeconds(14))
        assertFalse(stalled.ticket.isPending)
        assertEquals(listOf(null), stalled.words)
        assertEquals(1, stalled.releases)
    }

    @Test
    fun cancellationTimeoutAndOverlapReleaseTheCorrectRecognizer() {
        val stopped = Capture()
        val request = stopped.receive()
        request.close()
        shadowOf(Looper.getMainLooper()).idle()
        stopped.transcript("late")
        assertTrue(stopped.words.isEmpty())
        assertEquals(1, stopped.releases)

        val timedOut = Capture()
        timedOut.receive()
        val orphaned = Capture()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        timedOut.transcript("late")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(null), timedOut.words)
        assertEquals(1, timedOut.releases)
        assertEquals(1, orphaned.releases)

        val overlap = Capture()
        overlap.receive()
        val other = mutableListOf<String?>()
        AlphaVoiceContinuation.Pending(overlap.source) { other.add(it) }
        shadowOf(Looper.getMainLooper()).idle()
        overlap.transcript("only the first consumer")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("only the first consumer"), overlap.words)
        assertEquals(listOf(null), other)
        assertEquals(1, overlap.releases)
    }

    @Test
    fun aFinishingRecognizerIsNotStoppedAgainAndUnresolvedWordsCannotBeTreatedAsSilence() {
        val finishing = Capture { it.onEndOfSpeech() }
        finishing.receive()
        finishing.transcript("before the switch")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, finishing.stops)
        assertEquals(1, finishing.releases)
        assertEquals(listOf("before the switch"), finishing.words)
        val speaking = Capture { it.onBeginningOfSpeech() }
        val partial = Capture { it.onPartialResults(Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("do not"))
        }) }
        for (capture in listOf(speaking, partial)) {
            capture.receive()
            capture.listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(null), capture.words)
            assertTrue(capture.unclaimed.isEmpty())
            assertEquals(1, capture.releases)
        }
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test
    fun unresolvedAudioWithoutOnsetStaysUnverifiedOnEitherSideOfTheClaim() {
        for (claimed in listOf(true, false)) {
            val capture = Capture()
            if (claimed) {
                capture.receive()
                shadowOf(Looper.getMainLooper()).idle()
            }
            capture.listener.onEndOfSpeech()
            capture.listener.onError(SpeechRecognizer.ERROR_CLIENT)
            if (!claimed) capture.receive()
            capture.transcript("late words")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(null), capture.words)
            assertTrue(capture.unclaimed.isEmpty())
            assertEquals(1, capture.releases)
        }
    }

    @Test
    fun emptySpeechAndAnActualRecognizerFailureStayDistinct() {
        for (error in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_AUDIO)) {
            val capture = Capture()
            capture.receive()
            capture.listener.onError(error)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(if (error == SpeechRecognizer.ERROR_NO_MATCH) "" else null), capture.words)
            assertEquals(1, capture.releases)
        }
    }
}

@Implements(ResultReceiver::class)
class FrameworkResultReceiver
