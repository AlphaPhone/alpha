package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeipc.ProfilePreviewState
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
        assertEquals(AlphaSettingsRoute.ACCOUNT, AlphaSettingsRoute.normalize("account"))
        assertEquals(AlphaSettingsRoute.ACCOUNT, AlphaSettingsRoute.normalize(" Account "))
        assertEquals(AlphaSettingsRoute.UPDATES, AlphaSettingsRoute.normalize("updates"))
        assertEquals(AlphaSettingsRoute.UPDATES, AlphaSettingsRoute.normalize(" Updates "))
        assertEquals(AlphaSettingsRoute.PASSWORDS, AlphaSettingsRoute.normalize("passwords"))
        assertEquals(AlphaSettingsRoute.PASSWORDS, AlphaSettingsRoute.normalize(" Passwords "))
        assertEquals(AlphaSettingsRoute.PROVIDER_KEYS, AlphaSettingsRoute.normalize("provider-keys"))
        assertEquals(AlphaSettingsRoute.PROVIDER_KEYS, AlphaSettingsRoute.normalize(" Provider-Keys "))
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
    fun eachVisibleDetailCanGoBackAndItsCoveredControlsAreRetired() = runTest {
        for (section in SettingsHubSection.entries) {
            var route = section.route
            var covered = false
            val assistant = Any()
            val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
            val drawn = when (section) {
                SettingsHubSection.PHONE_USE -> listOf(NativeSettingsScreen.Choice("Foreground display", true),
                    NativeSettingsScreen.Choice(NativeSettingsScreen.ACCESSIBILITY_FALLBACK, false))
                SettingsHubSection.SANDBOXED_PLAY -> listOf(NativeSettingsScreen.Choice(NativeSettingsScreen.INSTALL_PLAY, false))
                else -> emptyList()
            }
            val visit = SettingsDetailVisit(section, current = { route == section.route && !covered },
                readChoices = { drawn.map { DrawnSettingChoice(it) } }) {
                route = AlphaSettingsRoute.HUB
                true
            }
            val open = requireNotNull(actions.offer(assistant, visit.frame()))
            assertEquals("settings-os-${section.route}", open.layer)
            assertEquals("Back", open.targets.single().label)
            section.panel?.let { panel ->
                val choices = requireNotNull(visit.frame()?.settingsChoices)
                assertEquals(drawn, NativeSettingsScreen.decode(panel, NativeSettingsScreen.encode(choices)))
                assertNull(NativeSettingsScreen.decode(panel, arrayOf("+Owner-only setting detail")))
            }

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
    fun onlyTheVisibleCancelCanDismissTheExactPhoneUseProfilePreview() = runTest {
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val phoneUse = SettingsDetailVisit(SettingsHubSection.PHONE_USE, current = { false }, back = { false })
        val preview = SettingsProfilePreviewVisit()
        val focus = ProfilePreviewState(1, "focus", "Focus Mode", emptyList(), emptyList())
        var current: ProfilePreviewState? = focus
        fun cancelFor(opening: ProfilePreviewState) = ScreenControl.Button(NativeSettingsScreen.CANCEL_PREVIEW) {
            if (current != opening) false else {
                current = null
                preview.heading = null
                true
            }
        }

        val firstCancel = cancelFor(focus)
        assertNull(phoneUse.frame())
        assertNull(actions.offer(assistant, preview.frame(current, firstCancel)))
        preview.heading = focus.visit
        assertNull(actions.offer(assistant, preview.frame(current, null)))
        val first = requireNotNull(actions.offer(assistant, preview.frame(current, firstCancel)))
        assertEquals(NativeSettingsScreen.ProfilePreview.FOCUS.layer, first.layer)
        assertEquals(NativeSettingsScreen.CANCEL_PREVIEW, first.targets.single().label)

        val reopened = focus.copy(visit = 2)
        current = reopened
        val newCancel = cancelFor(reopened)
        assertNull(actions.offer(assistant, preview.frame(current, newCancel)))
        preview.heading = reopened.visit
        val drawn = requireNotNull(preview.frame(current, newCancel))
        assertEquals(false, actions.perform(assistant, drawn, first.targets.single().id, ScreenInput.Press))
        assertEquals(reopened, current)
        val next = requireNotNull(actions.offer(assistant, drawn))
        assertEquals(true, actions.perform(assistant, drawn, next.targets.single().id, ScreenInput.Press))
        assertNull(actions.offer(assistant, preview.frame(current, null)))
        val returned = SettingsDetailVisit(SettingsHubSection.PHONE_USE, current = { current == null }, back = { true })
        assertEquals("Back", requireNotNull(actions.offer(assistant, returned.frame())).targets.single().label)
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
            DrawnSettingChoice(NativeSettingsScreen.Choice(label, isSelected), button)
        var choices = listOf(choice("Material You", true), choice("Ink Dark", false, ink))
        val visit = SettingsDetailVisit(SettingsHubSection.THEMES, { current }, { choices }) {
            current = false
            true
        }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        fun describe() = NativeSettingsScreen.decode(
            NativeSettingsScreen.Panel.THEMES,
            NativeSettingsScreen.encode(requireNotNull(visit.frame()?.settingsChoices)),
        )?.map { it.label() to it.selected() }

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
        assertNull(NativeSettingsScreen.decode(NativeSettingsScreen.Panel.THEMES, arrayOf("+Material You\nprivate")))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun phoneUseShowsOnlyTheVisiblePreviewButtonAndWaitsForThePrivatePreview() = runTest {
        var covered = false
        var resumed = true
        val invoked = CompletableDeferred<Unit>()
        val drawnPreview = CompletableDeferred<Boolean>()
        val label = NativeSettingsScreen.PREVIEW_FOCUS
        val focus = DrawnSettingChoice(NativeSettingsScreen.Choice(label, false), ScreenControl.Button(label) {
            covered = true
            invoked.complete(Unit)
            drawnPreview.await()
        })
        val visit = SettingsDetailVisit(SettingsHubSection.PHONE_USE, current = { resumed && !covered },
            readChoices = { listOf(focus) }, resumed = { resumed }) { true }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val offer = requireNotNull(actions.offer(assistant, visit.frame()))
        assertEquals(listOf("Back", label), offer.targets.map { it.label })
        assertTrue(NativeSettingsScreen.Panel.PHONE_USE.admitsPress(label))
        assertFalse(NativeSettingsScreen.Panel.PHONE_USE.admitsPress("Apply"))
        val press = async { actions.perform(assistant, visit.frame(), offer.targets.last().id, ScreenInput.Press) }
        invoked.await()
        assertFalse(press.isCompleted)
        assertNull(actions.offer(assistant, visit.frame()))
        drawnPreview.complete(true)
        assertEquals(true, press.await())
        resumed = false
        covered = false
        assertNull(actions.offer(assistant, visit.frame()))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun notificationsShowsPublicChoicesAndOffersOnlySmartBundles() = runTest {
        val panel = NativeSettingsScreen.Panel.NOTIFICATIONS
        var checked = true
        val bundles = ScreenControl.Button(NativeSettingsScreen.SMART_BUNDLES) {
            checked = false
            true
        }
        val visit = SettingsDetailVisit(SettingsHubSection.NOTIFICATIONS, { true }, {
            listOf(
                DrawnSettingChoice(NativeSettingsScreen.Choice(NativeSettingsScreen.NOTIFICATION_SUMMARIES, true)),
                DrawnSettingChoice(NativeSettingsScreen.Choice(NativeSettingsScreen.SMART_BUNDLES, checked), bundles),
                DrawnSettingChoice(NativeSettingsScreen.Choice("On-device Gemma only", true)),
            )
        }) { true }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val screen = requireNotNull(visit.frame())
        val offered = requireNotNull(actions.offer(assistant, screen))
        assertEquals(listOf("Back", NativeSettingsScreen.SMART_BUNDLES), offered.targets.map { it.label })
        assertEquals(true, actions.perform(assistant, visit.frame(), offered.targets.last().id, ScreenInput.Press))
        val choices = requireNotNull(visit.frame()?.settingsChoices)
        assertEquals(listOf(true, false, true), NativeSettingsScreen.decode(panel, NativeSettingsScreen.encode(choices))?.map { it.selected() })
        assertNull(NativeSettingsScreen.decode(panel, arrayOf("+Private installed app fixture")))
    }

    @Test
    fun localAiSectionParticipatesInHubAndDetailScreenActions() = runTest {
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
        assertEquals(true, actions.perform(assistant, visit.frame(), localAiTarget.id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.LOCAL_AI, route)

        val detailActions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val detailVisit = SettingsDetailVisit(SettingsHubSection.LOCAL_AI, current = { route == AlphaSettingsRoute.LOCAL_AI }) {
            route = AlphaSettingsRoute.HUB
            true
        }
        val detailOffer = requireNotNull(detailActions.offer(assistant, detailVisit.frame()))
        assertEquals("settings-os-local-ai", detailOffer.layer)
        assertEquals("Back", detailOffer.targets.single().label)
        assertEquals(true, detailActions.perform(assistant, detailVisit.frame(), detailOffer.targets.single().id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.HUB, route)
    }

    @Test
    fun accountUpdatesAndPasswordsParticipateInHubAndDetailScreenActions() = runTest {
        val paritySections = listOf(
            SettingsHubSection.ACCOUNT to "settings-os-account",
            SettingsHubSection.PASSWORDS to "settings-os-passwords",
            SettingsHubSection.UPDATES to "settings-os-updates",
            SettingsHubSection.PROVIDER_KEYS to "settings-os-provider-keys",
        )
        for ((section, expectedLayer) in paritySections) {
            var route = AlphaSettingsRoute.HUB
            val hubVisit = SettingsHubVisit(
                current = { route == AlphaSettingsRoute.HUB },
                navigate = { target ->
                    route = target.route
                    true
                },
            )
            hubVisit.placed(section) { true }
            val assistant = Any()
            val hubActions = ScreenActions<Any, SettingsHubFrame>(SettingsHubFrame::describe)
            val hubOffer = requireNotNull(hubActions.offer(assistant, hubVisit.frame()))
            val rowTarget = hubOffer.targets.single { it.label == section.label }
            assertEquals(true, hubActions.perform(assistant, hubVisit.frame(), rowTarget.id, ScreenInput.Press))
            assertEquals(section.route, route)

            val detailActions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
            val detailVisit = SettingsDetailVisit(section, current = { route == section.route }) {
                route = AlphaSettingsRoute.HUB
                true
            }
            val detailOffer = requireNotNull(detailActions.offer(assistant, detailVisit.frame()))
            assertEquals(expectedLayer, detailOffer.layer)
            assertEquals("Back", detailOffer.targets.single().label)
            assertEquals(true, detailActions.perform(assistant, detailVisit.frame(), detailOffer.targets.single().id, ScreenInput.Press))
            assertEquals(AlphaSettingsRoute.HUB, route)
        }
    }
}
