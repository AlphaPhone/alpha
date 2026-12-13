// spec/app/settings/facts.md, "Revealing or copying passes the displayed revision to Android, and deletion first asks for confirmation"
package ai.alphacompute.os.settings.vault

import org.junit.Assert.assertEquals
import org.junit.Test

class VaultClipboardTest {
    @Test
    fun staleTimerCannotClearLaterVaultOrUnrelatedCopies() {
        val clipboard = VaultClipboard()
        var clears = 0
        clipboard.copied("first", 0L)
        clipboard.copied("second", 10_000L)
        clipboard.expireIfDue(45_000L, { throw AssertionError("too early to inspect the second copy") }) { clears++ }
        clipboard.expireIfDue(55_000L, { "second" }) { clears++ }
        assertEquals(1, clears)
        clipboard.copied("third", 60_000L)
        clipboard.expireIfDue(105_000L, { "another app" }) { clears++ }
        clipboard.expireIfDue(110_000L, { "third" }) { clears++ }
        assertEquals(1, clears)
    }

    @Test
    fun focusRetriesOnlyWhileTheExpiredCopyStillOwnsTheClipboard() {
        val clipboard = VaultClipboard()
        var clears = 0
        clipboard.copied("owned", 0L)
        clipboard.expireIfDue(45_000L, { null }) { clears++ }
        clipboard.expireIfDue(45_100L, { throw SecurityException() }) { clears++ }
        clipboard.expireIfDue(45_200L, { "owned" }) { throw SecurityException() }
        assertEquals(0, clears)
        clipboard.expireIfDue(45_300L, { "owned" }) { clears++ }
        clipboard.expireIfDue(45_400L, { "owned" }) { clears++ }
        assertEquals(1, clears)
        clipboard.copied("prior", 50_000L)
        clipboard.expireIfDue(95_000L, { null }) { clears++ }
        clipboard.expireIfDue(96_000L, { "new owner" }) { clears++ }
        assertEquals(1, clears)
    }
}
