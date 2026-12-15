package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeipc.AvfTerminalState
import ai.alphacompute.nativeipc.LinuxCliBridgeState
import ai.alphacompute.nativeipc.LocalAiMeteredPrompt
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.LocalAiState
import ai.alphacompute.nativeipc.ProfilePreviewState
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.account.AgentRecoveryStatus
import ai.alphacompute.os.settings.account.SignInAccountInfo
import ai.alphacompute.os.settings.screens.residentAgentSummary
import android.content.Intent
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaSettingsRouteTest {
    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    @Test fun privateCarrierPageIsNeitherAnExternalShortcutNorAScreenAction() {
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsHubActivity.shortcutRoute("carrier", null))
        val hub = SettingsHubVisit(current = { true }, navigate = { null })
        SettingsHubLink.entries.forEach { hub.placed(MountedSettingsHubLink(it)) { true } }
        val visible = requireNotNull(hub.frame()).visibleLinks.map { it.link.label }
        assertTrue(SettingsHubLink.UPDATES.label in visible)
        assertFalse("Carrier & SIM setup" in visible)
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @Test
    fun onlyLeavingAccountClosesSignInAcrossRestoredDestinations() {
        var closed = 0
        val initial = accountRouteObserver { closed++ }
        initial(AlphaSettingsRoute.HUB)
        initial(AlphaSettingsRoute.ACCOUNT)
        val restored = accountRouteObserver { closed++ }
        restored(AlphaSettingsRoute.ACCOUNT)
        restored(AlphaSettingsRoute.ACCOUNT)
        assertEquals(0, closed)
        restored(AlphaSettingsRoute.HUB)
        restored(AlphaSettingsRoute.THEMES)
        assertEquals(1, closed)
    }

    // spec/app/settings/index.md, "Story: Find a setting and come back"
    @Test
    fun themeShortcutsNavigateWithoutOverridingAnExplicitPageOrChoosingForTheOwner() {
        assertEquals(AlphaSettingsRoute.THEMES, AlphaSettingsHubActivity.shortcutRoute(null, "ink-dark"))
        assertEquals(AlphaSettingsRoute.THEMES, AlphaSettingsHubActivity.shortcutRoute(" ", " Crisp-Light "))
        assertEquals(AlphaSettingsRoute.ACCOUNT, AlphaSettingsHubActivity.shortcutRoute("account", "ink-dark"))
        assertEquals(AlphaSettingsRoute.ACCOUNT, AlphaSettingsHubActivity.shortcutRoute("google", null))
        assertNull(AlphaSettingsHubActivity.shortcutRoute(null, "unknown"))
        assertNull(AlphaSettingsHubActivity.shortcutRoute(null, null))
    }

    @Test
    fun onlyFreshLaunchesMayOpenTheRequestedPage() {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertTrue(AlphaSettingsHubActivity.shouldConsumeLaunch(0))
        assertTrue(AlphaSettingsHubActivity.shouldConsumeLaunch(flags))
        assertFalse(AlphaSettingsHubActivity.shouldConsumeLaunch(flags, restored = true))
        assertFalse(AlphaSettingsHubActivity.shouldConsumeLaunch(flags or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
    }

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
        visit.placed(MountedSettingsHubLink(SettingsHubLink.NOTIFICATIONS)) { true }
        visit.placed(MountedSettingsHubLink(SettingsHubLink.THEMES)) { themesVisible }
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
        assertFalse(NativeSettingsScreen.Panel.PHONE_USE.admitsPress("Apply Focus Mode"))
        assertFalse(NativeSettingsScreen.Panel.PHONE_USE.admitsPress("Apply Recording Mode"))
        assertFalse(NativeSettingsScreen.Panel.PHONE_USE.admitsPress("Retry restore"))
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

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun hubRequiresServingSessionEvenAfterAccountVerification() {
        val signedOut = AccountBillingUiState(loaded = true, agentConnected = true)
        val verified = signedOut.copy(
            signIn = SignInAccountInfo(signedIn = true),
            agentRecoveryStatus = AgentRecoveryStatus.VERIFIED,
        )
        assertEquals("Checking account…", residentAgentSummary(true, LocalAiMode.CLOUD, AccountBillingUiState()))
        assertEquals("Sign in under Account for Alpha Cloud", residentAgentSummary(false, LocalAiMode.CLOUD, signedOut))
        assertEquals("Sign in under Account for Alpha Cloud", residentAgentSummary(true, LocalAiMode.CLOUD, signedOut))
        assertEquals("Connected", residentAgentSummary(true, LocalAiMode.CLOUD, verified))
        assertEquals("Waiting for Alpha Core", residentAgentSummary(false, LocalAiMode.CLOUD, verified))
        val retry = verified.copy(agentRecoveryStatus = AgentRecoveryStatus.NEEDS_RETRY)
        assertEquals("Reconnect in Account", residentAgentSummary(false, LocalAiMode.CLOUD, retry))
        assertEquals("Check AI engine & API keys", residentAgentSummary(false, LocalAiMode.OWN_KEY, signedOut))
        assertEquals("Connected", residentAgentSummary(true, LocalAiMode.LOCAL, signedOut))
        assertEquals("Connected", residentAgentSummary(true, LocalAiMode.OWN_KEY, signedOut))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun residentAgentAndLocalAiUseTheirOwnRowsAndConfirmOnlyTheirDrawnDestination() = runTest {
        var route = AlphaSettingsRoute.HUB
        var currentEntry = Any()
        var localAiVisible = false
        val routes = SettingsRouteFrames<Any>()
        val resumed = MutableStateFlow(false)
        val opened = mutableListOf<SettingsHubSection>()
        val visit = SettingsHubVisit(
            current = { route == AlphaSettingsRoute.HUB },
            navigate = { section ->
                opened += section
                route = section.route
                val destination = Any()
                currentEntry = destination
                routes.changed()
                routes.confirm(destination, section, resumed) { currentEntry === destination }
            },
        )
        val firstResident = MountedSettingsHubLink(SettingsHubLink.RESIDENT_AGENT)
        visit.placed(firstResident) { true }
        visit.placed(MountedSettingsHubLink(SettingsHubLink.LOCAL_AI)) { localAiVisible }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsHubFrame>(SettingsHubFrame::describe)
        fun target(label: String) = requireNotNull(actions.offer(assistant, visit.frame())).targets.single { it.label == label }
        suspend fun press(id: String) = actions.perform(assistant, visit.frame(), id, ScreenInput.Press)
        val stale = target("Resident Agent")
        assertEquals(listOf("Resident Agent"), requireNotNull(actions.offer(assistant, visit.frame())).targets.map { it.label })
        val replacement = MountedSettingsHubLink(SettingsHubLink.RESIDENT_AGENT)
        visit.placed(replacement) { true }
        visit.removed(firstResident)
        assertEquals(false, press(stale.id))
        assertTrue(opened.isEmpty())

        val detailActions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val detailVisit = SettingsDetailVisit(SettingsHubSection.LOCAL_AI, current = { route == AlphaSettingsRoute.LOCAL_AI && resumed.value }) {
            route = AlphaSettingsRoute.HUB
            currentEntry = Any()
            routes.changed()
            true
        }
        val residentOpen = async { press(target("Resident Agent").id) }
        runCurrent()
        assertEquals(AlphaSettingsRoute.LOCAL_AI, route)
        assertFalse(residentOpen.isCompleted)
        routes.rendered(Any(), detailVisit::frame)
        resumed.value = true
        runCurrent()
        assertFalse(residentOpen.isCompleted)
        resumed.value = false
        routes.rendered(currentEntry, detailVisit::frame)
        runCurrent()
        assertFalse(residentOpen.isCompleted)
        resumed.value = true
        assertEquals(true, residentOpen.await())

        val detailOffer = requireNotNull(detailActions.offer(assistant, detailVisit.frame()))
        assertEquals("settings-os-local-ai", detailOffer.layer)
        assertEquals("Back", detailOffer.targets.single().label)
        assertEquals(true, detailActions.perform(assistant, detailVisit.frame(), detailOffer.targets.single().id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.HUB, route)

        visit.removed(replacement)
        localAiVisible = true
        assertEquals(listOf("Local AI"), requireNotNull(actions.offer(assistant, visit.frame())).targets.map { it.label })
        resumed.value = false
        val retired = async { press(target("Local AI").id) }
        runCurrent()
        val retiredEntry = currentEntry
        assertFalse(retired.isCompleted)
        routes.changed()
        currentEntry = Any()
        routes.rendered(currentEntry, detailVisit::frame)
        resumed.value = true
        assertNull(retired.await())
        assertFalse(retiredEntry === currentEntry)
        assertEquals(listOf(SettingsHubSection.LOCAL_AI, SettingsHubSection.LOCAL_AI), opened)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun localAiRefreshWaitsForItsOwnStatusOnTheSameVisiblePage() = runTest {
        val label = "Refresh local AI status"
        val ready = LocalAiState(brokerConnected = true, loaded = true, mode = LocalAiMode.CLOUD)
        var started = CompletableDeferred<Unit>()
        var response = CompletableDeferred<LocalAiState?>()
        val refresh = LocalAiRefreshVisit(current = { true }, refresh = {
            started.complete(Unit)
            response
        })
        val page = SettingsDetailVisit(SettingsHubSection.LOCAL_AI, current = { true }, readButtons = refresh::buttons) { true }
        val caller = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        fun offeredLabels() = requireNotNull(actions.offer(caller, page.frame())).targets.map { it.label }
        fun refreshTarget() = requireNotNull(actions.offer(caller, page.frame())).targets.single { it.label == label }

        refresh.placed { true }
        refresh.rendered(ready.copy(brokerConnected = false))
        assertEquals(listOf("Back"), offeredLabels())
        refresh.rendered(ready)
        val scrolledAway = refreshTarget()
        refresh.placed { false }
        assertEquals(false, actions.perform(caller, page.frame(), scrolledAway.id, ScreenInput.Press))
        assertFalse(started.isCompleted)

        refresh.placed { true }
        val active = refreshTarget()
        val press = async { actions.perform(caller, page.frame(), active.id, ScreenInput.Press) }
        started.await()
        refresh.rendered(ready.copy(busy = true))
        assertEquals(listOf("Back"), offeredLabels())
        val updated = ready.copy(mode = LocalAiMode.LOCAL)
        response.complete(updated)
        runCurrent()
        assertFalse(press.isCompleted)
        Snapshot.withMutableSnapshot { refresh.rendered(updated) }
        assertEquals(true, press.await())

        started = CompletableDeferred()
        response = CompletableDeferred()
        val leaving = refreshTarget()
        val retired = async { actions.perform(caller, page.frame(), leaving.id, ScreenInput.Press) }
        started.await()
        refresh.retire()
        response.complete(ready)
        assertNull(retired.await())
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onlyTheDrawnCellularPromptCanBeCanceledAndMustLeaveBeforeConfirmation() = runTest {
        val caller = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        var localAi = LocalAiState()
        val visit = LocalAiMeteredConfirmationVisit({ true }, { localAi }) { prompt ->
            if (localAi.meteredPrompt !== prompt) false else {
                localAi = localAi.copy(meteredPrompt = null)
                true
            }
        }
        val detail = SettingsDetailVisit(SettingsHubSection.LOCAL_AI, current = { !visit.covers() }) { true }
        fun frame() = if (visit.covers()) visit.frame() else detail.frame()
        fun offer() = actions.offer(caller, frame())
        suspend fun cancel(id: String) = actions.perform(caller, frame(), id, ScreenInput.Press)
        fun draw(prompt: LocalAiMeteredPrompt) {
            localAi = localAi.copy(meteredPrompt = prompt)
            visit.drawnPrompt = prompt
            visit.heading = LocalAiMeteredConfirmationVisit.Placement(prompt).apply { visible = { true } }
            visit.card = visit.Card(prompt)
        }

        val first = LocalAiMeteredPrompt("same-model-fixture")
        draw(first)
        assertNull(offer())
        visit.card?.visible = { true }
        val firstOffer = requireNotNull(offer())
        assertEquals(NativeSettingsScreen.LOCAL_AI_METERED_LAYER, firstOffer.layer)
        assertEquals("Cancel", firstOffer.targets.single().label)

        val second = LocalAiMeteredPrompt(first.modelId)
        draw(second)
        visit.card?.visible = { true }
        assertEquals(false, cancel(firstOffer.targets.single().id))
        assertTrue(localAi.meteredPrompt === second)

        val current = requireNotNull(offer()).targets.single()
        val receipt = async { cancel(current.id) }
        runCurrent()
        assertNull(localAi.meteredPrompt)
        assertFalse(receipt.isCompleted)
        assertNull(offer())
        Snapshot.withMutableSnapshot {
            visit.drawnPrompt = null
            visit.heading = null
        }
        runCurrent()
        assertFalse(receipt.isCompleted)
        Snapshot.withMutableSnapshot { visit.card = null }
        assertEquals(true, receipt.await())
        assertEquals(NativeSettingsScreen.LOCAL_AI_LAYER, requireNotNull(offer()).layer)

        draw(LocalAiMeteredPrompt(first.modelId))
        visit.card?.visible = { true }
        val retiring = requireNotNull(offer()).targets.single()
        val lostRoute = async { cancel(retiring.id) }
        runCurrent()
        assertNull(localAi.meteredPrompt)
        assertFalse(lostRoute.isCompleted)
        Snapshot.withMutableSnapshot { visit.retire() }
        assertNull(lostRoute.await())
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun linuxTerminalNavigatesOnlyWhileTheHubRowOrDetailIsOnScreen() = runTest {
        var route = AlphaSettingsRoute.HUB
        var linuxVisible = true
        val hub = SettingsHubVisit(
            current = { route == AlphaSettingsRoute.HUB },
            navigate = { section ->
                route = section.route
                true
            },
        )
        hub.placed(MountedSettingsHubLink(SettingsHubLink.LINUX_TERMINAL)) { linuxVisible }
        val detail = SettingsDetailVisit(SettingsHubSection.LINUX_TERMINAL, current = { route == AlphaSettingsRoute.LINUX_TERMINAL }) {
            route = AlphaSettingsRoute.HUB
            true
        }
        val assistant = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        val scrolledAway = requireNotNull(actions.offer(assistant, hub.frame())).targets.single()
        linuxVisible = false
        assertEquals(false, actions.perform(assistant, hub.frame(), scrolledAway.id, ScreenInput.Press))

        linuxVisible = true
        val visible = requireNotNull(actions.offer(assistant, hub.frame())).targets.single()
        assertEquals("Linux Terminal (AVF)", visible.label)
        assertEquals(true, actions.perform(assistant, hub.frame(), visible.id, ScreenInput.Press))
        val terminal = requireNotNull(actions.offer(assistant, detail.frame()))
        assertEquals("settings-os-linux-terminal", terminal.layer)
        val back = terminal.targets.single()
        assertEquals("Back", back.label)
        assertEquals(true, actions.perform(assistant, detail.frame(), back.id, ScreenInput.Press))
        assertEquals(AlphaSettingsRoute.HUB, route)
        assertEquals(false, actions.perform(assistant, detail.frame(), back.id, ScreenInput.Press))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun linuxTerminalRefreshConfirmsBothOfItsOwnReadsOnTheSameVisibleVisit() = runTest {
        val label = "Refresh status"
        val oldAvf = AvfTerminalState()
        val oldBridge = LinuxCliBridgeState(brokerConnected = true)
        val newAvf = oldAvf.copy(availability = "ready", statusLabel = "Ready")
        val newBridge = oldBridge.copy(running = true)
        var avfRead = CompletableDeferred<AvfTerminalState?>()
        var bridgeRead: CompletableDeferred<LinuxCliBridgeState?>? = CompletableDeferred()
        var starts = 0
        val refresh = LinuxTerminalRefreshVisit(current = { true }, refresh = {
            starts += 1
            LinuxTerminalStatusRead(avfRead, bridgeRead)
        })
        val detail = SettingsDetailVisit(SettingsHubSection.LINUX_TERMINAL, current = { true }, readButtons = refresh::buttons) { true }
        val caller = Any()
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        fun offer() = requireNotNull(actions.offer(caller, detail.frame()))
        fun target() = offer().targets.single { it.label == label }
        suspend fun press(id: String) = actions.perform(caller, detail.frame(), id, ScreenInput.Press)

        refresh.rendered(oldAvf, oldBridge)
        assertEquals(listOf("Back"), offer().targets.map { it.label })
        refresh.placed { true }
        val clipped = target().id
        refresh.placed { false }
        assertEquals(false, press(clipped))
        assertEquals(0, starts)

        refresh.placed { true }
        val reading = async { press(target().id) }
        runCurrent()
        assertEquals(1, starts)
        avfRead.complete(newAvf)
        refresh.rendered(newAvf, oldBridge)
        runCurrent()
        assertFalse(reading.isCompleted)
        requireNotNull(bridgeRead).complete(newBridge)
        runCurrent()
        assertFalse(reading.isCompleted)
        Snapshot.withMutableSnapshot { refresh.rendered(newAvf, newBridge) }
        assertEquals(true, reading.await())

        avfRead = CompletableDeferred()
        bridgeRead = CompletableDeferred()
        val unchanged = async { press(target().id) }
        runCurrent()
        requireNotNull(bridgeRead).complete(newBridge)
        runCurrent()
        assertFalse(unchanged.isCompleted)
        avfRead.complete(newAvf)
        assertEquals(true, unchanged.await())

        avfRead = CompletableDeferred(newAvf)
        bridgeRead = null
        assertNull(press(target().id))
        bridgeRead = CompletableDeferred(value = null)
        assertNull(press(target().id))
        avfRead = CompletableDeferred(value = null)
        bridgeRead = CompletableDeferred(newBridge)
        assertNull(press(target().id))

        avfRead = CompletableDeferred()
        bridgeRead = CompletableDeferred()
        val previousAvf = avfRead
        val previousBridge = requireNotNull(bridgeRead)
        val superseded = async { press(target().id) }
        runCurrent()
        avfRead = CompletableDeferred(newAvf)
        bridgeRead = CompletableDeferred(newBridge)
        refresh.refreshStatus()
        previousAvf.complete(newAvf)
        previousBridge.complete(newBridge)
        assertNull(superseded.await())

        avfRead = CompletableDeferred()
        bridgeRead = CompletableDeferred()
        val retired = async { press(target().id) }
        runCurrent()
        refresh.retire()
        avfRead.complete(newAvf)
        requireNotNull(bridgeRead).complete(newBridge)
        assertNull(retired.await())
        assertEquals(listOf("Back"), offer().targets.map { it.label })
    }

    @Test
    fun accountUpdatesAndPasswordsParticipateInHubAndDetailScreenActions() = runTest {
        val paritySections = listOf(
            SettingsHubLink.ACCOUNT to "settings-os-account",
            SettingsHubLink.PASSWORDS to "settings-os-passwords",
            SettingsHubLink.UPDATES to "settings-os-updates",
            SettingsHubLink.PROVIDER_KEYS to "settings-os-provider-keys",
            SettingsHubLink.DEVICE_PRIVACY to "settings-os-device-privacy",
        )
        for ((link, expectedLayer) in paritySections) {
            val section = link.destination
            var route = AlphaSettingsRoute.HUB
            val hubVisit = SettingsHubVisit(
                current = { route == AlphaSettingsRoute.HUB },
                navigate = { target ->
                    route = target.route
                    true
                },
            )
            hubVisit.placed(MountedSettingsHubLink(link)) { true }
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
