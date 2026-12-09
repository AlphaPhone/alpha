package ai.alphacompute.os.settings.updates

import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        override var isAgentConnected: Boolean = false
        var diagnosticsJson: String? = null
        var pluginHandler: (String, String, String) -> CorePluginReply = { _, _, _ ->
            CorePluginReply(ok = false, errorCode = "UNIMPLEMENTED")
        }
        val calls = mutableListOf<Triple<String, String, String>>()

        override fun start() {}
        override fun close() {}
        override suspend fun agentRequest(method: String, path: String, bodyJson: String?, timeoutMs: Long) =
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
        override suspend fun signInCall(method: String, argsJson: String): String? = null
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
        var rebootOutcome: RebootOutcome = RebootOutcome.OPENED_SYSTEM_UPDATE,
    ) : SystemUpdatesDeviceAdapter {
        var openedSystemUpdateCount = 0
        var rebootReasons = mutableListOf<String>()

        override fun readLocalBuildInfo() = LocalDeviceBuildInfo(
            settingsVersionName = "1.0.0",
            settingsVersionCode = 100L,
            androidRelease = "16",
            sdkInt = 36,
            securityPatch = "2026-12-05",
            buildDisplay = "ALPHA_NEXT_16",
            deviceModel = "Pixel 10a",
        )

        override fun openAndroidSystemUpdateSettings(): Boolean {
            openedSystemUpdateCount += 1
            return true
        }

        override fun performReboot(reason: String): RebootOutcome {
            rebootReasons.add(reason)
            return rebootOutcome
        }
    }

    @Test
    fun manifestParserValidatesHttpsDigestsAndSelectsHighestLauncherVersion() {
        val indexManifest = """
            {
              "schema": "alpha-update/index-v1",
              "releases": [
                {
                  "schema": "alpha-update/v1",
                  "versionCode": 210,
                  "versionName": "1.2.0",
                  "notes": "Older release",
                  "variant": "launcher",
                  "signerSha256": "$validSigner",
                  "apkUrl": "https://updates.alphaphone.dev/alpha-210.apk",
                  "sha256": "$validSha",
                  "sizeBytes": 41943040
                },
                {
                  "schema": "alpha-update/v1",
                  "versionCode": 225,
                  "versionName": "1.3.0",
                  "notes": "Security and OLED updates",
                  "variant": "launcher",
                  "signerSha256": "$validSigner",
                  "apkUrl": "https://updates.alphaphone.dev/alpha-225.apk",
                  "sha256": "$validSha",
                  "sizeBytes": 52428800
                }
              ]
            }
        """.trimIndent()

        val offer = UpdateManifestParser.parseBestOffer(indexManifest, validManifestSha, "launcher")
        assertNotNull(offer)
        assertNull(UpdateManifestParser.parseBestOffer(indexManifest, validManifestSha, "core"))
        assertEquals(225L, offer?.versionCode)
        assertEquals("1.3.0", offer?.versionName)
        assertEquals("50.0 MB", offer?.formattedSize)
        assertEquals(validManifestSha, offer?.manifestSha256)

        val insecureHttp = """
            {"schema":"alpha-update/v1","versionCode":300,"variant":"launcher","signerSha256":"$validSigner","apkUrl":"http://updates.alphaphone.dev/a.apk","sha256":"$validSha","sizeBytes":1000}
        """.trimIndent()
        assertNull(UpdateManifestParser.parseBestOffer(insecureHttp, validManifestSha, "launcher"))

        val credentialUrl = """
            {"schema":"alpha-update/v1","versionCode":300,"variant":"launcher","signerSha256":"$validSigner","apkUrl":"https://user:pass@updates.alphaphone.dev/a.apk","sha256":"$validSha","sizeBytes":1000}
        """.trimIndent()
        assertNull(UpdateManifestParser.parseBestOffer(credentialUrl, validManifestSha, "launcher"))

        val badDigest = """
            {"schema":"alpha-update/v1","versionCode":300,"variant":"launcher","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/a.apk","sha256":"not-hex","sizeBytes":1000}
        """.trimIndent()
        assertNull(UpdateManifestParser.parseBestOffer(badDigest, validManifestSha, "launcher"))
    }

    @Test
    fun checkInstallPermissionAndRebootFlowTalkToCoreUpdateCoordinator() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var releaseManifest = """{"schema":"alpha-update/v1","versionCode":240,"versionName":"1.4.0","notes":"Faster local inference","variant":"launcher","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/alpha-240.apk","sha256":"$validSha","sizeBytes":62914560}"""
        var installResponse = """{"status":"permission-required"}"""
        var updateStateResponse = """{"bridgeId":"headless","pending":false,"idle":true,"outcome":"installed"}"""
        val queuedUpdateStates = ArrayDeque<String>()
        var continueReply = CorePluginReply(ok = true, result = SettingsJson.parseObject("""{"status":"opened"}"""))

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
                            result = SettingsJson.parseObject(queuedUpdateStates.removeFirstOrNull() ?: updateStateResponse),
                        )
                        "continueUpdate" -> continueReply
                        "checkForUpdate" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject(
                                SettingsJson.obj(
                                    "manifest" to SettingsJson.quote(releaseManifest),
                                    "manifestSha256" to SettingsJson.quote(validManifestSha),
                                ),
                            ),
                        )
                        "installUpdate" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject(installResponse),
                        )
                        "openUpdatePermissionSettings" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject("""{"status":"opened"}"""),
                        )
                        "openSettings" -> CorePluginReply(
                            ok = true,
                            result = SettingsJson.parseObject("""{"status":"opened","page":"system-update"}"""),
                        )
                        else -> CorePluginReply(ok = false)
                    }
                }
            }
        }
        val adapter = FakeDeviceAdapter(RebootOutcome.REBOOT_INITIATED)
        val controller = SystemUpdatesController(bridge, adapter, dispatcher) { 1_700_000_000_000L }

        controller.refresh()
        advanceUntilIdle()
        assertEquals("1.3.0", controller.state.value.coreDiagnostics.appVersion)
        assertEquals(220L, controller.state.value.installedCoreVersionCode)
        assertTrue(controller.state.value.rebootRecommended)

        controller.checkForUpdates()
        advanceUntilIdle()
        assertEquals(UpdateCheckStatus.NO_OFFER_FOR_VARIANT, controller.state.value.checkStatus)
        assertNull(controller.state.value.availableOffer)

        releaseManifest = releaseManifest.replace("\"variant\":\"launcher\"", "\"variant\":\"core\"")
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

        installResponse = """{"status":"in-progress"}"""
        controller.installAvailableUpdate()
        advanceUntilIdle()
        assertEquals("Alpha Core is already installing an update.", controller.state.value.statusMessage)
        assertNull(controller.state.value.errorMessage)

        installResponse = """{"status":"started"}"""
        queuedUpdateStates.addAll(
            listOf(
                """{"bridgeId":"headless","pending":true,"phase":"downloading","canContinue":false}""",
                """{"bridgeId":"headless","pending":true,"phase":"downloading","canContinue":false}""",
                """{"bridgeId":"headless","pending":true,"activationId":"act-0","phase":"paused","canContinue":true}""",
            ),
        )
        controller.installAvailableUpdate()
        advanceUntilIdle()
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("started"))
        assertNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.coordinatorState.canContinue)
        assertEquals("act-0", controller.state.value.coordinatorState.activationId)
        assertTrue(queuedUpdateStates.isEmpty())

        updateStateResponse = """{"bridgeId":"headless","pending":false,"idle":true,"installFailure":{"status":"failed"}}"""
        controller.refresh()
        advanceUntilIdle()
        assertEquals("failed", controller.state.value.coordinatorState.installFailure)
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("could not install"))

        updateStateResponse = """{"bridgeId":"headless","pending":false,"idle":true}"""
        controller.checkForUpdates()
        advanceUntilIdle()
        controller.refresh()
        advanceUntilIdle()
        assertEquals(UpdateCheckStatus.UPDATE_AVAILABLE, controller.state.value.checkStatus)
        assertEquals(240L, controller.state.value.availableOffer?.versionCode)

        controller.continueUpdate()
        advanceUntilIdle()
        assertFalse(bridge.calls.any { it.second == "continueUpdate" })

        updateStateResponse = """{"bridgeId":"headless","pending":true,"activationId":"act-1","phase":"paused","canContinue":true}"""
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.coordinatorState.canContinue)
        controller.continueUpdate()
        advanceUntilIdle()
        val continueArgs = SettingsJson.parseObject(bridge.calls.last { it.second == "continueUpdate" }.third)
        assertEquals("act-1", continueArgs?.str("activationId"))
        assertEquals("headless", continueArgs?.str("bridgeId"))
        assertEquals(true, continueArgs?.bool("ownerInitiated"))
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Confirm the update"))

        continueReply = CorePluginReply(ok = false, errorCode = "UNAVAILABLE", errorMessage = "Update confirmation unavailable")
        controller.continueUpdate()
        advanceUntilIdle()
        assertEquals("Update confirmation unavailable", controller.state.value.errorMessage)

        controller.openAndroidSystemUpdate()
        advanceUntilIdle()
        assertTrue(bridge.calls.any { it.second == "openSettings" && it.third.contains("system-update") })

        controller.requestRebootConfirmation()
        assertTrue(controller.state.value.rebootDialogVisible)
        controller.confirmReboot()
        assertFalse(controller.state.value.rebootDialogVisible)
        assertEquals(listOf("alpha_ota_update"), adapter.rebootReasons)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Restarting"))
        controller.close()
    }

    @Test
    fun checkReportsUpToDateWhenOfferVersionMatchesInstalledBuild() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sameBuildManifest = """{"schema":"alpha-update/v1","versionCode":220,"versionName":"1.3.0","variant":"core","signerSha256":"$validSigner","apkUrl":"https://updates.alphaphone.dev/alpha-220.apk","sha256":"$validSha","sizeBytes":62914560}"""
        val bridge = FakeUpdatesBridge().apply {
            pluginHandler = { _, method, _ ->
                when (method) {
                    "diagnosticsFacts" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject("""{"appVersion":"1.3.0","versionCode":220,"variant":"core","buildType":"release"}"""),
                    )
                    "updateState" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject("""{"pending":false,"idle":true}"""),
                    )
                    "checkForUpdate" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject(
                            SettingsJson.obj(
                                "manifest" to SettingsJson.quote(sameBuildManifest),
                                "manifestSha256" to SettingsJson.quote(validManifestSha),
                            ),
                        ),
                    )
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
        controller.close()
    }
}
