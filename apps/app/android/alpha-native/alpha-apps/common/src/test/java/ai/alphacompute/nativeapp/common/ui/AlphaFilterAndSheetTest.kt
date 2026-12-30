package ai.alphacompute.nativeapp.common.ui

import ai.alphacompute.nativeapp.common.screen.ScreenDock
import ai.alphacompute.nativeapp.common.screen.dockInsetPx
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaFilterAndSheetTest {
    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun shortLabelsFillTheRowWhileLongLabelsAndBadgesCanStillScroll() {
        assertArrayEquals(intArrayOf(114, 114, 114), filterSegmentWidths(342, listOf(48, 72, 82)))
        val withBadge = filterSegmentWidths(339, listOf(54, 180, 76))
        assertEquals(180, withBadge[1])
        assertEquals(339, withBadge.sum())
        assertEquals(1, kotlin.math.abs(withBadge[0] - withBadge[2]))
        assertArrayEquals(intArrayOf(120, 152, 90), filterSegmentWidths(247, listOf(120, 152, 90)))
        assertTrue(filterSegmentWidths(220, emptyList()).isEmpty())
        for (n in 1..8) for (available in 1..1300) {
            val required = List(n) { 48 + (it * 67) % 124 }
            val widths = filterSegmentWidths(available, required)
            assertEquals(maxOf(available, required.sum()), widths.sum())
            assertTrue(required.indices.all { widths[it] >= required[it] })
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun sheetContentEndsBeforeTheAssistantAtPixelDensity() {
        val inset = dockInsetPx(84, 2.625f, ScreenDock.WIDE)
        assertTrue(2424 - inset <= 2131)
        assertTrue(dockInsetPx(140, 2.625f, ScreenDock.WIDE) > inset)
    }
}
