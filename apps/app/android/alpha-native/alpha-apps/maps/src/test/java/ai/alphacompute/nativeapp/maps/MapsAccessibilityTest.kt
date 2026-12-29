package ai.alphacompute.nativeapp.maps

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-mdpi")
class MapsAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.labels() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun render(
        content: @Composable () -> Unit, focused: Boolean = false, check: (List<SemanticsNode>) -> Unit,
    ) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            view.setContent(content)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(740, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 360, 740)
            if (focused) view.dispatchWindowFocusChanged(true)
            check((view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk())
        }
    }

    // spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
    @Test
    fun creditsCloseButtonNamesItsActionWithoutTheAttribution() {
        var closed = false
        render({ CloseMapCredits(Modifier) { closed = true } }) { nodes ->
            val button = nodes.single { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
            assertEquals(listOf("Close map credits"), button.config[SemanticsProperties.ContentDescription])
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
        }
        assertTrue(closed)
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun refocusingReopensSearchAndOnlyAnAcceptedCategoryReleasesTheKeyboard() {
        val placements = MapsPlacements {}
        val pane = MapsSearchPane()
        var opened = 0
        var accepted = false
        var attempts = 0
        render({
            Column {
                FloatingSearchBar("", false, Color.White, {}, {}, {}, { _, _ -> }, placements) { opened++ }
                MapsSearchSheet(MapsUiState(searchPane = pane), pane, placements, true, {}) {
                    attempts++
                    accepted
                }
            }
        }, focused = true) { nodes ->
            val field = nodes.single { it.config.contains(SemanticsActions.SetText) }
            val focus = requireNotNull(field.config[SemanticsActions.RequestFocus].action)
            val coffee = nodes.single { "Coffee" in it.labels() }
            val press = requireNotNull(coffee.config[SemanticsActions.OnClick].action)
            assertTrue(focus())
            assertEquals(1, opened)
            assertTrue(press())
            focus()
            assertEquals(1, opened)
            accepted = true
            assertTrue(press())
            assertTrue(focus())
            assertEquals(2, opened)
            assertEquals(2, attempts)
        }
    }

    // spec/app/maps/index.md, "Directions are asked for a way of travelling the provider offers, and another way asks again from the same start"
    @Test
    fun modesExposeOneNameAndOneSelectionAndOnlyTheActiveTurnIsSelectedDuringGuidance() {
        val start = GeoPoint(0.0, 0.0)
        val end = GeoPoint(0.0, 0.01)
        val route = RoutePlan(
            TravelMode.WALK, 1100.0, 900.0, listOf(start, end),
            listOf(RouteStep("Walk east", "depart", 1100.0, start), RouteStep("Arrive", "arrive", 0.0, end)),
            "Test", MapsDataSource.ALPHA_CLOUD,
        )
        val chosen = mutableListOf<TravelMode>()
        for (guiding in listOf(false, true)) {
            val placements = MapsPlacements {}
            render({
                DirectionsSheet(
                    placements, null, TravelMode.WALK, false, route, true, guiding, 1,
                    { chosen.add(it) }, {}, {}, {},
                )
            }) { nodes ->
                val modes = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
                assertEquals(TravelMode.entries.map { it.label }, modes.map { it.labels().single() })
                assertEquals("Walk", modes.single { it.config[SemanticsProperties.Selected] }.labels().single())
                for (mode in modes) {
                    assertTrue(mode.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty())
                    assertEquals(guiding, mode.config.contains(SemanticsProperties.Disabled))
                }
                if (guiding) {
                    assertTrue(nodes.single { "Arrive" in it.labels() }.config[SemanticsProperties.Selected])
                    assertFalse(nodes.single { "Walk east" in it.labels() }.config[SemanticsProperties.Selected])
                } else {
                    val drive = modes.single { "Drive" in it.labels() }
                    assertTrue(drive.config[SemanticsActions.OnClick].action!!.invoke())
                }
            }
        }
        assertEquals(listOf(TravelMode.DRIVE), chosen)
    }

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute"
    @Test
    fun aCloudWaitAnnouncesOnlyItsGenericNoticeInFront() {
        val wait = MapsCloudWait(60_000L, "Limit reached · retry later")
        render({
            Column {
                MapsStatusCard(wait.notice, true, false, Color.White, null, null, wait)
                MapsStatusCard(wait.notice, false, false, Color.White, null, null, wait)
            }
        }) { nodes ->
            val status = nodes.single { it.config.contains(SemanticsProperties.LiveRegion) }
            assertEquals(LiveRegionMode.Polite, status.config[SemanticsProperties.LiveRegion])
            assertEquals(listOf(wait.notice), status.labels())
        }
    }

    // spec/app/maps/index.md, "A fix goes to whoever holds the location"
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun onlyForegroundGenericStatusIsAPoliteLiveRegion() {
        val placements = MapsPlacements {}
        render({
            Column {
                Column(Modifier.onGloballyPositioned { placements.report(MapsPlacement.Top, placements, it) }) {
                    MapsStatusCard(MapsStore.PRECISE_GUIDANCE_MESSAGE, true, false, Color.White, {}, null, placements = placements)
                }
                Column(Modifier.onGloballyPositioned { placements.report(MapsPlacement.Bottom, placements, it) }) {
                    MapsStatusCard(MapsStore.WAITING_FOR_GPS_MESSAGE, false, false, Color.White, {}, null)
                    MapsStatusCard("Arrived at Private Place.", true, false, Color.White, {}, null)
                }
            }
        }) { nodes ->
            val status = nodes.single { it.config.contains(SemanticsProperties.LiveRegion) }
            assertEquals(LiveRegionMode.Polite, status.config[SemanticsProperties.LiveRegion])
            assertEquals(listOf(MapsStore.PRECISE_GUIDANCE_MESSAGE), status.labels())
            val dismiss = MapsPlacement.Button.DISMISS_STATUS
            assertTrue(dismiss in placements.visibleTargets(Float.POSITIVE_INFINITY))
            assertFalse(dismiss in placements.visibleTargets(status.boundsInWindow.top))
        }
    }
}
