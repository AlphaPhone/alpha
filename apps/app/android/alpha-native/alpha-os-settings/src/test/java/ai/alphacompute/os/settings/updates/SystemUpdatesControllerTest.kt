// spec/app/update/index.md, "Native Settings shows when no compatible Core update is offered"
package ai.alphacompute.os.settings.updates

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.os.settings.SettingsDetailVisit
import ai.alphacompute.os.settings.SettingsHubSection
import ai.alphacompute.os.settings.SettingsScreenFrame
import ai.alphacompute.os.settings.UpdateRefreshVisit
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SystemUpdatesControllerTest {
    private val validSha = "a".repeat(64)
    private val validSigner = "b".repeat(64)
    private val validManifestSha = "c".repeat(64)

    private class FakeUpdatesBridge : SettingsPlatformBridge {
        override var isPlatformConnected: Boolean = true
        override val residentSession = MutableStateFlow<ResidentSession?>(null)
        var diagnosticsJson: String? = null
        var pluginHandler: (String, String, String) -> CorePluginReply = { _, _, _ ->
            CorePluginReply(ok = false, errorCode = "UNIMPLEMENTED")
        }
        val calls = mutableListOf<Triple<String, String, String>>()

        override fun start() {}
        override fun close() {}
        override suspend fun agentRequest(session: ResidentSession, method: String, path: String, bodyJson: String?, timeoutMs: Long) =
            SettingsBrokerReply(status = 404)
        override suspend fun cloudRequest(
            method: String,
            path: String,
            queryJson: String,
            headersJson: String,
            bodyJson: String?,
            expectedCredentialId: String?,
            timeoutMs: Long,
        ) = SettingsBrokerReply(status = 404)
        override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String? = null
        override suspend fun corePluginCall(pluginName: String, method: String, argsJson: String): CorePluginReply {
            calls.add(Triple(pluginName, method, argsJson))
            return pluginHandler(pluginName, method, argsJson)
        }
        override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean = false
        override suspend fun diagnosticsFactsJson(): String? = diagnosticsJson
        override fun openExternalUrl(url: String): Boolean = true
        override fun observePlatformEvents(listener: (String, String) -> Unit): () -> Unit = {}
    }

    private class FakeDeviceAdapter(
        var canOpenSystemUpdate: Boolean = true,
    ) : SystemUpdatesDeviceAdapter {
        var openedSystemUpdateCount = 0

        override fun readLocalBuildInfo() = LocalDeviceBuildInfo(
            settingsVersionName = "1.0.0",
            settingsVersionCode = 100L,
            androidRelease = "16",
            sdkInt = 36,
            securityPatch = "2026-12-05",
            buildDisplay = "ALPHA_NEXT_16",
            deviceModel = "Pixel 10a",
        )

        override fun openRestartSettings(): Boolean {
            openedSystemUpdateCount += 1
            return canOpenSystemUpdate
        }
    }

    @Test
    fun entryThatLostItsVisitBeforeTheRefreshFinishedDoesNotCheck() = runTest {
        val bridge = FakeUpdatesBridge()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = SystemUpdatesController(bridge, FakeDeviceAdapter(), dispatcher)
        var visible = true
        var checkedAfterRefresh = false
        bridge.pluginHandler = { _, method, _ ->
            if (method == "updateState") visible = false
            CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"pending":false,"idle":true}"""))
        }
        val observing = backgroundScope.launch(dispatcher) {
            controller.observeWhileVisible {
                checkedAfterRefresh = !visible
                visible
            }
        }
        runCurrent()
        observing.cancelAndJoin()
        assertTrue(checkedAfterRefresh)
        assertFalse(bridge.calls.any { it.second == "checkForUpdate" })
        controller.close()
    }

    @Test
    fun requestedEntryChecksTheChannelOnceAfterRefreshButNeverInstalls() = runTest {
        val bridge = FakeUpdatesBridge()
        val adapter = FakeDeviceAdapter()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = SystemUpdatesController(bridge, adapter, dispatcher)
        var pending = false
        var online = true
        bridge.pluginHandler = { plugin, method, _ ->
            assertEquals("AlphaDevice", plugin)
            when (method) {
                "updateState" -> if (online) CorePluginReply(ok = true,
                    result = SettingsJson.parseObject("""{"pending":$pending,"idle":true}"""))
                    else CorePluginReply(ok = false, disconnected = true)
                "diagnosticsFacts", "settingsFacts" -> CorePluginReply(ok = true, result = SettingsJson.parseObject("{}"))
                "checkForUpdate" -> CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"status":"no-compatible-offer"}"""))
                else -> error("Unexpected call $method")
            }
        }
        fun checks() = bridge.calls.count { it.second == "checkForUpdate" }
        suspend fun visit(asked: Boolean) {
            var consumed = 0
            val observer = backgroundScope.launch(dispatcher) {
                controller.observeWhileVisible {
                    consumed++
                    asked
                }
            }
            runCurrent()
            observer.cancelAndJoin()
            assertEquals(1, consumed)
        }
        try {
            controller.start()
            visit(true)
            assertEquals(1, checks())
            assertEquals(UpdateCheckStatus.NO_OFFER_FOR_VARIANT, controller.state.value.checkStatus)
            assertNull(controller.state.value.installationSummary)
            assertEquals("Version unavailable", controller.state.value.effectiveVersionLabel)
            visit(false)
            assertEquals(1, checks())
            visit(true)
            assertEquals(2, checks())
            pending = true
            visit(true)
            assertEquals(2, checks())
            pending = false
            visit(true)
            assertEquals(3, checks())
            online = false
            visit(true)
            assertEquals(3, checks())
            assertEquals(0, adapter.openedSystemUpdateCount)
        } finally {
            controller.close()
        }
    }

    // spec/app/settings/android.md, "Story: Change what only Android can change"
    @Test
    fun ordinaryUpdaterNeverTreatsTheGenericSettingsFallbackAsAnUpdatePage() = runTest {
        val bridge = FakeUpdatesBridge()
        val adapter = FakeDeviceAdapter()
        val controller = SystemUpdatesController(bridge, adapter, StandardTestDispatcher(testScheduler))
        fun reply(body: String) = CorePluginReply(ok = true, result = SettingsJson.parseObject(body))
        val ready = reply("""{"systemUpdaterAvailable":true,"fieldUpdaterEligible":false}""")
        val opened = reply("""{"status":"opened","page":"system-update","specific":true}""")
        var facts = ready
        var handoff = opened
        var foreground = true
        var leaveDuringRead = false
        bridge.pluginHandler = { plugin, method, options ->
            assertEquals("AlphaDevice", plugin)
            when (method) {
                "updateState" -> reply("""{"pending":false,"idle":true}""")
                "settingsFacts" -> facts.also { if (leaveDuringRead) foreground = false }
                "openSettings" -> {
                    assertEquals("system-update", SettingsJson.parseObject(options)?.str("page"))
                    handoff
                }
                else -> reply("{}")
            }
        }
        fun tap(shown: SystemUpdatesUiState = controller.state.value) = controller.openAndroidSystemUpdate(shown) { foreground }
        fun opens() = bridge.calls.count { it.second == "openSettings" }
        assertFalse(controller.state.value.showAndroidUpdater)
        tap()
        assertTrue(bridge.calls.isEmpty())
        controller.refresh()
        advanceUntilIdle()
        val earlier = controller.state.value
        assertTrue(earlier.showAndroidUpdater)
        controller.refresh()
        advanceUntilIdle()
        tap(earlier)
        advanceUntilIdle()
        assertEquals(0, opens())
        tap()
        bridge.residentSession.value = requireNotNull(ResidentSession.read(
            """{"state":"running","ownerScope":"${"e".repeat(64)}","epoch":1}""",
        ))
        advanceUntilIdle()
        assertEquals(0, opens())
        leaveDuringRead = true
        tap()
        advanceUntilIdle()
        assertEquals(0, opens())
        leaveDuringRead = false
        foreground = true
        tap()
        tap()
        advanceUntilIdle()
        assertEquals(1, opens())
        assertNotNull(controller.state.value.statusMessage)
        assertNull(controller.state.value.errorMessage)
        for (refused in listOf(
            CorePluginReply(ok = false, errorCode = "UNAVAILABLE"),
            reply("""{"status":"opened","page":"system-update","specific":false}"""),
            reply("""{"status":"opened","page":"system","specific":true}"""),
            reply("""{"status":"opened","page":"system-update"}"""),
            reply("""{"status":"opened","page":"system-update","specific":"true"}"""),
            reply("""{"status":"failed","page":"system-update","specific":true}"""),
            opened.copy(disconnected = true),
            opened.copy(ok = false),
            reply("{}"),
        )) {
            controller.refresh()
            advanceUntilIdle()
            handoff = refused
            val before = opens()
            tap()
            advanceUntilIdle()
            assertEquals(before + 1, opens())
            assertEquals(0, adapter.openedSystemUpdateCount)
            assertNull(controller.state.value.statusMessage)
            assertNotNull(controller.state.value.errorMessage)
        }
        handoff = opened
        val before = opens()
        controller.refresh()
        advanceUntilIdle()
        facts = reply("""{"systemUpdaterAvailable":true,"fieldUpdaterEligible":true}""")
        tap()
        advanceUntilIdle()
        assertEquals(before, opens())
        assertFalse(controller.state.value.showAndroidUpdater)
        for (unavailable in listOf(
            reply("""{"systemUpdaterAvailable":false,"fieldUpdaterEligible":false}"""),
            reply("""{"systemUpdaterAvailable":true,"fieldUpdaterEligible":true}"""),
            reply("""{"systemUpdaterAvailable":"true"}"""),
            reply("""{"systemUpdaterAvailable":true,"fieldUpdaterEligible":"false"}"""),
            ready.copy(ok = false),
            ready.copy(disconnected = true),
            reply("{}"),
        )) {
            facts = unavailable
            controller.refresh()
            advanceUntilIdle()
            assertFalse(controller.state.value.showAndroidUpdater)
            tap()
            advanceUntilIdle()
            assertEquals(before, opens())
        }
        facts = ready
        controller.refresh()
        advanceUntilIdle()
        bridge.isPlatformConnected = false
        tap()
        advanceUntilIdle()
        assertFalse(controller.state.value.showAndroidUpdater)
        assertEquals(before, opens())
        assertEquals(0, adapter.openedSystemUpdateCount)
        controller.close()
    }

    @Test
    fun manifestParserValidatesTheSelectedCoreOfferAndItsChannelDigest() {
        fun parse(json: String, channelDigest: String? = validManifestSha) =
            UpdateManifestParser.parseCoreOffer(requireNotNull(SettingsJson.parseObject(json)), channelDigest)
        val row = """{"schema":"alpha-update/v1","versionCode":225,"versionName":"1.3.0","notes":"Security and OLED updates","variant":"core","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/alpha-225.apk","sha256":"$validSha","sizeBytes":52428800}"""
        assertNull(parse(row.replace("\"core\"", "\"launcher\"")))
        assertNull(parse(row, null))
        val offer = parse(row)
        assertNotNull(offer)
        assertEquals(225L, offer?.versionCode)
        assertEquals("1.3.0", offer?.versionName)
        assertEquals("50.0 MB", offer?.formattedSize)
        assertEquals(validManifestSha, offer?.manifestSha256)

        val insecureHttp = """
            {"schema":"alpha-update/v1","versionCode":300,"variant":"core","signerSha256":"$validSigner","apkUrl":"http://updates.alphaphone.dev/a.apk","sha256":"$validSha","sizeBytes":1000}
        """.trimIndent()
        assertNull(parse(insecureHttp))

        val credentialUrl = """
            {"schema":"alpha-update/v1","versionCode":300,"variant":"core","signerSha256":"$validSigner","apkUrl":"https://user:pass@updates.alphaphone.dev/a.apk","sha256":"$validSha","sizeBytes":1000}
        """.trimIndent()
        assertNull(parse(credentialUrl))

        val badDigest = """
            {"schema":"alpha-update/v1","versionCode":300,"variant":"core","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/a.apk","sha256":"not-hex","sizeBytes":1000}
        """.trimIndent()
        assertNull(parse(badDigest))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun cancelledAndFailedRefreshReleaseTheButtonWithoutConfirmingOrReplayingAnAction() = runTest {
        val bridge = FakeUpdatesBridge()
        val controller = SystemUpdatesController(bridge, FakeDeviceAdapter(), StandardTestDispatcher(testScheduler))
        val cancelled = requireNotNull(controller.refresh())
        assertTrue(controller.state.value.loading)
        assertNull(controller.refresh())
        controller.checkForUpdates()
        cancelled.cancelAndJoin()
        assertFalse(controller.state.value.busy)
        assertTrue(bridge.calls.isEmpty())
        val owner = Any()
        val visit = UpdateRefreshVisit({ owner }, { controller.state.value }, controller::refresh)
        visit.placed { true }
        visit.rendered(controller.state.value)
        bridge.pluginHandler = { _, _, _ -> error("Unavailable") }
        assertNull(visit.buttons().single().press())
        assertFalse(controller.state.value.busy)
        assertFalse(controller.state.value.brokerConnected)
        assertNotNull(controller.state.value.errorMessage)

        val pending = CompletableDeferred<SystemUpdatesUiState?>()
        val retired = UpdateRefreshVisit({ owner }, { controller.state.value }, { pending })
        retired.placed { true }
        retired.rendered(controller.state.value)
        val press = async(start = CoroutineStart.UNDISPATCHED) { retired.buttons().single().press() }
        pending.cancel()
        assertNull(press.await())

        bridge.pluginHandler = { _, method, _ ->
            val result = if (method == "updateState") """{"pending":false}""" else "{}"
            CorePluginReply(ok = true, result = SettingsJson.parseObject(result))
        }
        assertNotNull(requireNotNull(controller.refresh()).await())
        assertNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.brokerConnected)
        assertTrue(bridge.calls.none { it.second == "checkForUpdate" || it.second == "installUpdate" })
        controller.close()
        assertNull(controller.refresh())
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun checkInstallPermissionAndRebootFlowTalkToCoreUpdateCoordinator() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val releaseManifest = """{"schema":"alpha-update/v1","versionCode":240,"versionName":"1.4.0","notes":"Faster local inference","variant":"core","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/alpha-240.apk","sha256":"$validSha","sizeBytes":62914560}"""
        val launcherOffer = releaseManifest.replace("core", "launcher").replace("240", "999")
        val mixedManifest = """{"schema":"alpha-update/index-v1","releases":[$launcherOffer,$releaseManifest]}"""
        var compatible = false
        fun installStatus(status: String) = CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"status":"$status"}"""))
        var installReply = installStatus("permission-required")
        var updateState = """{"bridgeId":"headless","pending":false,"idle":true,"outcome":"installed"}"""

        val bridge = FakeUpdatesBridge().apply {
            pluginHandler = { plugin, method, _ ->
                if (plugin != "AlphaDevice") {
                    CorePluginReply(ok = false)
                } else {
                    when (method) {
                        "diagnosticsFacts" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject(
                                """{"appVersion":"1.3.0","versionCode":220,"variant":"core","buildType":"release","androidRelease":"16","sdkInt":36,"securityPatch":"2026-12-05"}""",
                            ),
                        )
                        "settingsFacts" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject(
                                """{"androidRelease":"16","systemUpdaterAvailable":true,"bootCount":14}""",
                            ),
                        )
                        "updateState" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject(updateState),
                        )
                        "checkForUpdate" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject(
                                SettingsJson.obj(
                                    "selectedOffer" to releaseManifest.takeIf { compatible },
                                    "manifest" to SettingsJson.quote(mixedManifest),
                                    "manifestSha256" to SettingsJson.quote(validManifestSha),
                                ),
                            ),
                        )
                        "installUpdate" -> installReply
                        "openUpdatePermissionSettings" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject("""{"status":"opened"}"""),
                        )
                        "openSettings" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject("""{"status":"opened","page":"system-update","specific":true}"""),
                        )
                        else -> CorePluginReply(ok = false)
                    }
                }
            }
        }
        val adapter = FakeDeviceAdapter()
        val controller = SystemUpdatesController(bridge, adapter, dispatcher) { 1_700_000_000_000L }

        controller.refresh()
        advanceUntilIdle()
        assertEquals("1.3.0", controller.state.value.coreDiagnostics.appVersion)
        assertEquals(220L, controller.state.value.installedCoreVersionCode)
        assertFalse(controller.state.value.rebootRecommended)
        assertEquals("Installed", controller.state.value.installationSummary)
        updateState = """{"pending":false,"outcome":"reboot-required"}"""
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.rebootRecommended)

        val assistant = Any()
        var foreground = Any()
        val refresh = UpdateRefreshVisit({ foreground }, { controller.state.value }, controller::refresh)
        val detail = SettingsDetailVisit(SettingsHubSection.UPDATES, { !refresh.covered() }, readButtons = refresh::buttons) { true }
        val actions = ScreenActions<Any, SettingsScreenFrame>(SettingsScreenFrame::describe)
        fun draw() = Snapshot.withMutableSnapshot { refresh.rendered(controller.state.value) }
        fun offer() = requireNotNull(actions.offer(assistant, detail.frame()))
        fun target() = offer().targets.single { it.label == "Refresh update status" }
        suspend fun press(id: String) = actions.perform(assistant, detail.frame(), id, ScreenInput.Press)
        fun read() = async(start = CoroutineStart.UNDISPATCHED) { press(target().id) }

        draw()
        assertEquals(listOf("Back"), offer().targets.map { it.label })
        refresh.placed { true }
        val clipped = target().id
        refresh.placed { false }
        assertEquals(false, press(clipped))
        refresh.placed { true }
        val unchanged = read()
        assertEquals(listOf("Back"), offer().targets.map { it.label })
        runCurrent()
        assertFalse(unchanged.isCompleted)
        draw()
        assertEquals(true, unchanged.await())

        val superseded = read()
        runCurrent()
        controller.refresh()
        runCurrent()
        draw()
        assertNull(superseded.await())

        val covered = read()
        controller.requestRebootConfirmation()
        assertNull(actions.offer(assistant, detail.frame()))
        runCurrent()
        draw()
        assertNull(covered.await())
        controller.dismissRebootConfirmation()
        assertNull(actions.offer(assistant, detail.frame()))
        draw()
        val previous = read()
        foreground = Any()
        runCurrent()
        draw()
        assertNull(previous.await())

        val lastStatus = updateState
        updateState = "{}"
        assertNull(read().await())
        draw()
        assertFalse(controller.state.value.brokerConnected)
        updateState = lastStatus
        val retired = read()
        refresh.retire()
        runCurrent()
        assertNull(retired.await())
        assertEquals(listOf("Back"), offer().targets.map { it.label })
        assertTrue(bridge.calls.all { it.second in setOf("diagnosticsFacts", "settingsFacts", "updateState") })
        assertEquals(0, adapter.openedSystemUpdateCount)

        controller.checkForUpdates()
        advanceUntilIdle()
        assertEquals(UpdateCheckStatus.NO_OFFER_FOR_VARIANT, controller.state.value.checkStatus)
        assertNull(controller.state.value.availableOffer)
        controller.installAvailableUpdate()
        advanceUntilIdle()
        assertFalse(bridge.calls.any { it.second == "installUpdate" })
        compatible = true
        controller.checkForUpdates()
        advanceUntilIdle()
        assertEquals(UpdateCheckStatus.UPDATE_AVAILABLE, controller.state.value.checkStatus)
        assertEquals(240L, controller.state.value.availableOffer?.versionCode)

        controller.installAvailableUpdate()
        advanceUntilIdle()
        assertTrue(controller.state.value.installPermissionRequired)

        controller.openInstallPermissionSettings()
        advanceUntilIdle()
        assertFalse(controller.state.value.installPermissionRequired)

        installReply = installStatus("unsupported")
        controller.installAvailableUpdate()
        advanceUntilIdle()
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("does not support"))
        assertNull(controller.state.value.statusMessage)

        installReply = installStatus("in-progress")
        updateState = """{"pending":true,"phase":"downloading"}"""
        controller.installAvailableUpdate()
        runCurrent()
        assertEquals("downloading", controller.state.value.coordinatorState.phase)
        assertNull(controller.state.value.errorMessage)
        updateState = """{"pending":false,"idle":true}"""
        controller.refresh()
        runCurrent()

        val observing = backgroundScope.launch(dispatcher) { controller.observeWhileVisible() }
        runCurrent()
        updateState = "{}"
        for (rejection in listOf(
            CorePluginReply(ok = false, errorCode = "DISCONNECTED", disconnected = true),
            CorePluginReply(ok = false, errorCode = "UNAUTHORIZED"),
        )) {
            installReply = rejection
            val attempts = bridge.calls.count { it.second == "installUpdate" }
            controller.installAvailableUpdate()
            runCurrent()
            assertFalse(controller.state.value.busy)
            assertNotNull(controller.state.value.errorMessage)
            assertFalse(controller.state.value.brokerConnected)
            assertEquals(UpdateCheckStatus.FAILED, controller.state.value.checkStatus)
            assertNull(controller.state.value.availableOffer)
            controller.installAvailableUpdate()
            runCurrent()
            assertEquals(attempts + 1, bridge.calls.count { it.second == "installUpdate" })
            val checks = bridge.calls.count { it.second == "checkForUpdate" }
            controller.checkForUpdates()
            runCurrent()
            assertEquals(checks, bridge.calls.count { it.second == "checkForUpdate" })
            updateState = """{"pending":false,"idle":true}"""
            controller.refresh()
            runCurrent()
            controller.checkForUpdates()
            runCurrent()
            assertEquals(240L, controller.state.value.availableOffer?.versionCode)
            updateState = "{}"
        }
        for (missingAck in listOf(
            CorePluginReply(ok = false, errorCode = "TIMEOUT"),
            CorePluginReply(ok = false, errorCode = "BROKER_ERROR"),
            CorePluginReply(ok = true, result = SettingsJson.parseObject("{}")),
        )) {
            installReply = missingAck
            updateState = "{}"
            val before = bridge.calls.count { it.second == "installUpdate" }
            controller.installAvailableUpdate()
            runCurrent()
            assertTrue(controller.state.value.busy)
            controller.installAvailableUpdate()
            runCurrent()
            updateState = """{"pending":true,"phase":"downloading"}"""
            advanceTimeBy(1_000)
            runCurrent()
            assertTrue(controller.state.value.coordinatorState.pending)
            controller.installAvailableUpdate()
            runCurrent()
            updateState = """{"pending":false,"idle":true}"""
            advanceTimeBy(1_000)
            runCurrent()
            assertFalse(controller.state.value.busy)
            assertEquals(before + 1, bridge.calls.count { it.second == "installUpdate" })
        }
        installReply = installStatus("started")
        updateState = "{}"
        controller.installAvailableUpdate()
        assertNull(controller.refresh())
        runCurrent()
        assertTrue(controller.state.value.installing)
        assertFalse(controller.state.value.brokerConnected)
        val starts = bridge.calls.count { it.second == "installUpdate" }
        controller.installAvailableUpdate()
        runCurrent()
        assertEquals(starts, bridge.calls.count { it.second == "installUpdate" })
        updateState = """{"pending":true,"phase":"downloading"}"""
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(controller.state.value.installing)
        assertEquals("downloading", controller.state.value.coordinatorState.phase)
        updateState = """{"pending":"false"}"""
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(controller.state.value.busy)
        assertFalse(controller.state.value.brokerConnected)
        assertNotNull(controller.state.value.errorMessage)
        assertEquals("downloading", controller.state.value.coordinatorState.phase)
        assertNull(controller.state.value.confirmationId)
        val launches = mutableListOf<String>()
        controller.continueInAndroid("old") { launches.add(it) }
        updateState = """{"pending":true,"phase":"paused","activationId":"session-b","canContinue":true}"""
        advanceTimeBy(999)
        runCurrent()
        assertNull(controller.state.value.confirmationId)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("session-b", controller.state.value.confirmationId)
        assertNull(controller.state.value.errorMessage)
        controller.refresh()
        assertNull(controller.state.value.confirmationId)
        controller.continueInAndroid("session-b") { launches.add(it) }
        runCurrent()
        assertEquals("session-b", controller.state.value.confirmationId)
        assertFalse(controller.state.value.rebootRecommended)
        assertTrue(launches.isEmpty())
        controller.continueInAndroid("old") { launches.add(it) }
        controller.continueInAndroid("session-b") { launches.add(it) }
        controller.continueInAndroid("session-b") { launches.add(it) }
        assertEquals(listOf("session-b"), launches)
        assertNull(controller.state.value.confirmationId)
        controller.confirmationReturned(false)
        assertEquals("session-b", controller.state.value.confirmationId)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("unavailable"))

        observing.cancelAndJoin()
        val reads = bridge.calls.count { it.second == "updateState" }
        updateState = """{"pending":false,"installFailure":{"status":"offer-withdrawn","versionCode":240,"sha256":"${"d".repeat(64)}"}}"""
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(reads, bridge.calls.count { it.second == "updateState" })
        val restored = backgroundScope.launch(dispatcher) { controller.observeWhileVisible() }
        runCurrent()
        assertEquals(240L, controller.state.value.availableOffer?.versionCode)
        assertNull(controller.state.value.confirmationId)
        controller.continueInAndroid("session-b") { launches.add(it) }
        assertEquals(listOf("session-b"), launches)
        restored.cancelAndJoin()

        for (code in listOf("permission-required", "failed", "offer-withdrawn")) {
            updateState = """{"pending":true,"phase":"downloading"}"""
            controller.installAvailableUpdate()
            runCurrent()
            updateState = """{"pending":false,"installFailure":{"status":"$code","versionCode":240,"sha256":"$validSha"}}"""
            val visible = backgroundScope.launch(dispatcher) { controller.observeWhileVisible() }
            runCurrent()
            when (code) {
                "permission-required" -> assertTrue(controller.state.value.installPermissionRequired)
                "failed" -> assertTrue(controller.state.value.errorMessage.orEmpty().contains("240 failed"))
                else -> {
                    assertNull(controller.state.value.availableOffer)
                    assertEquals(UpdateCheckStatus.WITHDRAWN, controller.state.value.checkStatus)
                }
            }
            visible.cancelAndJoin()
        }
        val reopenedController = SystemUpdatesController(bridge, adapter, dispatcher)
        reopenedController.refresh()
        runCurrent()
        assertEquals(UpdateCheckStatus.WITHDRAWN, reopenedController.state.value.checkStatus)
        assertTrue(reopenedController.state.value.statusMessage.orEmpty().contains("240"))
        reopenedController.close()

        controller.openAndroidSystemUpdate(controller.state.value) { true }
        advanceUntilIdle()
        assertTrue(bridge.calls.any { it.second == "openSettings" && it.third.contains("system-update") })

        val opensBefore = adapter.openedSystemUpdateCount
        controller.requestRebootConfirmation()
        assertTrue(controller.state.value.rebootDialogVisible)
        controller.confirmReboot()
        assertFalse(controller.state.value.rebootDialogVisible)
        assertEquals(opensBefore + 1, adapter.openedSystemUpdateCount)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Opened Android settings"))
        controller.confirmReboot()
        assertEquals(opensBefore + 1, adapter.openedSystemUpdateCount)
        adapter.canOpenSystemUpdate = false
        controller.requestRebootConfirmation()
        controller.confirmReboot()
        assertEquals(opensBefore + 2, adapter.openedSystemUpdateCount)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Power + Volume Up"))
        controller.close()
    }

    @Test
    fun currentAndAvailableResultsRequireLiveCoreStatusAndAnInstalledBuild() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sameBuildManifest = """{"schema":"alpha-update/v1","versionCode":220,"versionName":"1.3.0","variant":"core","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/alpha-220.apk","sha256":"$validSha","sizeBytes":62914560}"""
        var online = true
        var version = 220L
        var pending = false
        var outcome = ""
        var failAfterCheck = false
        var checkUnavailable = false
        val bridge = FakeUpdatesBridge().apply {
            pluginHandler = { _, method, _ ->
                when (method) {
                    "diagnosticsFacts" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject("""{"appVersion":"1.3.0","versionCode":$version,"variant":"core","buildType":"release"}"""),
                    )
                    "updateState" -> if (online) CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject("""{"pending":$pending,"idle":${!pending},"outcome":"$outcome"}"""),
                    ) else CorePluginReply(ok = false, disconnected = true)
                    "settingsFacts" -> CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"systemUpdaterAvailable":true,"fieldUpdaterEligible":false}"""))
                    "openSettings" -> CorePluginReply(ok = false, disconnected = true)
                    "checkForUpdate" -> if (checkUnavailable) error("Channel unavailable") else CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject(
                            SettingsJson.obj(
                                "selectedOffer" to sameBuildManifest,
                                "manifestSha256" to SettingsJson.quote(validManifestSha),
                            ),
                        ),
                    ).also { if (failAfterCheck) online = false }
                    else -> CorePluginReply(ok = true, result = SettingsJson.parseObject("{}"))
                }
            }
        }
        val controller = SystemUpdatesController(bridge, FakeDeviceAdapter(), dispatcher)
        controller.refresh()
        advanceUntilIdle()
        controller.checkForUpdates()
        advanceUntilIdle()

        assertEquals(UpdateCheckStatus.UP_TO_DATE, controller.state.value.checkStatus)
        assertNull(controller.state.value.availableOffer)
        assertEquals("1.3.0 (220)", controller.state.value.effectiveVersionLabel)

        suspend fun requestedVisit(expected: UpdateCheckStatus) {
            val observer = backgroundScope.launch(dispatcher) { controller.observeWhileVisible { true } }
            runCurrent()
            observer.cancelAndJoin()
            assertEquals(expected, controller.state.value.checkStatus)
            assertFalse(controller.state.value.busy)
            if (expected == UpdateCheckStatus.FAILED) {
                assertNull(controller.state.value.availableOffer)
                assertNull(controller.state.value.statusMessage)
                assertNotNull(controller.state.value.errorMessage)
                assertEquals("Check", controller.state.value.hubStatusPill)
                controller.installAvailableUpdate()
                runCurrent()
                assertFalse(bridge.calls.any { it.second == "installUpdate" })
            }
        }

        online = false
        requestedVisit(UpdateCheckStatus.FAILED)
        assertEquals(1, bridge.calls.count { it.second == "checkForUpdate" })
        online = true
        version = 0L
        requestedVisit(UpdateCheckStatus.FAILED)
        version = 219L
        requestedVisit(UpdateCheckStatus.UPDATE_AVAILABLE)
        assertEquals(220L, controller.state.value.availableOffer?.versionCode)
        pending = true
        controller.refresh()
        runCurrent()
        pending = false
        outcome = "installed"
        controller.refresh()
        runCurrent()
        assertNull(controller.state.value.availableOffer)
        controller.installAvailableUpdate()
        runCurrent()
        assertFalse(bridge.calls.any { it.second == "installUpdate" })
        outcome = ""
        requestedVisit(UpdateCheckStatus.UPDATE_AVAILABLE)
        pending = true
        version = 220L
        controller.refresh()
        runCurrent()
        assertTrue(controller.state.value.coordinatorState.pending)
        assertNull(controller.state.value.availableOffer)
        pending = false
        controller.refresh()
        runCurrent()
        assertNull(controller.state.value.availableOffer)
        assertEquals(UpdateCheckStatus.NEVER_CHECKED, controller.state.value.checkStatus)
        version = 219L
        requestedVisit(UpdateCheckStatus.UPDATE_AVAILABLE)
        controller.openAndroidSystemUpdate(controller.state.value) { true }
        runCurrent()
        assertFalse(controller.state.value.brokerConnected)
        assertNull(controller.state.value.availableOffer)
        assertEquals(UpdateCheckStatus.FAILED, controller.state.value.checkStatus)
        requestedVisit(UpdateCheckStatus.UPDATE_AVAILABLE)
        online = false
        requestedVisit(UpdateCheckStatus.FAILED)
        online = true
        version = 220L
        failAfterCheck = true
        requestedVisit(UpdateCheckStatus.FAILED)
        assertFalse(controller.state.value.brokerConnected)
        failAfterCheck = false
        online = true
        checkUnavailable = true
        requestedVisit(UpdateCheckStatus.FAILED)
        checkUnavailable = false
        requestedVisit(UpdateCheckStatus.UP_TO_DATE)
        controller.close()
    }
}
