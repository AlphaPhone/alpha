package ai.alphacompute.nativeapp.common.screen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenActionStatusTest {
    @Test
    fun returnsAppliedRefusedAndUnconfirmedDeterministically() = runTest {
        assertEquals(
            "applied",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) { true },
        )
        assertEquals(
            "refused",
            resolveDirectActionStatus(canExecute = false, stillAuthorized = { true }) { true },
        )
        assertEquals(
            "refused",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) { false },
        )
        assertEquals(
            "unconfirmed",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { false }) { true },
        )
        assertEquals(
            "unconfirmed",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) { null },
        )
        assertEquals(
            "unconfirmed",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }, timeoutMs = 10L) {
                delay(100L)
                true
            },
        )
    }

    @Test
    fun catchesUnexpectedActionFailuresWithoutCrashingAndPropagatesCancellation() = runTest {
        assertEquals(
            "refused",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) {
                throw IllegalStateException("screen boom")
            },
        )
        var cancelled = false
        try {
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) {
                throw CancellationException("caller cancelled")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
