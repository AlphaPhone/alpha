package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy.Decision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationWindowTest {
    private val epoch = "00000000-0000-4000-8000-000000000001"

    private fun page(next: Long, through: Long, body: String = "Update") =
        """{"serviceStatus":"ready","nativeEpoch":"$epoch","nextSequence":$next,"throughSequence":$through,
            "complete":${next == through},"notifications":[
            {"id":"notice-$next","title":"Notice","body":"$body","nativeSequence":$next,"nativeEpoch":"$epoch"}
        ]}"""

    private fun pageWith(next: Long, through: Long, edit: JSONObject.() -> Unit) =
        JSONObject(page(next, through)).apply { getJSONArray("notifications").getJSONObject(0).edit() }.toString()

    private fun policy(vararg allowed: Boolean) = Decision(allowed, smartBundles = true)

    @Test
    fun groupsPagesWithinOneEpochAndRedactsSensitiveLaterNotices() {
        val scan = NotificationWindow()
        assertTrue(scan.append(page(1, 2)))
        assertEquals("/api/notifications?nativeTransport=true&afterSequence=1&nativeEpoch=$epoch&throughSequence=2&limit=128",
            scan.request("next", 32).path)
        assertTrue(scan.append(page(2, 2, "Verification code 602489")))
        assertFalse(scan.needsPage)
        assertFalse(scan.partial)
        val entries = requireNotNull(scan.digest(false, true) { policy(true) })
        assertEquals(2, entries.size)
        assertTrue(entries.first().isPrivacyRedacted)
        assertFalse(entries.toString().contains("602489"))

        for (message in listOf("A1B2C3", "Enter A1B2C3 to continue.", "Please use the code A1B2C3")) {
            val split = NotificationWindow()
            assertTrue(split.append(pageWith(1, 1) {
                put("title", "Verification code").put("body", message)
            }))
            val card = requireNotNull(split.digest(false, true) { policy(true) }).single()
            assertTrue(card.isPrivacyRedacted)
            assertFalse(card.toString().contains("A1B2C3"))
        }
    }

    @Test
    fun skipsAnOldPrefixAndNeverDeclaresSkippedOrTruncatedScansComplete() {
        val scan = NotificationWindow()
        assertTrue(scan.append(page(1, 701)))
        assertTrue(scan.request("tail", 32).path.contains("afterSequence=637&"))
        assertTrue(scan.append(page(701, 701)))
        assertFalse(scan.needsPage)
        assertTrue(scan.partial)
        assertEquals("notice-701", requireNotNull(scan.digest(false, true) { policy(true) }).single().id)

        val bounded = NotificationWindow()
        for (sequence in 1L..6L) assertTrue(bounded.append(page(sequence, 8)))
        assertFalse(bounded.needsPage)
        assertTrue(bounded.partial)
    }

    @Test
    fun onlyUnreadSourcePackagesEnterThePolicyLookupAndOptOutHidesEvenRedactedCards() {
        val scan = NotificationWindow()
        assertTrue(scan.append(pageWith(1, 4) {
            put("body", "Verification code 602489").put("packageName", "org.muted").put("visibility", -1)
        }))
        assertTrue(scan.append(pageWith(2, 4) { put("data", JSONObject().put("sourcePackage", "org.muted")) }))
        assertTrue(scan.append(pageWith(3, 4) { put("readAt", 1).put("packageName", "org.read") }))
        assertTrue(scan.append(pageWith(4, 4) { put("packageName", "org.public") }))
        val result = scan.digest(false, true) { candidates ->
            assertEquals(listOf(AlphaOverlayBrokerProtocol.CORE_PACKAGE, "org.muted", "org.public"), candidates)
            policy(true, false, true)
        }
        assertEquals("notice-4", requireNotNull(result).single().id)
        assertTrue(requireNotNull(scan.digest(false, true) { Decision(BooleanArray(it.size), smartBundles = false) }).isEmpty())
        assertNull(scan.digest(false, true) { null })
        assertNull(scan.digest(false, true) { policy(true) })
        assertNull(scan.digest(false, true) { policy(true, true, true, true) })
        assertNull(scan.digest(false, true) { error("provider unavailable") })
    }

    @Test
    fun nativeProjectionUsesFixedPackageHintsAndChecksEverySourceBeforeGrouping() {
        val scan = NotificationWindow()
        assertTrue(scan.append(pageWith(1, 6) { put("deepLink", "/telegram/chats/chat:12") }))
        assertTrue(scan.append(pageWith(2, 6) { put("groupKey", "signal:chat-id") }))
        assertTrue(scan.append(pageWith(3, 6) { put("groupKey", "slack:T321:account") }))
        assertTrue(scan.append(pageWith(4, 6) { put("data", JSONObject().put("ownerType", "clock")) }))
        assertTrue(scan.append(pageWith(5, 6) { put("category", "workflow") }))
        assertTrue(scan.append(pageWith(6, 6) { put("deepLink", "/calendar").put("packageName", "org.unrelated") }))
        val result = scan.digest(false, true) { candidates ->
            assertEquals(
                listOf(AlphaOverlayBrokerProtocol.CORE_PACKAGE, "ai.alphacompute.native.telegram",
                    "ai.alphacompute.native.signal", "ai.alphacompute.native.slack", "ai.alphacompute.native.clock",
                    "ai.alphacompute.native.workflows", "org.unrelated", "ai.alphacompute.native.calendar"),
                candidates,
            )
            val allowed = BooleanArray(candidates.size) { !candidates[it].startsWith("ai.alphacompute.native.") }
            Decision(allowed, smartBundles = true)
        }
        assertTrue(requireNotNull(result).isEmpty())
    }

    @Test
    fun snoozeReceiptsRespectRemindersExclusionsAfterCoreStripsTheReminderId() {
        val scan = NotificationWindow()
        assertTrue(scan.append(pageWith(1, 3) {
            put("category", "reminder").put("groupKey", "alpha-reminder:orchid").put("title", "Snoozed: Orchid")
        }))
        assertTrue(scan.append(pageWith(2, 3) {
            put("category", "reminder").put("groupKey", "alpha-reminder:private").put("body", "Verification code 602489")
        }))
        assertTrue(scan.append(pageWith(3, 3) {
            put("category", "reminder").put("groupKey", "alpha-reminder-other:orchid")
        }))
        val allowed = requireNotNull(scan.digest(false, true) { candidates ->
            Decision(BooleanArray(candidates.size) { true }, smartBundles = true)
        })
        assertEquals(3, allowed.size)
        assertFalse(allowed.toString().contains("602489"))
        val filtered = requireNotNull(scan.digest(false, true) { candidates ->
            Decision(BooleanArray(candidates.size) { candidates[it] != "ai.alphacompute.native.reminders" }, smartBundles = true)
        })
        assertEquals(listOf("notice-3"), filtered.map { it.id })
        assertTrue(requireNotNull(scan.digest(false, true) { policy(false, true) }).isEmpty())
    }

    @Test
    fun turningOffSmartBundlesSplitsThreadsWithoutBringingBackExcludedNotices() {
        val scan = NotificationWindow()
        assertTrue(scan.append(pageWith(1, 3) { put("groupKey", "updates") }))
        assertTrue(scan.append(pageWith(2, 3) { put("groupKey", "updates").put("packageName", "org.muted") }))
        assertTrue(scan.append(pageWith(3, 3) { put("groupKey", "updates") }))
        fun digest(group: Boolean) = requireNotNull(scan.digest(false, true) {
            Decision(booleanArrayOf(true, false), smartBundles = group)
        })
        val bundled = digest(true).single()
        assertEquals("notice-3", bundled.id)
        assertEquals(2, bundled.messageCount)
        val individual = digest(false)
        assertEquals(listOf("notice-3", "notice-1"), individual.map { it.id })
        assertTrue(individual.all { it.messageCount == 1 && !it.sentToCloud })
        assertEquals(bundled, digest(true).single())
    }

    @Test
    fun rejectsRepeatsChangedEpochsAndMalformedBoundaries() {
        for (invalid in listOf(
            page(1, 3),
            page(2, 4),
            page(2, 3).replace(epoch, epoch.dropLast(1) + "2"),
            page(2, 3).replace(epoch, "other&limit=500"),
            page(2, 3).replace("false", "true"),
        )) {
            val scan = NotificationWindow()
            assertTrue(scan.append(page(1, 3)))
            assertFalse(scan.append(invalid))
        }
    }
}
