package ai.alphacompute.nativeui.components

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaToastOverlayTest {
    @Test
    fun paletteUsesInvertedHighContrastColorsForInkDarkAndCrispLight() {
        val dark = AlphaToastColors.resolve(isDark = true)
        assertEquals(Color(0xFFFFFFFF), dark.containerColor)
        assertEquals(Color(0xFF000000), dark.contentColor)
        assertEquals(AlphaToastTokens.UNDO_BUTTON_ALPHA, dark.undoContainerColor.alpha, 0.005f)

        val light = AlphaToastColors.resolve(isDark = false)
        assertEquals(Color(0xFF000000), light.containerColor)
        assertEquals(Color(0xFFFFFFFF), light.contentColor)
        assertEquals(AlphaToastTokens.UNDO_BUTTON_ALPHA, light.undoContainerColor.alpha, 0.005f)
        assertEquals(0.14f, AlphaToastTokens.UNDO_BUTTON_ALPHA, 0.0001f)

        assertEquals(2_800L, AlphaToastTokens.DEFAULT_AUTO_DISMISS_MS)
        assertEquals(16f, AlphaToastTokens.CornerRadius.value, 0.001f)
        assertEquals(12f, AlphaToastTokens.TopMargin.value, 0.001f)
    }

    @Test
    fun sanitizerSuppressesRawMachineCodesHttpErrorsStackTracesAndJson() {
        val blocked = listOf(
            null,
            "",
            "   \n\t  ",
            "NOT_READY",
            "UNAVAILABLE",
            "ERR_CONNECTION_REFUSED",
            "SQLITE_BUSY",
            "HTTP 500 Internal Server Error",
            "HTTP 404 Not Found",
            "Status 503",
            "java.lang.IllegalStateException: broker disconnected",
            "kotlin.NullPointerException: missing token",
            "IllegalArgumentException: bad input",
            "Failed at ai.alphacompute.nativeapp.Wallet.load(Wallet.kt:42)",
            "{\"error\":\"NOT_READY\"}",
            "[{\"code\":500}]",
            "Sync failed: NOT_READY",
        )
        for (raw in blocked) {
            assertNull("Expected sanitizer to block '$raw'", AlphaToastSanitizer.sanitize(raw))
        }
    }

    @Test
    fun sanitizerPreservesNaturalHumanNoticesAndNormalizesWhitespace() {
        assertEquals("Event deleted", AlphaToastSanitizer.sanitize("  Event deleted  "))
        assertEquals("Moved to Trash", AlphaToastSanitizer.sanitize("Moved\n  to\tTrash"))
        assertEquals("Could not send message", AlphaToastSanitizer.sanitize("Could not send message"))
        assertEquals("Copied link", AlphaToastSanitizer.sanitize("Copied link"))
        assertEquals("Archived 3 conversations", AlphaToastSanitizer.sanitize("Archived 3 conversations"))

        val longNotice = "Could not sync your recent calendar updates right now because the network connection dropped while applying changes across your synced accounts on this device."
        val clamped = AlphaToastSanitizer.sanitize(longNotice)
        assertNotNull(clamped)
        assertEquals(AlphaToastTokens.MAX_MESSAGE_CHARS, clamped!!.length)
        assertTrue(clamped.endsWith("..."))
    }

    @Test
    fun truncatedNoticesPreserveCompleteCharactersAndActionsUseHumanLabels() {
        val prefix = "a".repeat(AlphaToastTokens.MAX_MESSAGE_CHARS - 4)
        assertEquals(prefix + "...", AlphaToastSanitizer.sanitize(prefix + "🙂 text"))
        val state = AlphaToastState()
        assertTrue(state.show("Deleted", undoLabel = "UNKNOWN_ERROR", onUndo = {}))
        assertEquals("Undo", state.current?.undoLabel)
        assertTrue(AlphaToastTokens.MinHeight.value >= 48f)
    }

    @Test
    fun toastStateTracksDistinctKeysSupportsUndoAndRejectsRawErrors() {
        val state = AlphaToastState()
        assertNull(state.current)

        assertFalse(state.show("NOT_READY"))
        assertNull(state.current)

        assertFalse(state.show("HTTP 500"))
        assertNull(state.current)

        var undone = false
        assertTrue(state.show("Deleted note", undoLabel = "Undo", onUndo = { undone = true }))
        val first = state.current
        assertNotNull(first)
        assertEquals("Deleted note", first!!.message)
        assertEquals("Undo", first.undoLabel)
        assertEquals(2_800L, first.autoDismissMs)

        first.onUndo?.invoke()
        assertTrue(undone)

        assertTrue(state.show("Deleted note"))
        val second = state.current
        assertNotNull(second)
        assertNotEquals(first.key, second!!.key)

        state.dismiss()
        assertNull(state.current)
    }
}
