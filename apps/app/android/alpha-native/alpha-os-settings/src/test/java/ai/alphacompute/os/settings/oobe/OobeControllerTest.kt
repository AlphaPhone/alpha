package ai.alphacompute.os.settings.oobe

import ai.alphacompute.nativeipc.LocalAiModelFit
import ai.alphacompute.nativeipc.LocalAiModelItem
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.selectRecommendedLocalModel
import android.content.Intent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OobeControllerTest {
    private class FakeOobePreferences : OobePreferences {
        var completed = false
        var completedAtMs = 0L
        var configuredFlag = false
        var engine: String? = null

        override fun isOobeCompleted(): Boolean = completed

        override fun setOobeCompleted(completed: Boolean, completedAtMs: Long, preferredEngineId: String?) {
            this.completed = completed
            this.completedAtMs = completedAtMs
            if (preferredEngineId != null) {
                this.engine = preferredEngineId
            }
        }

        override fun isDeviceConfiguredFlag(): Boolean = configuredFlag

        override fun setDeviceConfiguredFlag(configured: Boolean) {
            configuredFlag = configured
        }

        override fun preferredEngineId(): String? = engine

        var activeStep: String? = null

        override fun activeStepName(): String? = activeStep

        override fun setActiveStepName(stepName: String) {
            activeStep = stepName
        }
    }

    private class FakeOobeSystemAdapter(
        var userUnlocked: Boolean = true,
        var userSetupComplete: Boolean = true,
        var micGranted: Boolean = false,
        var overlayGranted: Boolean = false,
        var deviceBasics: OobeDeviceBasics = OobeDeviceBasics(
            languageLabel = "English (United States)",
            timeZoneLabel = "America/Los_Angeles",
            wifiStatusLabel = "Not connected",
            wifiConnected = false,
            networkConnected = false,
        ),
        var languageSettingsAvailable: Boolean = true,
        var dateTimeSettingsAvailable: Boolean = true,
        var wifiSettingsAvailable: Boolean = true,
        var micSettingsAvailable: Boolean = true,
    ) : OobeSystemAdapter {
        var receiverDisabledCount = 0
        var micSettingsOpenedCount = 0
        var overlaySettingsOpenedCount = 0
        var languageSettingsOpenedCount = 0
        var dateTimeSettingsOpenedCount = 0
        var wifiSettingsOpenedCount = 0
        var homeLaunchedCount = 0

        override fun isUserUnlocked(): Boolean = userUnlocked
        override fun isUserSetupComplete(): Boolean = userSetupComplete
        override fun disableFirstBootReceiver(): Boolean {
            receiverDisabledCount += 1
            return true
        }

        override fun hasRecordAudioPermission(): Boolean = micGranted
        override fun canDrawOverlays(): Boolean = overlayGranted
        override fun openMicPermissionSettings(): Boolean {
            micSettingsOpenedCount += 1
            return micSettingsAvailable
        }
        override fun openOverlayPermissionSettings(): Boolean {
            overlaySettingsOpenedCount += 1
            return true
        }

        override fun launchHome(): Boolean {
            homeLaunchedCount += 1
            return true
        }

        override fun readDeviceBasics(): OobeDeviceBasics = deviceBasics

        override fun openLanguageSettings(): Boolean {
            languageSettingsOpenedCount += 1
            return languageSettingsAvailable
        }

        override fun openDateTimeSettings(): Boolean {
            dateTimeSettingsOpenedCount += 1
            return dateTimeSettingsAvailable
        }

        override fun openWifiSettings(): Boolean {
            wifiSettingsOpenedCount += 1
            return wifiSettingsAvailable
        }
    }

    private class FakeCoreBridge(
        private val signInJson: String?,
        private val localStatusJson: String?,
    ) : SettingsPlatformBridge {
        val coreCalls = mutableListOf<Triple<String, String, String>>()
        override val isPlatformConnected: Boolean = true
        override val isAgentConnected: Boolean = true
        override fun start() = Unit
        override fun close() = Unit
        override suspend fun agentRequest(method: String, path: String, bodyJson: String?, timeoutMs: Long) =
            SettingsBrokerReply(status = 200, body = "{}")
        override suspend fun cloudRequest(
            method: String,
            path: String,
            queryJson: String,
            headersJson: String,
            bodyJson: String?,
            expectedCredentialId: String?,
            timeoutMs: Long,
        ) = SettingsBrokerReply(status = 200, body = "{}")

        override suspend fun signInCall(method: String, argsJson: String): String? = signInJson

        override suspend fun corePluginCall(pluginName: String, method: String, argsJson: String): CorePluginReply {
            coreCalls += Triple(pluginName, method, argsJson)
            if (pluginName != "AlphaLocalLlm" || method != "status") {
                return CorePluginReply(ok = false, errorCode = "UNSUPPORTED_METHOD")
            }
            val obj = SettingsJson.parseObject(localStatusJson)
            return if (obj != null) CorePluginReply(ok = true, result = obj) else CorePluginReply(ok = false)
        }

        override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean = true
        override suspend fun diagnosticsFactsJson(): String? = null
        override fun openExternalUrl(url: String): Boolean = true
        override fun observePlatformEvents(listener: (String, String) -> Unit): () -> Unit = {}
    }

    @Test
    fun firstBootPolicyFiresOnlyWhenUnlockedSetupCompleteNotCompletedAndUnconfigured() {
        assertTrue(
            AlphaOobePolicy.shouldAutoLaunchFirstBoot(
                userUnlocked = true,
                userSetupComplete = true,
                oobeCompleted = false,
                alreadyConfigured = false,
            ),
        )
        assertFalse(
            AlphaOobePolicy.shouldAutoLaunchFirstBoot(
                userUnlocked = false,
                userSetupComplete = true,
                oobeCompleted = false,
                alreadyConfigured = false,
            ),
        )
        assertFalse(
            AlphaOobePolicy.shouldAutoLaunchFirstBoot(
                userUnlocked = true,
                userSetupComplete = false,
                oobeCompleted = false,
                alreadyConfigured = false,
            ),
        )
        assertFalse(
            AlphaOobePolicy.shouldAutoLaunchFirstBoot(
                userUnlocked = true,
                userSetupComplete = true,
                oobeCompleted = true,
                alreadyConfigured = false,
            ),
        )
        assertFalse(
            AlphaOobePolicy.shouldAutoLaunchFirstBoot(
                userUnlocked = true,
                userSetupComplete = true,
                oobeCompleted = false,
                alreadyConfigured = true,
            ),
        )

        assertFalse(AlphaOobePolicy.isDeviceAlreadyConfigured(false, false, false, false))
        assertTrue(AlphaOobePolicy.isDeviceAlreadyConfigured(true, false, false, false))
        assertTrue(AlphaOobePolicy.isDeviceAlreadyConfigured(false, true, false, false))
        assertTrue(AlphaOobePolicy.isDeviceAlreadyConfigured(false, false, true, false))
        assertTrue(AlphaOobePolicy.isDeviceAlreadyConfigured(false, false, false, true))
    }

    @Test
    fun firstBootReceiverSuppressesAndDisablesItselfForAlreadyConfiguredDevices() = runTest {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter(userUnlocked = true, userSetupComplete = true)

        val liveBridge = FakeCoreBridge(
            signInJson = """{"signedIn":true,"userId":"u-1"}""",
            localStatusJson = """{"models":[{"id":"gemma-4-e2b","installed":true}]}""",
        )
        val (signedIn, installedLocal) = AlphaFirstBootReceiver.checkLiveCoreConfigured(liveBridge)
        assertTrue(signedIn)
        assertTrue(installedLocal)
        assertTrue(liveBridge.coreCalls.any { it.first == "AlphaLocalLlm" && it.second == "status" })

        val shouldLaunchConfigured = AlphaFirstBootReceiver.evaluateAndApplyFirstBoot(
            prefs = prefs,
            systemAdapter = system,
            hasByokKey = false,
            liveSignedIn = signedIn,
            liveInstalledLocalModel = installedLocal,
            nowMs = 42_000L,
        )
        assertFalse(shouldLaunchConfigured)
        assertTrue(prefs.completed)
        assertTrue(prefs.configuredFlag)
        assertEquals(1, system.receiverDisabledCount)

        val freshPrefs = FakeOobePreferences()
        val freshSystem = FakeOobeSystemAdapter(userUnlocked = true, userSetupComplete = true)
        val shouldLaunchFresh = AlphaFirstBootReceiver.evaluateAndApplyFirstBoot(
            prefs = freshPrefs,
            systemAdapter = freshSystem,
            hasByokKey = false,
            liveSignedIn = false,
            liveInstalledLocalModel = false,
        )
        assertTrue(shouldLaunchFresh)
        assertFalse(freshPrefs.completed)
        assertEquals(0, freshSystem.receiverDisabledCount)
    }

    @Test
    fun wizardStateMachineWalksFiveStepsPersistsCompletionAndLaunchesHome() {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter(micGranted = false, overlayGranted = false)
        val controller = OobeController(
            preferences = prefs,
            systemAdapter = system,
            clockMs = { 1_760_000_000_000L },
        )
        controller.start(AlphaThemeMode.InkDark)

        assertEquals(OobeStep.WELCOME, controller.state.value.step)
        assertEquals(1, controller.state.value.stepNumber)
        assertEquals(5, controller.state.value.totalSteps)
        assertEquals(AlphaThemeMode.InkDark, controller.state.value.selectedTheme)

        controller.beginSetup()
        assertEquals(OobeStep.SIGN_IN, controller.state.value.step)

        controller.skipSignIn()
        assertEquals(OobeStep.POWER_AI, controller.state.value.step)
        assertTrue(controller.state.value.skippedSignIn)
        assertEquals(OobeAiOption.BYOK, controller.state.value.selectedAiOption)

        controller.selectAiOption(OobeAiOption.LOCAL_AI)
        assertEquals(OobeAiOption.LOCAL_AI, controller.state.value.selectedAiOption)

        controller.nextStep()
        assertEquals(OobeStep.CONNECT_ESSENTIALS, controller.state.value.step)
        assertTrue(controller.openOverlayPermissionSettings())
        assertEquals(1, system.overlaySettingsOpenedCount)

        system.micGranted = true
        system.overlayGranted = true
        controller.refreshPermissions()
        assertTrue(controller.state.value.hasMicPermission)
        assertTrue(controller.state.value.hasOverlayPermission)

        controller.selectTheme(AlphaThemeMode.MaterialYou)
        assertEquals(AlphaThemeMode.MaterialYou, controller.state.value.selectedTheme)

        controller.nextStep()
        assertEquals(OobeStep.ALL_SET, controller.state.value.step)

        controller.previousStep()
        assertEquals(OobeStep.CONNECT_ESSENTIALS, controller.state.value.step)
        controller.nextStep()
        assertEquals(OobeStep.ALL_SET, controller.state.value.step)

        assertTrue(controller.completeOnboarding())
        assertTrue(prefs.completed)
        assertEquals(1_760_000_000_000L, prefs.completedAtMs)
        assertEquals("local", prefs.engine)
        assertEquals(1, system.receiverDisabledCount)
        assertEquals(1, system.homeLaunchedCount)
    }

    @Test
    fun localModelSelectionPrefersGemma4E2bAndProviderMatchesStatusPath() {
        val other = LocalAiModelItem(
            id = "llama-3.2-1b",
            displayName = "Llama 3.2 1B",
            family = "llama",
            role = "chat",
            sizeBytes = 900_000_000L,
            minRamMb = 4096L,
            contextLength = 4096,
            recommended = false,
            description = "Small model",
            installPhase = "not_installed",
            installed = false,
            active = false,
            downloadedBytes = 0L,
            percent = 0,
            fit = LocalAiModelFit(fits = true, fitsRam = true, fitsDisk = true),
        )
        val gemma = other.copy(
            id = "gemma-4-e2b-it-q4",
            displayName = "Gemma 4 E2B",
            family = "gemma",
            recommended = true,
        )
        assertEquals(gemma.id, selectRecommendedLocalModel(listOf(other, gemma))?.id)
        assertTrue(AlphaOobeStatusProvider.matchesStatusPath("/status"))
        assertTrue(AlphaOobeStatusProvider.matchesStatusPath("status"))
        assertFalse(AlphaOobeStatusProvider.matchesStatusPath("/secret"))
        assertFalse(AlphaOobeStatusProvider.matchesStatusPath(null))
    }

    @Test
    fun deviceBasicsRefreshAndSettingsActionsUpdateStateAndGuardUnavailableIntents() {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter()
        val controller = OobeController(preferences = prefs, systemAdapter = system)
        controller.start(AlphaThemeMode.InkDark)

        assertEquals("English (United States)", controller.state.value.deviceBasics.languageLabel)
        assertEquals("America/Los_Angeles", controller.state.value.deviceBasics.timeZoneLabel)
        assertEquals("Not connected", controller.state.value.deviceBasics.wifiStatusLabel)
        assertFalse(controller.state.value.deviceBasics.wifiConnected)
        assertFalse(controller.state.value.deviceBasics.networkConnected)

        assertTrue(controller.openLanguageSettings())
        assertTrue(controller.openDateTimeSettings())
        assertTrue(controller.openWifiSettings())
        assertEquals(1, system.languageSettingsOpenedCount)
        assertEquals(1, system.dateTimeSettingsOpenedCount)
        assertEquals(1, system.wifiSettingsOpenedCount)
        assertNull(controller.state.value.errorMessage)

        system.languageSettingsAvailable = false
        assertFalse(controller.openLanguageSettings())
        assertNotNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.errorMessage!!.contains("language"))

        system.dateTimeSettingsAvailable = false
        assertFalse(controller.openDateTimeSettings())
        assertNotNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.errorMessage!!.contains("date and time"))

        system.wifiSettingsAvailable = false
        assertFalse(controller.openWifiSettings())
        assertNotNull(controller.state.value.errorMessage)
        assertTrue(controller.state.value.errorMessage!!.contains("Wi-Fi"))

        system.wifiSettingsAvailable = true
        assertTrue(controller.openWifiSettings())
        assertNull(controller.state.value.errorMessage)

        system.deviceBasics = OobeDeviceBasics(
            languageLabel = "Japanese (Japan)",
            timeZoneLabel = "Asia/Tokyo",
            wifiStatusLabel = "Connected (AlphaLab)",
            wifiConnected = true,
            networkConnected = true,
        )
        controller.refreshDeviceBasics()
        assertEquals("Japanese (Japan)", controller.state.value.deviceBasics.languageLabel)
        assertEquals("Asia/Tokyo", controller.state.value.deviceBasics.timeZoneLabel)
        assertEquals("Connected (AlphaLab)", controller.state.value.deviceBasics.wifiStatusLabel)
        assertTrue(controller.state.value.deviceBasics.wifiConnected)
        assertTrue(controller.state.value.deviceBasics.networkConnected)
    }

    @Test
    fun deviceBasicsFormatterNormalizesLocaleTimeZoneAndWifiStates() {
        assertEquals("System default", OobeDeviceBasicsFormatter.formatLanguageLabel(null))
        assertEquals("System default", OobeDeviceBasicsFormatter.formatLanguageLabel("   "))
        assertEquals("English (United States)", OobeDeviceBasicsFormatter.formatLanguageLabel("english (United States)"))
        assertEquals("Deutsch (Deutschland)", OobeDeviceBasicsFormatter.formatLanguageLabel("Deutsch (Deutschland)"))

        assertEquals("System time", OobeDeviceBasicsFormatter.formatTimeZoneLabel(null))
        assertEquals("System time", OobeDeviceBasicsFormatter.formatTimeZoneLabel(" "))
        assertEquals("America/New_York", OobeDeviceBasicsFormatter.formatTimeZoneLabel(" America/New_York "))

        assertEquals("AlphaLab", OobeDeviceBasicsFormatter.sanitizeWifiSsid("\"AlphaLab\""))
        assertNull(OobeDeviceBasicsFormatter.sanitizeWifiSsid("<unknown ssid>"))
        assertNull(OobeDeviceBasicsFormatter.sanitizeWifiSsid("\"<unknown ssid>\""))
        assertNull(OobeDeviceBasicsFormatter.sanitizeWifiSsid("0x"))
        assertNull(OobeDeviceBasicsFormatter.sanitizeWifiSsid("   "))

        val wifiNamed = OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = true,
            hasInternet = true,
            wifiSsid = "\"AlphaLab\"",
            cellularConnected = false,
            ethernetConnected = false,
        )
        assertEquals("Connected (AlphaLab)", wifiNamed.statusLabel)
        assertTrue(wifiNamed.wifiConnected)
        assertTrue(wifiNamed.networkConnected)
        assertFalse(wifiNamed.wifiLimited)

        val wifiRedacted = OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = true,
            hasInternet = true,
            wifiSsid = "<unknown ssid>",
            cellularConnected = false,
            ethernetConnected = false,
        )
        assertEquals("Connected via Wi-Fi", wifiRedacted.statusLabel)
        assertTrue(wifiRedacted.wifiConnected)
        assertTrue(wifiRedacted.networkConnected)
        assertFalse(wifiRedacted.wifiLimited)

        val wifiLimited = OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = true,
            hasInternet = false,
            wifiSsid = null,
            cellularConnected = false,
            ethernetConnected = false,
        )
        assertEquals("Wi-Fi connected (limited)", wifiLimited.statusLabel)
        assertTrue(wifiLimited.wifiConnected)
        assertFalse(wifiLimited.networkConnected)
        assertTrue(wifiLimited.wifiLimited)

        val cellular = OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = false,
            hasInternet = true,
            wifiSsid = null,
            cellularConnected = true,
            ethernetConnected = false,
        )
        assertEquals("Connected via cellular", cellular.statusLabel)
        assertFalse(cellular.wifiConnected)
        assertTrue(cellular.networkConnected)

        val ethernet = OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = false,
            hasInternet = true,
            wifiSsid = null,
            cellularConnected = false,
            ethernetConnected = true,
        )
        assertEquals("Connected via Ethernet", ethernet.statusLabel)
        assertFalse(ethernet.wifiConnected)
        assertTrue(ethernet.networkConnected)

        val offline = OobeDeviceBasicsFormatter.formatWifiStatus(
            wifiConnected = false,
            hasInternet = false,
            wifiSsid = null,
            cellularConnected = false,
            ethernetConnected = false,
        )
        assertEquals("Not connected", offline.statusLabel)
        assertFalse(offline.wifiConnected)
        assertFalse(offline.networkConnected)
    }

    @Test
    fun bootActionsAcceptUserUnlockedAndAwaitSetupCompleteHandlesPostProvisionDelay() = runTest {
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_USER_UNLOCKED))
        assertFalse(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(AlphaOobePolicy.isSupportedBootAction(null))

        val readySystem = FakeOobeSystemAdapter(userSetupComplete = true)
        assertTrue(
            AlphaFirstBootReceiver.awaitUserSetupComplete(
                systemAdapter = readySystem,
                timeoutMs = 100L,
                pollIntervalMs = 10L,
            ),
        )

        var checks = 0
        val delayedSystem = object : OobeSystemAdapter {
            override fun isUserUnlocked(): Boolean = true
            override fun isUserSetupComplete(): Boolean {
                checks += 1
                return checks >= 3
            }

            override fun disableFirstBootReceiver(): Boolean = true
            override fun hasRecordAudioPermission(): Boolean = false
            override fun canDrawOverlays(): Boolean = false
            override fun openOverlayPermissionSettings(): Boolean = true
            override fun launchHome(): Boolean = true
        }
        assertTrue(
            AlphaFirstBootReceiver.awaitUserSetupComplete(
                systemAdapter = delayedSystem,
                timeoutMs = 200L,
                pollIntervalMs = 10L,
            ),
        )
        assertEquals(3, checks)

        val incompleteSystem = FakeOobeSystemAdapter(userSetupComplete = false)
        assertFalse(
            AlphaFirstBootReceiver.awaitUserSetupComplete(
                systemAdapter = incompleteSystem,
                timeoutMs = 30L,
                pollIntervalMs = 10L,
            ),
        )
    }

    @Test
    fun corePermissionFactsAndAccessibilityOverlayPolicyReflectCoreGrantState() {
        assertTrue(
            AlphaOobePolicy.isCoreAccessibilityOverlayEnabled(
                "com.example.other/.Svc:ai.alphacompute.alphaphone/ai.alphacompute.control.AlphaAccessibilityService",
            ),
        )
        assertTrue(
            AlphaOobePolicy.isCoreAccessibilityOverlayEnabled(
                "ai.alphacompute.alphaphone/.control.AlphaAccessibilityService",
            ),
        )
        assertFalse(
            AlphaOobePolicy.isCoreAccessibilityOverlayEnabled(
                "com.example.other/ai.alphacompute.control.AlphaAccessibilityService",
            ),
        )
        assertFalse(AlphaOobePolicy.isCoreAccessibilityOverlayEnabled(""))
        assertFalse(AlphaOobePolicy.isCoreAccessibilityOverlayEnabled(null))

        val parsed = OobeController.parseCorePermissionFacts(
            """{"overlayPermissionGranted":true,"recordAudioPermissionGranted":true}""",
        )
        assertEquals(true, parsed.overlayGranted)
        assertEquals(true, parsed.recordAudioGranted)

        val emptyParsed = OobeController.parseCorePermissionFacts("not-json")
        assertNull(emptyParsed.overlayGranted)
        assertNull(emptyParsed.recordAudioGranted)

        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter(micGranted = false, overlayGranted = false)
        val controller = OobeController(preferences = prefs, systemAdapter = system)
        controller.start(AlphaThemeMode.InkDark)
        assertFalse(controller.state.value.hasMicPermission)
        assertFalse(controller.state.value.hasOverlayPermission)

        controller.applyCorePermissionFacts(parsed)
        assertTrue(controller.state.value.hasMicPermission)
        assertTrue(controller.state.value.hasOverlayPermission)

        system.overlayGranted = true
        controller.applyCorePermissionFacts(
            OobeCorePermissionFacts(recordAudioGranted = false, overlayGranted = false),
        )
        assertFalse(controller.state.value.hasMicPermission)
        assertTrue(controller.state.value.hasOverlayPermission)

        assertTrue(controller.openMicPermissionSettings())
        assertEquals(1, system.micSettingsOpenedCount)
    }

    @Test
    fun oobeContractExposesBrowserResumeAndAutoLaunchExtras() {
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_AUTO_LAUNCH",
            AlphaOobeContract.EXTRA_AUTO_LAUNCH,
        )
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_RESUME_RETURN",
            AlphaOobeContract.EXTRA_RESUME_RETURN,
        )
    }

    @Test
    fun coldStartAfterBrowserReturnRestoresTheActiveStep() {
        val prefs = FakeOobePreferences()
        val beforeBrowser = OobeController(prefs, FakeOobeSystemAdapter())
        beforeBrowser.start()
        beforeBrowser.beginSetup()
        beforeBrowser.nextStep()
        assertEquals(OobeStep.POWER_AI, beforeBrowser.state.value.step)

        val afterProcessDeath = OobeController(prefs, FakeOobeSystemAdapter())
        afterProcessDeath.start()
        assertEquals(OobeStep.POWER_AI, afterProcessDeath.state.value.step)

        afterProcessDeath.resetToWelcomePreview()
        val nextLaunch = OobeController(prefs, FakeOobeSystemAdapter())
        nextLaunch.start()
        assertEquals(OobeStep.WELCOME, nextLaunch.state.value.step)
    }

}
