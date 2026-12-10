package ai.alphacompute.os.settings.notifications

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrossAppNotificationsControllerTest {

    private class FakeAdapter : CrossAppNotificationsAdapter {
        var revision = "rev-1"
        var enabled = false
        var paused = false
        var accessGranted = false
        var connected = false
        var history = false
        var openSettingsResult = true
        var failCalls = false
        var clearedRevisions = mutableListOf<String>()

        private fun statusReply(): CrossAppStatusReply {
            if (failCalls) {
                return CrossAppStatusReply(ok = false, errorCode = "SIGNED_OUT", errorMessage = "Sign in required")
            }
            val json = """
                {
                  "revision": "$revision",
                  "enabled": $enabled,
                  "paused": $paused,
                  "accessGranted": $accessGranted,
                  "connected": $connected,
                  "history": $history,
                  "historyUnavailable": false,
                  "apps": [{"packageName":"com.example.chat","label":"Chat","available":true,"preview":false}]
                }
            """.trimIndent()
            return CrossAppStatusReply(ok = true, statusJson = json)
        }

        override suspend fun readStatus(): CrossAppStatusReply = statusReply()

        override suspend fun setCollectionEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply {
            this.enabled = enabled
            if (!enabled) this.history = false
            this.revision = "rev-2"
            return statusReply()
        }

        override suspend fun setHistoryEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply {
            this.history = enabled
            this.revision = "rev-3"
            return statusReply()
        }

        override suspend fun resumeCollection(expectedRevision: String): CrossAppStatusReply {
            this.paused = false
            this.revision = "rev-4"
            return statusReply()
        }

        override suspend fun clearHistory(expectedRevision: String): CrossAppStatusReply {
            clearedRevisions.add(expectedRevision)
            return statusReply()
        }

        override fun openNotificationAccessSettings(): Boolean = openSettingsResult
    }

    @Test
    fun parsesCrossAppStatusAndRejectsMalformedJson() {
        val parsed = parseCrossAppStatusJson(
            """{"revision":"r7","enabled":true,"paused":false,"accessGranted":true,"connected":true,"history":true,"historyUnavailable":false,"apps":[{"packageName":"a"},{"packageName":"b"}]}"""
        )
        assertNotNull(parsed)
        assertEquals("r7", parsed?.revision)
        assertTrue(parsed?.enabled == true)
        assertTrue(parsed?.accessGranted == true)
        assertTrue(parsed?.connected == true)
        assertTrue(parsed?.historyEnabled == true)
        assertEquals(2, parsed?.selectedAppsCount)

        assertNull(parseCrossAppStatusJson(""))
        assertNull(parseCrossAppStatusJson("not-json"))
    }

    @Test
    fun enforcesFailClosedHistoryRequiresCollectionAndTracksResumeAndClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val adapter = FakeAdapter().apply {
            accessGranted = true
            connected = true
            paused = true
        }
        val controller = CrossAppNotificationsController(adapter, dispatcher)
        try {
            controller.refresh()
            advanceUntilIdle()
            assertTrue(controller.state.value.available)
            assertFalse(controller.state.value.enabled)

            controller.setHistoryEnabled(true)
            advanceUntilIdle()
            assertFalse(controller.state.value.historyEnabled)

            controller.setCollectionEnabled(true)
            advanceUntilIdle()
            assertTrue(controller.state.value.enabled)
            assertEquals("rev-2", controller.state.value.revision)

            controller.setHistoryEnabled(true)
            advanceUntilIdle()
            assertTrue(controller.state.value.historyEnabled)

            controller.resumeCollection()
            advanceUntilIdle()
            assertFalse(controller.state.value.paused)

            controller.clearHistory()
            advanceUntilIdle()
            assertEquals(listOf("rev-4"), adapter.clearedRevisions)
            assertEquals("Cleared saved notification history.", controller.state.value.statusMessage)
        } finally {
            controller.close()
        }
    }

    @Test
    fun surfacesHonestStatusWhenSignedOutOrSettingsUnavailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val adapter = FakeAdapter().apply {
            failCalls = true
            openSettingsResult = false
        }
        val controller = CrossAppNotificationsController(adapter, dispatcher)
        try {
            controller.refresh()
            advanceUntilIdle()
            assertFalse(controller.state.value.available)
            assertEquals("Sign in required", controller.state.value.statusMessage)

            assertFalse(controller.openNotificationAccessSettings())
            assertTrue(controller.state.value.statusMessage?.contains("Notification access") == true)
        } finally {
            controller.close()
        }
    }
}
