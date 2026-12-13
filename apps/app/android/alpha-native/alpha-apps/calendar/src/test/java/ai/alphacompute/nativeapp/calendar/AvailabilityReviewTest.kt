package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarAvailability
import android.Manifest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

internal class AvailabilityFixture : AvailabilityReader {
    val window = AlphaCalendarAvailability("2026-04-05T12:00:00.000Z", "2026-04-05T13:00:00.000Z", "UTC")
    val local = AvailabilityChoice(1L, "Orchid", "Private account", true)
    var offered = listOf(local)
    var listings = 0
    var retired = 0
    val reads = mutableListOf<List<AvailabilityChoice>>()
    var answer: (Int) -> AvailabilityAnswer? = { count -> free(count) }

    fun free(count: Int) = AvailabilityAnswer(
        JSONObject().put("version", 1).put("kind", "calendar_availability")
            .put("window", JSONObject(window.payload()).apply { remove("type") })
            .put("calendarCount", count).put("status", "free").put("busy", org.json.JSONArray())
            .put("transparentIgnored", 0).toString(),
        "Free · $count calendars\n${availabilityRange(window)}\nTransparent events ignored · 0",
    )

    override fun calendars(): List<AvailabilityChoice> {
        listings++
        return offered
    }

    override fun read(window: AlphaCalendarAvailability, selected: List<AvailabilityChoice>): AvailabilityAnswer? {
        assertSame(this.window, window)
        reads.add(selected)
        return answer(selected.size)
    }

    override fun retire() {
        retired++
    }
}

// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"
@OptIn(ExperimentalCoroutinesApi::class)
class AvailabilityReviewTest {
    private fun AvailabilityReview.offering() = state.value as AvailabilityStep.Choosing

    @Test
    fun onlyAFocusedCurrentRequestCanAskForReadAndItRetiresBeforeThePrompt() = runTest {
        for (reason in listOf("prompt", "focus", "owner", "cancel")) {
            val source = AvailabilityFixture()
            val requests = mutableListOf<String>()
            var focused = true
            var current = true
            val review = AvailabilityReview(source.window, source, { current }, StandardTestDispatcher(testScheduler)) {
                assertEquals(1, source.retired)
                requests.add(it)
            }
            val result = async { review.awaitAnswer() }
            review.requestAccess()
            review.open { focused }
            runCurrent()
            assertSame(AvailabilityStep.NeedsAccess, review.state.value)
            assertTrue(requests.isEmpty())
            assertEquals(0, source.listings)
            when (reason) {
                "focus" -> focused = false
                "owner" -> current = false
                "cancel" -> review.cancel()
            }
            review.requestAccess()
            focused = true
            current = true
            review.open { true }
            review.requestAccess()
            assertNull(reason, result.await())
            assertSame(AvailabilityStep.Closed, review.state.value)
            val expected = if (reason == "prompt") listOf(Manifest.permission.READ_CALENDAR) else emptyList()
            assertEquals(reason, expected, requests)
            assertEquals(0, source.listings)
            assertTrue(source.reads.isEmpty())
            assertEquals(1, source.retired)
        }
    }

