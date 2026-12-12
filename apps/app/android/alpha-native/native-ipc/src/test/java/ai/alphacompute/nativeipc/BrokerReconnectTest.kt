package ai.alphacompute.nativeipc

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrokerReconnectTest {
    @Test
    fun allowsAndroidToRecoverBeforeRetryAndCancelsAfterConnection() = runTest {
        var attempts = 0
        val recovery = BrokerReconnect(this)
        recovery.disconnected { attempts++ }
        advanceTimeBy(500)
        recovery.cancel()
        advanceUntilIdle()
        assertEquals(0, attempts)
        recovery.disconnected { attempts++ }
        advanceTimeBy(1_001)
        recovery.cancel()
        advanceUntilIdle()
        assertEquals(1, attempts)
    }

    @Test
    fun coalescesBinderDeathCallbacksAndBoundsUnansweredRetries() = runTest {
        var attempts = 0
        val recovery = BrokerReconnect(this)
        repeat(20) { recovery.disconnected { attempts++ } }
        advanceUntilIdle()
        assertEquals(3, attempts)
        recovery.disconnected { attempts++ }
        recovery.cancel()
        advanceUntilIdle()
        assertEquals(3, attempts)
    }
}
