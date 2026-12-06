package ai.alphacompute.os.settings

import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaSettingsRouteTest {
    @Test
    fun routeNormalizationHandlesAllSixNativeScreensAndFallback() {
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize(null))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize(""))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize("unknown"))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize("HUB"))
        assertEquals(AlphaSettingsRoute.LOCAL_AI, AlphaSettingsRoute.normalize("local-ai"))
        assertEquals(AlphaSettingsRoute.LOCAL_AI, AlphaSettingsRoute.normalize(" Local-AI "))
        assertEquals(AlphaSettingsRoute.PHONE_USE, AlphaSettingsRoute.normalize("phone-use"))
        assertEquals(AlphaSettingsRoute.NOTIFICATIONS, AlphaSettingsRoute.normalize("Notifications"))
        assertEquals(AlphaSettingsRoute.SANDBOXED_PLAY, AlphaSettingsRoute.normalize("sandboxed-play"))
        assertEquals(AlphaSettingsRoute.THEMES, AlphaSettingsRoute.normalize(" themes "))
        assertEquals(AlphaSettingsRoute.LINUX_TERMINAL, AlphaSettingsRoute.normalize("linux-terminal"))
        assertEquals(AlphaSettingsRoute.LINUX_TERMINAL, AlphaSettingsRoute.normalize(" Linux-Terminal "))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun visibleHubRowsOpenOnlyTheirOwnRouteAndOldOffersExpire() {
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
        fun perform(id: String, input: ScreenInput) = actions.perform(assistant, visit.frame(), id, input)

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
    fun eachVisibleDetailCanGoBackAndAProfileReviewCannotBeControlled() {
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
            assertFalse(actions.perform(assistant, visit.frame(), open.targets.single().id, ScreenInput.Press))
            val reopened = requireNotNull(actions.offer(assistant, visit.frame()))
            assertTrue(actions.perform(assistant, visit.frame(), reopened.targets.single().id, ScreenInput.Press))
            assertEquals(AlphaSettingsRoute.HUB, route)
            assertNull(actions.offer(assistant, visit.frame()))
        }
    }

    @Test
    fun localAiSectionParticipatesInHubAndDetailScreenActions() {
        var route = AlphaSettingsRoute.HUB
        val visit = SettingsHubVisit(
            current = { route == AlphaSettingsRoute.HUB },
            navigate = { section ->
                route = section.route
                true
            },
        )
        visit.placed(SettingsHubSection.LOCAL_AI) { true }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsHubFrame>(SettingsHubFrame::describe)
        val offer = requireNotNull(actions.offer(assistant, visit.frame()))
        val localAiTarget = offer.targets.single { it.label == "Local AI" }
        assertTrue(actions.perform(assistant, visit.frame(), localAiTarget.id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.LOCAL_AI, route)

        val detailActions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val detailVisit = SettingsDetailVisit(SettingsHubSection.LOCAL_AI, current = { route == AlphaSettingsRoute.LOCAL_AI }) {
            route = AlphaSettingsRoute.HUB
            true
        }
        val detailOffer = requireNotNull(detailActions.offer(assistant, detailVisit.frame()))
        assertEquals("settings-os-local-ai", detailOffer.layer)
        assertEquals("Back", detailOffer.targets.single().label)
        assertTrue(detailActions.perform(assistant, detailVisit.frame(), detailOffer.targets.single().id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.HUB, route)
    }
}