    @Test
    fun onlyTheCurrentSelectionCanBeCheckedAndOnlyTheShownAnswerCanBeSharedOnce() = runTest {
        val source = AvailabilityFixture()
        source.offered = (1L..17L).map { source.local.copy(id = it, label = "Calendar $it") }
        val review = AvailabilityReview(source.window, source, { true }, StandardTestDispatcher(testScheduler))
        val result = async { review.awaitAnswer() }
        runCurrent()
        assertEquals(0, source.listings)
        review.open { true }
        runCurrent()
        val first = review.offering()
        assertTrue(first.ticked.isEmpty())
        assertFalse(first.canCheck)
        review.check(first)
        review.toggle(first, source.local)
        assertSame(first, review.state.value)
        for (choice in source.offered) review.toggle(review.offering(), choice)
        assertEquals((1L..16L).toSet(), review.offering().ticked)
        assertTrue(review.offering().canCheck)
        val stale = review.offering()
        for (choice in source.offered.drop(1).take(14)) review.toggle(review.offering(), choice)
        review.check(stale)
        runCurrent()
        assertTrue(source.reads.isEmpty())
        review.check(review.offering())
        runCurrent()
        val shown = review.state.value as AvailabilityStep.Answered
        assertEquals(source.free(2).summary, shown.summary)
        val selected = source.reads.single()
        assertEquals(2, selected.size)
        assertSame(source.offered.first(), selected.first())
        assertSame(source.offered[15], selected.last())
        assertFalse(result.isCompleted)
        review.share(AvailabilityStep.Answered(shown.summary))
        assertSame(shown, review.state.value)
        review.share(shown)
        review.share(shown)
        assertEquals(source.free(2).result, result.await())
        assertEquals(listOf(selected, selected), source.reads)
        assertEquals(1, source.retired)
        assertNull(review.awaitAnswer())
    }

    @Test
    fun aSyncedCalendarMalformedAnswerOrChangedRecheckCannotReportFree() = runTest {
        for (reason in listOf("synced", "unknown", "title", "count", "access", "changed", "lost")) {
            val source = AvailabilityFixture()
            if (reason == "synced") source.offered = listOf(source.local.copy(local = false))
            val free = source.free(1)
            source.answer = {
                when (reason) {
                    "unknown" -> AvailabilityAnswer(null, "Unknown")
                    "title" -> free.copy(result = JSONObject(requireNotNull(free.result)).put("title", "Private").toString())
                    "count" -> source.free(2)
                    "access" -> throw SecurityException()
                    "changed" -> if (source.reads.size == 1) free else free.copy(
                        result = JSONObject(requireNotNull(free.result)).put("transparentIgnored", 1).toString(),
                    )
                    else -> if (source.reads.size == 1) free else null
                }
            }
            val review = AvailabilityReview(source.window, source, { true }, StandardTestDispatcher(testScheduler))
            val result = async { review.awaitAnswer() }
            review.open { true }
            runCurrent()
            review.toggle(review.offering(), source.offered.single())
            review.check(review.offering())
            runCurrent()
            if (reason in listOf("changed", "lost")) {
                review.share(review.state.value as AvailabilityStep.Answered)
                runCurrent()
                assertEquals(2, source.reads.size)
            }
            if (reason == "synced") assertTrue(source.reads.isEmpty())
            assertTrue(reason, review.state.value is AvailabilityStep.Unavailable)
            review.cancel()
            assertNull(reason, result.await())
        }
    }

    @Test
    fun dismissingLosingFocusOrRetiringTheOwnerWinsEvenDuringTheLastRead() = runTest {
        for (reason in listOf("early", "focus", "cancel", "owner", "background", "expired")) {
            val source = AvailabilityFixture()
            var current = true
            var focus = true
            val review = AvailabilityReview(source.window, source, { current }, StandardTestDispatcher(testScheduler))
            val result = async { review.awaitAnswer() }
            source.answer = {
                if (source.reads.size == 2) when (reason) {
                    "owner" -> current = false
                    "background" -> focus = false
                    "expired" -> review.cancel()
                }
                source.free(1)
            }
            if (reason == "early") review.cancel()
            review.open { focus }
            runCurrent()
            if (reason != "early") {
                review.toggle(review.offering(), source.local)
                review.check(review.offering())
                runCurrent()
                val shown = review.state.value as AvailabilityStep.Answered
                if (reason == "focus") focus = false
                if (reason == "cancel") review.cancel()
                review.share(shown)
            }
            assertNull(reason, result.await())
            assertSame(AvailabilityStep.Closed, review.state.value)
            assertEquals(1, source.retired)
            assertEquals(when (reason) {
                "early" -> 0
                "focus", "cancel" -> 1
                else -> 2
            }, source.reads.size)
        }
    }
}
