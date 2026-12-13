package ai.alphacompute.nativeapp.calendar

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class AvailabilityDialogTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun SemanticsNode.has(text: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true

    private fun SemanticsNode.tap() = assertTrue(config[SemanticsActions.OnClick].action!!.invoke())

    private fun ComponentActivity.render(review: AvailabilityReview): List<SemanticsNode> {
        val view = ComposeView(this)
        setContentView(view)
        val shown = review.state.value
        view.setContent { AvailabilityContent(review, shown) }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 320, 640)
        return (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
    }

    @Test
    fun requestAccessIsTheOnlyWayForwardWithoutCalendarReadPermission() = runTest {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val source = AvailabilityFixture()
            val requests = mutableListOf<String>()
            val review = AvailabilityReview(source.window, source, { true }, StandardTestDispatcher(testScheduler)) {
                requests.add(it)
            }
            val result = async { review.awaitAnswer() }
            review.open { true }
            runCurrent()
            val actions = controller.get().render(review)
            assertFalse(actions.any { it.has("Check") || it.has("Share") })
            assertFalse(actions.any { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox })
            actions.single { it.has("Request access") }.tap()
            assertEquals(listOf(android.Manifest.permission.READ_CALENDAR), requests)
            assertNull(result.await())
            assertEquals(0, source.listings)
        }
    }

    @Test
    fun tickThenCheckShowsTheExactBusyAnswerBeforeShareAndKeepsLabelsLocal() = runTest {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val source = AvailabilityFixture()
            val window = source.window
            val item = JSONObject().put("start", window.start()).put("end", window.end())
                .put("allDay", false).put("tentative", true)
            val busy = JSONObject(requireNotNull(source.free(1).result)).put("status", "busy")
                .put("busy", JSONArray().put(item)).toString()
            val summary = "Busy · 1 calendar\n${availabilityRange(window)}\n12:00–13:00 · Tentative\nTransparent events ignored · 0"
            source.answer = { AvailabilityAnswer(busy, summary) }
            val review = AvailabilityReview(window, source, { true }, StandardTestDispatcher(testScheduler))
            val result = async { review.awaitAnswer() }
            review.open { true }
            runCurrent()
            val initial = controller.get().render(review)
            assertTrue(initial.any { it.has(availabilityRange(window)) })
            assertTrue(initial.single { it.has("Check") }.config.contains(SemanticsProperties.Disabled))
            assertFalse(initial.any { it.has("Share") })
            val calendar = initial.single { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox }
            assertTrue(calendar.has(source.local.label) && calendar.has(source.local.account))
            assertEquals(ToggleableState.Off, calendar.config[SemanticsProperties.ToggleableState])
            assertTrue(calendar.touchBoundsInRoot.height >= 48)
            calendar.tap()
            val picked = controller.get().render(review)
            assertFalse(picked.any { it.has("Share") })
            picked.single { it.has("Check") }.tap()
            runCurrent()
            val preview = controller.get().render(review)
            assertTrue(preview.any { it.has(summary) })
            assertFalse(preview.any { it.has(source.local.label) || it.has(source.local.account) })
            assertFalse(result.isCompleted)
            preview.single { it.has("Share") }.tap()
            assertEquals(busy, result.await())
            assertEquals(2, source.reads.size)
        }
    }
}
