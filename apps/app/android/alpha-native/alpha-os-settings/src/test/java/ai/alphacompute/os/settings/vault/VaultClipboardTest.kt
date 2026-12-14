// spec/app/settings/facts.md, "Revealing or copying passes the displayed revision to Android, and deletion first asks for confirmation"
package ai.alphacompute.os.settings.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultClipboardTest {
    @Test
    fun staleTimerCannotClearLaterVaultOrUnrelatedCopies() {
        val clipboard = VaultClipboard()
        var clears = 0
        assertTrue(clipboard.copied("first", 0L) { "first" })
        assertTrue(clipboard.copied("second", 10_000L) { "second" })
        clipboard.expireIfDue(45_000L, { throw AssertionError("too early to inspect the second copy") }) { clears++ }
        clipboard.expireIfDue(55_000L, { "second" }) { clears++ }
        assertEquals(1, clears)
        assertTrue(clipboard.copied("third", 60_000L) { "third" })
        clipboard.expireIfDue(105_000L, { "another app" }) { clears++ }
        clipboard.expireIfDue(110_000L, { "third" }) { clears++ }
        assertEquals(1, clears)
    }

    @Test
    fun deniedOrUnconfirmedWritesCannotReportSuccessOrDisplaceAnEarlierExpiry() {
        val clipboard = VaultClipboard()
        var clears = 0
        assertTrue(clipboard.copied("first", 0L) { "first" })
        assertFalse(clipboard.copied("rejected", 5_000L) { "first" })
        assertFalse(clipboard.copied("unknown", 10_000L) { throw SecurityException() })
        clipboard.expireIfDue(45_000L, { "first" }) { clears++ }
        assertEquals(1, clears)

        assertTrue(clipboard.copied("older", 60_000L) { "older" })
        assertFalse(clipboard.copied("newer", 70_000L) { null })
        clipboard.expireIfDue(105_000L, { "newer" }) { clears++ }
        assertEquals(1, clears)
        clipboard.expireIfDue(115_000L, { "newer" }) { clears++ }
        assertEquals(2, clears)
    }

    @Test
    fun focusRetriesOnlyWhileTheExpiredCopyStillOwnsTheClipboard() {
        val clipboard = VaultClipboard()
        var clears = 0
        assertTrue(clipboard.copied("owned", 0L) { "owned" })
        clipboard.expireIfDue(45_000L, { null }) { clears++ }
        clipboard.expireIfDue(45_100L, { throw SecurityException() }) { clears++ }
        clipboard.expireIfDue(45_200L, { "owned" }) { throw SecurityException() }
        assertEquals(0, clears)
        clipboard.expireIfDue(45_300L, { "owned" }) { clears++ }
        clipboard.expireIfDue(45_400L, { "owned" }) { clears++ }
        assertEquals(1, clears)
        assertTrue(clipboard.copied("prior", 50_000L) { "prior" })
        clipboard.expireIfDue(95_000L, { null }) { clears++ }
        clipboard.expireIfDue(96_000L, { "new owner" }) { clears++ }
        assertEquals(1, clears)
    }
}
