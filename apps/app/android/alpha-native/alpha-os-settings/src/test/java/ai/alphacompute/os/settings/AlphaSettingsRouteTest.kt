package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeThemeScreen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaSettingsRouteTest {
    @Test
    fun routeNormalizationHandlesAllFiveNativeScreensAndFallback() {
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize(null))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize(""))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize("unknown"))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize("HUB"))
        assertEquals(AlphaSettingsRoute.PHONE_USE, AlphaSettingsRoute.normalize("phone-use"))
        assertEquals(AlphaSettingsRoute.NOTIFICATIONS, AlphaSettingsRoute.normalize("Notifications"))
        assertEquals(AlphaSettingsRoute.SANDBOXED_PLAY, AlphaSettingsRoute.normalize("sandboxed-play"))
        assertEquals(AlphaSettingsRoute.THEMES, AlphaSettingsRoute.normalize(" themes "))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun visibleHubRowsOpenOnlyTheirOwnRouteAndOldOffersExpire() = runTest {
        var route = AlphaSettingsRoute.HUB
        var themesVisible = false
        val opened = mutableListOf<String>()
        val visit = SettingsHubVisit(
            current = { route == AlphaSettingsRoute.HUB },
            navigate = { section ->
                route = section.route
                opened += route
                true
            },
        )
        visit.placed(SettingsHubSection.NOTIFICATIONS) { true }
        visit.placed(SettingsHubSection.THEMES) { themesVisible }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsHubFrame>(SettingsHubFrame::describe)
        fun offer() = actions.offer(assistant, visit.frame())
        suspend fun perform(id: String, input: ScreenInput) = requireNotNull(actions.perform(assistant, visit.frame(), id, input))

        val clipped = requireNotNull(offer())
        assertEquals("settings-os-hub", clipped.layer)
        assertEquals(listOf("Notification summaries" to "button"), clipped.targets.map { it.label to it.role })
        themesVisible = true
        assertFalse(perform(clipped.targets.single().id, ScreenInput.Press))

        val visible = requireNotNull(offer())
        val themes = visible.targets.single { it.label == "Themes & navigation" }
        assertFalse(perform(themes.id, ScreenInput.Fill("Dark")))
        assertTrue(perform(themes.id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.THEMES, route)
        assertNull(offer())

        route = AlphaSettingsRoute.HUB
        assertFalse(perform(themes.id, ScreenInput.Press))
        val notifications = requireNotNull(offer()).targets.single { it.label == "Notification summaries" }
        assertTrue(perform(notifications.id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.NOTIFICATIONS, route)
        assertEquals(listOf(AlphaSettingsRoute.THEMES, AlphaSettingsRoute.NOTIFICATIONS), opened)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun eachVisibleDetailCanGoBackAndAProfileReviewCannotBeControlled() = runTest {
        for (section in SettingsHubSection.entries) {
            var route = section.route
            var covered = false
            val assistant = Any()
            val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
            val visit = SettingsDetailVisit(section, current = { route == section.route && !covered }) {
                route = AlphaSettingsRoute.HUB
                true
            }
            val open = requireNotNull(actions.offer(assistant, visit.frame()))
            assertEquals("settings-os-${section.route}", open.layer)
            assertEquals("Back", open.targets.single().label)

            covered = true
            assertNull(actions.offer(assistant, visit.frame()))
            covered = false
            assertEquals(false, actions.perform(assistant, visit.frame(), open.targets.single().id, ScreenInput.Press))
            val reopened = requireNotNull(actions.offer(assistant, visit.frame()))
            assertEquals(true, actions.perform(assistant, visit.frame(), reopened.targets.single().id, ScreenInput.Press))
            assertEquals(AlphaSettingsRoute.HUB, route)
            assertNull(actions.offer(assistant, visit.frame()))
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun themesShowsCurrentChoicesAndWaitsForTheSelectedAppearance() = runTest {
        var current = true
        val selected = CompletableDeferred<Boolean>()
        val invoked = CompletableDeferred<Unit>()
        val ink = ScreenControl.Button("Ink Dark") {
            invoked.complete(Unit)
            selected.await()
        }
        fun choice(label: String, isSelected: Boolean, button: ScreenControl.Button? = null) =
            DrawnThemeChoice(NativeThemeScreen.Choice(label, isSelected), button)
        var choices = listOf(choice("Material You", true), choice("Ink Dark", false, ink))
        val visit = SettingsDetailVisit(SettingsHubSection.THEMES, { current }, { choices }) {
            current = false
            true
        }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        fun describe() = NativeThemeScreen.decode(NativeThemeScreen.encode(requireNotNull(visit.frame()?.themeChoices)))
            ?.map { it.label() to it.selected() }

        val first = requireNotNull(actions.offer(assistant, visit.frame()))
        assertEquals(listOf("Material You" to true, "Ink Dark" to false), describe())
        val target = first.targets.single { it.label == "Ink Dark" }
        val pending = async { actions.perform(assistant, visit.frame(), target.id, ScreenInput.Press) }
        invoked.await()
        assertFalse(pending.isCompleted)
        assertEquals(false, actions.perform(assistant, visit.frame(), target.id, ScreenInput.Press))
        choices = listOf(choice("Material You", false), choice("Ink Dark", true, ink))
        selected.complete(true)
        assertEquals(true, pending.await())
        assertEquals(listOf("Material You" to false, "Ink Dark" to true), describe())

        val beforeScroll = requireNotNull(actions.offer(assistant, visit.frame()))
        choices = listOf(choice("Focused Home & Back", false), choice("Stock Android gestures", true))
        assertEquals(false, actions.perform(assistant, visit.frame(), beforeScroll.targets.single { it.label == "Ink Dark" }.id, ScreenInput.Press))
        assertEquals(listOf("Focused Home & Back" to false, "Stock Android gestures" to true), describe())
        val back = requireNotNull(actions.offer(assistant, visit.frame())).targets.single()
        assertEquals("Back", back.label)
        assertEquals(true, actions.perform(assistant, visit.frame(), back.id, ScreenInput.Press))
        assertNull(visit.frame())
        assertNull(NativeThemeScreen.decode(arrayOf("+Material You\nprivate")))
    }
}
