package ai.alphacompute.os.settings.notifications

import ai.alphacompute.os.settings.bridge.SettingsJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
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

        var delayedRead: CompletableDeferred<Unit>? = null
        var selection = emptyList<NotificationApp>()

        override suspend fun readStatus(): CrossAppStatusReply {
            val snapshot = statusReply()
            delayedRead?.await()
            return snapshot
        }

        override suspend fun readChoices() = CrossAppStatusReply(
            ok = true, result = SettingsJson.parseObject("""{"apps":[{"packageName":"com.example.other","label":"Other"}]}"""),
        )

        override suspend fun readHistory() = CrossAppStatusReply(
            ok = true, result = SettingsJson.parseObject("""{"items":[{"appLabel":"Chat","at":42,"state":"posted","text":"private"}]}"""),
        )

        override suspend fun setApps(expectedRevision: String, apps: List<NotificationApp>): CrossAppStatusReply {
            if (revision != expectedRevision) return CrossAppStatusReply(ok = false)
            selection = apps
            return statusReply()
        }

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

        assertNull(parseCrossAppStatusJson("{}"))
        assertNull(parseCrossAppStatusJson("""{"revision":"unverified"}"""))
        assertNull(parseCrossAppStatusJson(""))
        assertNull(parseCrossAppStatusJson("not-json"))
    }

    @Test
    fun pausedCollectionDoesNotReportAnAndroidConnectionWaitUntilResumed() {
        val paused = CrossAppNotificationsUiState(
            revision = "policy-1",
            enabled = true,
            paused = true,
            accessGranted = true,
            connected = false,
        )
        assertEquals("Paused until resumed", paused.collectionSummary)
        assertEquals("Paused until resumed", paused.copy(connected = true).collectionSummary)
        assertEquals("Let Alpha read notifications from chosen apps", paused.copy(enabled = false).collectionSummary)
        assertEquals("Notification settings unavailable", paused.copy(revision = "").collectionSummary)
        val resumed = paused.copy(paused = false)
        assertEquals("Allow notification access in Android Settings", resumed.copy(accessGranted = false).collectionSummary)
        assertEquals("Waiting for Android to connect", resumed.collectionSummary)
        assertEquals("Collection enabled on this device", resumed.copy(connected = true).collectionSummary)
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

            controller.choose(controller.state.value, NotificationChange.History(true))
            advanceUntilIdle()
            assertFalse(controller.state.value.historyEnabled)

            controller.choose(controller.state.value, NotificationChange.Collection(true))
            advanceUntilIdle()
            assertFalse(adapter.enabled)
            val first = controller.state.value
            controller.cancel(first)
            controller.confirm(first)
            advanceUntilIdle()
            assertFalse(adapter.enabled)
            controller.choose(controller.state.value, NotificationChange.Collection(true))
            controller.confirm(first)
            advanceUntilIdle()
            assertFalse(adapter.enabled)
            controller.confirm(controller.state.value)
            advanceUntilIdle()
            assertTrue(controller.state.value.enabled)
            assertEquals("rev-2", controller.state.value.revision)

            controller.choose(controller.state.value, NotificationChange.History(true))
            controller.confirm(controller.state.value)
            advanceUntilIdle()
            assertTrue(controller.state.value.historyEnabled)

            controller.choose(controller.state.value, NotificationChange.Resume)
            controller.confirm(controller.state.value)
            advanceUntilIdle()
            assertFalse(controller.state.value.paused)

            controller.toggleHistory(controller.state.value)
            advanceUntilIdle()
            assertEquals(listOf(HistoryEvent("Chat", 42, "posted")), controller.state.value.history)
            controller.choose(controller.state.value, NotificationChange.Clear)
            val review = controller.state.value
            controller.confirm(review)
            controller.confirm(review)
            advanceUntilIdle()
            assertEquals(listOf("rev-4"), adapter.clearedRevisions)
            assertEquals("Cleared saved notification history.", controller.state.value.statusMessage)
        } finally {
            controller.close()
        }
    }

    @Test
    fun aLateReadOrReviewCannotRestoreAnotherVisitsPolicy() = runTest {
        val wait = CompletableDeferred<Unit>()
        val adapter = FakeAdapter().apply { delayedRead = wait }
        val controller = CrossAppNotificationsController(adapter, StandardTestDispatcher(testScheduler))
        try {
            controller.refresh()
            runCurrent()
            controller.retire()
            adapter.delayedRead = null
            adapter.revision = "second"
            controller.refresh()
            runCurrent()
            wait.complete(Unit)
            advanceUntilIdle()
            assertEquals("second", controller.state.value.revision)
            controller.toggleChoices(controller.state.value)
            advanceUntilIdle()
            val choice = controller.state.value.choices!!.single()
            controller.choose(controller.state.value, NotificationChange.Add(choice))
            advanceUntilIdle()
            assertEquals(choice.copy(preview = false), adapter.selection.last())
            controller.choose(controller.state.value, NotificationChange.Collection(true))
            val review = controller.state.value
            controller.retire()
            controller.confirm(review)
            advanceUntilIdle()
            assertFalse(adapter.enabled)
            assertFalse(controller.state.value.available)
            assertTrue(controller.state.value.apps.isEmpty())
            assertNull(controller.state.value.review)
            assertNull(controller.state.value.choices)
        } finally {
            controller.close()
        }
    }

    // spec/app/settings/android.md, "Story: Change what only Android can change"
    @Test
    fun failedAndroidPageCannotDropAQueuedRequestToStopCollection() = runTest {
        val adapter = FakeAdapter().apply {
            enabled = true
            history = true
            openSettingsResult = false
        }
        val controller = CrossAppNotificationsController(adapter, StandardTestDispatcher(testScheduler))
        try {
            controller.refresh()
            advanceUntilIdle()
            controller.choose(controller.state.value, NotificationChange.Collection(false))
            assertTrue(controller.state.value.loading)
            assertFalse(controller.openNotificationAccessSettings())
            advanceUntilIdle()
            assertFalse(adapter.enabled)
            assertFalse(adapter.history)
            val state = controller.state.value
            assertTrue(state.ready)
            assertEquals("rev-2", state.revision)
            assertFalse(state.enabled)
            assertFalse(state.historyEnabled)
            assertTrue(state.statusMessage?.contains("Notification access") == true)
        } finally {
            controller.close()
        }
    }

    @Test
    fun failedAndroidPageAllowsTheSameReadToFinish() = runTest {
        val wait = CompletableDeferred<Unit>()
        val adapter = FakeAdapter().apply {
            delayedRead = wait
            openSettingsResult = false
        }
        val controller = CrossAppNotificationsController(adapter, StandardTestDispatcher(testScheduler))
        try {
            controller.refresh()
            runCurrent()
            assertTrue(controller.state.value.loading)
            assertFalse(controller.openNotificationAccessSettings())
            wait.complete(Unit)
            advanceUntilIdle()
            assertTrue(controller.state.value.ready)
            assertTrue(controller.state.value.statusMessage?.contains("Notification access") == true)
        } finally {
            controller.close()
        }
    }

    @Test
    fun failedAndroidPageDoesNotLeaveItsMessageOnAnotherVisit() = runTest {
        lateinit var controller: CrossAppNotificationsController
        val adapter = object : CrossAppNotificationsAdapter by FakeAdapter() {
            override fun openNotificationAccessSettings(): Boolean {
                controller.retire()
                controller.refresh()
                return false
            }
        }
        controller = CrossAppNotificationsController(adapter, StandardTestDispatcher(testScheduler))
        try {
            controller.refresh()
            advanceUntilIdle()
            assertFalse(controller.openNotificationAccessSettings())
            assertNull(controller.state.value.statusMessage)
            advanceUntilIdle()
            assertTrue(controller.state.value.ready)
            assertNull(controller.state.value.statusMessage)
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
