package ai.alphacompute.os.overlay.ipc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationWindowTest {
    private val epoch = "00000000-0000-4000-8000-000000000001"

    private fun page(next: Long, through: Long, body: String = "Update") =
        """{"serviceStatus":"ready","nativeEpoch":"$epoch","nextSequence":$next,"throughSequence":$through,
            "complete":${next == through},"notifications":[
            {"id":"notice-$next","title":"Notice","body":"$body","nativeSequence":$next,"nativeEpoch":"$epoch"}
        ]}"""

    @Test
    fun groupsPagesWithinOneEpochAndRedactsSensitiveLaterNotices() {
        val scan = NotificationWindow()
        assertTrue(scan.append(page(1, 2)))
        assertEquals("/api/notifications?nativeTransport=true&afterSequence=1&nativeEpoch=$epoch&throughSequence=2&limit=128",
            scan.request("next", 32).path)
        assertTrue(scan.append(page(2, 2, "Verification code 602489")))
        assertFalse(scan.needsPage)
        assertFalse(scan.partial)
        val entries = requireNotNull(scan.digest(false, true))
        assertEquals(2, entries.size)
        assertTrue(entries.first().isPrivacyRedacted)
        assertFalse(entries.toString().contains("602489"))
    }

    @Test
    fun skipsAnOldPrefixAndNeverDeclaresSkippedOrTruncatedScansComplete() {
        val scan = NotificationWindow()
        assertTrue(scan.append(page(1, 701)))
        assertTrue(scan.request("tail", 32).path.contains("afterSequence=637&"))
        assertTrue(scan.append(page(701, 701)))
        assertFalse(scan.needsPage)
        assertTrue(scan.partial)
        assertEquals("notice-701", requireNotNull(scan.digest(false, true)).single().id)

        val bounded = NotificationWindow()
        for (sequence in 1L..6L) assertTrue(bounded.append(page(sequence, 8)))
        assertFalse(bounded.needsPage)
        assertTrue(bounded.partial)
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
