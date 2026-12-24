package ai.alphacompute.os.settings.oobe

import ai.alphacompute.ipc.HostedInference
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.LocalAiState
import ai.alphacompute.os.settings.account.AccountBillingController
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.account.AgentRecoveryStatus
import ai.alphacompute.os.settings.account.SignInAccountInfo
import ai.alphacompute.os.settings.byok.SavedLlmKeySummary
import ai.alphacompute.os.settings.byok.ProviderKeysUiState
import ai.alphacompute.os.settings.byok.ConfirmedTextKey
import ai.alphacompute.os.settings.byok.CoreKeyRevision
import ai.alphacompute.os.settings.configuredEngine
import ai.alphacompute.nativeipc.LocalAiModelFit
import ai.alphacompute.nativeipc.LocalAiModelItem
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.screens.deviceFitLabel
import ai.alphacompute.os.settings.screens.recommendedForDevice
import ai.alphacompute.os.settings.selectRecommendedLocalModel
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OobeControllerTest {
    // spec/app/account/plan.md, "Cloud AI runs only for a member, an account funded by credits or personal sponsorship, or a plan kept from its record"
    @Test
    fun setupOnlyRecommendsCloudChatAfterSignInFundingAndConnection() {
        val free = """{"schemaVersion":3,"observedAt":1000,"account":{"status":"active"},
            "balance":{"usdMicros":0,"revision":1},"plan":{"key":"free","source":"free","effectiveUntil":null},
            "subscription":null,"grant":null,"allowance":null,
            "funding":{"inference":"creditsOnly","speech":"creditsOnly","maps":"creditsOnly"}}"""
        val connection = AccountBillingUiState(
            loaded = true, agentConnected = true, agentRecoveryStatus = AgentRecoveryStatus.VERIFIED,
            signIn = SignInAccountInfo(signedIn = true, credentialId = "test"),
        )
        val local = LocalAiState(loaded = true, brokerConnected = true, mode = LocalAiMode.CLOUD)
        fun summary(state: AccountBillingUiState, provider: HostedInference? = HostedInference.CLOUD) =
            configuredEngine(OobeAiOption.ALPHA_CLOUD, state, ProviderKeysUiState(), local, provider)
        fun account(json: String) = connection.copy(plan = requireNotNull(AccountBillingController.parseBillingSnapshot(json)))
        assertNull(summary(connection))
        assertNull(summary(account(free)))
        val credited = account(free.replace("""usdMicros":0""", """usdMicros":5000000"""))
        assertEquals("Credits", summary(credited))
        assertNull(summary(credited, null))
        assertNull(summary(credited, HostedInference.CEREBRAS))
        assertNull(summary(credited.copy(loading = true)))
        assertNull(summary(credited.copy(signIn = SignInAccountInfo())))
        assertNull(summary(credited.copy(agentConnected = false)))
        assertNull(summary(credited.copy(agentRecoveryStatus = AgentRecoveryStatus.CONNECTED_UNVERIFIED)))
        assertNull(summary(credited.copy(plan = credited.plan!!.copy(accountStatus = "deleting"))))
        assertNull(summary(credited.copy(plan = credited.plan!!.copy(fundingInference = "refused"))))
        assertNotNull(summary(account(free.replace("""grant":null""", """grant":null,"sponsoredInference":true"""))))
        assertNotNull(summary(account(free.replace("""grant":null""",
            """grant":null,"complimentaryCompute":{"priceMicros":0,"effectiveUntil":null}"""))))
        val included = free.replaceFirst("free", "pro_monthly").replace("free", "grant")
            .replace("""grant":null""", """includedPlanUsage":true,"grant":{"id":"plan","family":"test",
                "planKey":"pro_monthly","effectiveFrom":100,"effectiveUntil":null,"revoked":false}""")
        assertEquals("Alpha Pro", summary(account(included)))
        val allowance = free.replace("""allowance":null""", """allowance":{"state":"open","periodStart":500,"resetsAt":5000,
            "granted":5,"adjustment":0,"available":5,"reserved":0,"settled":0,"expired":0,"clawedBack":0}""")
        assertNull(summary(account(allowance)))
        val available = allowance.replace("creditsOnly", "allowanceThenCredits")
        assertNotNull(summary(account(available)))
        assertNull(summary(account(available.replace("open", "expired"))))
        assertNull(summary(account(available.replace("""available":5""", """available":0"""))))
    }


    private class FakeOobePreferences : OobePreferences {
        var completed = false
        var completedAtMs = 0L
        var configuredFlag = false
        var engine: String? = null
        var navMode: String? = null
        var upgradePromptedV1Flag = false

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

        override fun setPreferredEngineId(engineId: String) {
            engine = engineId
        }

        var activeStep: String? = null

        override fun activeStepName(): String? = activeStep

        override fun setActiveStepName(stepName: String) {
            activeStep = stepName
        }

        override fun preferredNavMode(): String? = navMode

        override fun setPreferredNavMode(navMode: String) {
            this.navMode = navMode
        }

        override fun isUpgradePromptedV1(): Boolean = upgradePromptedV1Flag

        override fun setUpgradePromptedV1(prompted: Boolean) {
            this.upgradePromptedV1Flag = prompted
        }
    }

    private class FakeOobeSystemAdapter(
        var userUnlocked: Boolean = true,
        var deviceProvisioned: Boolean = true,
        var userSetupComplete: Boolean = true,
        var micGranted: Boolean = false,
        var overlayGranted: Boolean = false,
        var deviceBasics: OobeDeviceBasics = OobeDeviceBasics(
            languageLabel = "English (United States)",
            timeZoneLabel = "America/Los_Angeles",
            wifiStatusLabel = "Not connected",
            wifiConnected = false,
            networkConnected = false,
            simStatusLabel = "eSIM ready to add",
            simActive = false,
            esimSupported = true,
        ),
        var securityStatus: OobeSecurityStatus = OobeSecurityStatus(
            deviceSecure = false,
            biometricHardwarePresent = true,
            biometricEnrolled = false,
        ),
        var languageSettingsAvailable: Boolean = true,
        var dateTimeSettingsAvailable: Boolean = true,
        var wifiSettingsAvailable: Boolean = true,
        var accessibilitySettingsAvailable: Boolean = true,
        var simSettingsAvailable: Boolean = true,
        var screenLockSettingsAvailable: Boolean = true,
        var biometricEnrollAvailable: Boolean = true,
        var micSettingsAvailable: Boolean = true,
    ) : OobeSystemAdapter {
        var receiverDisabledCount = 0
        var micSettingsOpenedCount = 0
        var overlaySettingsOpenedCount = 0
        var languageSettingsOpenedCount = 0
        var dateTimeSettingsOpenedCount = 0
        var wifiSettingsOpenedCount = 0
        var accessibilitySettingsOpenedCount = 0
        var simSettingsOpenedCount = 0
        var screenLockOpenedCount = 0
        var biometricEnrollOpenedCount = 0
        var homeLaunchedCount = 0
        var homeAvailable = true
        var connectivityObserverCount = 0
        var connectivityDisposedCount = 0
        private var connectivityListener: ((OobeWifiSnapshot) -> Unit)? = null

        fun emitConnectivity(snapshot: OobeWifiSnapshot) {
            connectivityListener?.invoke(snapshot)
        }

        override fun isUserUnlocked(): Boolean = userUnlocked
        override fun isDeviceProvisioned(): Boolean = deviceProvisioned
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
            return homeAvailable
        }

        override fun readDeviceBasics(): OobeDeviceBasics = deviceBasics

        override fun observeConnectivity(onSnapshot: (OobeWifiSnapshot) -> Unit): () -> Unit {
            connectivityObserverCount += 1
            connectivityListener = onSnapshot
            return {
                if (connectivityListener === onSnapshot) {
                    connectivityListener = null
                }
                connectivityDisposedCount += 1
            }
        }

        override fun readSecurityStatus(): OobeSecurityStatus = securityStatus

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

        override fun openAccessibilitySettings(): Boolean {
            accessibilitySettingsOpenedCount += 1
            return accessibilitySettingsAvailable
        }

        override fun openSimSettings(): Boolean {
            simSettingsOpenedCount += 1
            return simSettingsAvailable
        }

        override fun openScreenLockSetup(): Boolean {
            screenLockOpenedCount += 1
            return screenLockSettingsAvailable
        }

        override fun openBiometricEnroll(): Boolean {
            biometricEnrollOpenedCount += 1
            return biometricEnrollAvailable
        }
    }

    private class FakeCoreBridge(
        private val signInJson: String?,
        private val localStatusJson: String?,
    ) : SettingsPlatformBridge {
        var direct: CorePluginReply? = null
        var disconnected = false
        val coreCalls = mutableListOf<Triple<String, String, String>>()
        override val isPlatformConnected: Boolean = true
        override val residentSession = MutableStateFlow<ResidentSession?>(null)
        override fun start() = Unit
        override fun close() = Unit
        override suspend fun agentRequest(session: ResidentSession, method: String, path: String, bodyJson: String?, timeoutMs: Long) =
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

        override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String? = signInJson

        override suspend fun corePluginCall(pluginName: String, method: String, argsJson: String): CorePluginReply {
            coreCalls += Triple(pluginName, method, argsJson)
            if (disconnected) return CorePluginReply(ok = false, disconnected = true)
            if (pluginName == "ElizaDirectLlm" && method == "getConfig") {
                return direct ?: CorePluginReply(ok = false, errorCode = "UNSUPPORTED_METHOD")
            }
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

    // spec/app/account/provider.md, "Story: Restart or erase"
    @Test
    fun confirmedOwnKeySurvivesTemporaryDisconnectButNotCloudOrANewerCoreSelection() = runTest {
        val reviewed = ConfirmedTextKey(CoreKeyRevision(8, 88L), "custom", "https://one.example", "m", "same...9999")
        val bridge = FakeCoreBridge("""{"signedIn":false}""", """{"mode":"own-key"}""")
        bridge.disconnected = true
        assertFalse(AlphaFirstBootReceiver.checkLiveCoreConfigured(bridge).ownKey)
        assertTrue(AlphaFirstBootReceiver.checkLiveCoreConfigured(bridge, reviewed).ownKey)
        bridge.disconnected = false
        val matching = """{"enabled":true,"configured":true,"hasApiKey":true,"provider":"custom","model":"m","baseUrl":"https://one.example","maskedKey":"same...9999","version":8,"updatedAtMs":88}"""
        bridge.direct = CorePluginReply(ok = true, result = SettingsJson.parseObject(matching))
        assertTrue(AlphaFirstBootReceiver.checkLiveCoreConfigured(bridge, reviewed).ownKey)
        for (changed in listOf(matching.replace("one.example", "two.example"), matching.replace("88", "89"), "{}")) {
            bridge.direct = CorePluginReply(ok = true, result = SettingsJson.parseObject(changed))
            assertFalse(AlphaFirstBootReceiver.checkLiveCoreConfigured(bridge, reviewed).ownKey)
        }
        val cloud = FakeCoreBridge("""{"signedIn":false}""", """{"mode":"cloud","models":[{"installed":true}]}""")
        val pinned = AlphaFirstBootReceiver.checkLiveCoreConfigured(cloud, reviewed)
        assertFalse(pinned.ownKey || pinned.installed || pinned.signedIn)
        assertFalse(cloud.coreCalls.any { it.first == "ElizaDirectLlm" })
        val prefs = FakeOobePreferences().apply { configuredFlag = true }
        assertTrue(AlphaFirstBootReceiver.evaluateAndApplyTrigger(
            Intent.ACTION_BOOT_COMPLETED, prefs, FakeOobeSystemAdapter(userUnlocked = true, userSetupComplete = true),
            hasByokKey = false, liveSignedIn = false, liveInstalledLocalModel = false, useConfiguredFlag = false,
        ))
        assertFalse(prefs.completed)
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

    // spec/app/account/signIn.md, "Story: Change my mind"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun backAndSkipCloseTheEmailChallengeBeforeReturningToSignIn() = runTest {
        val bridge = FakeCoreBridge("""{"attempt":23,"verdict":"code-on-its-way"}""", null)
        val account = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        val wizard = OobeController(
            preferences = FakeOobePreferences(),
            systemAdapter = FakeOobeSystemAdapter(),
            onAbandonSignIn = account::closeEmailSignInForm,
        )
        wizard.start()
        wizard.beginSetup()
        wizard.skipScreenLock()
        for (exit in listOf(OobeStep.SCREEN_LOCK, OobeStep.POWER_AI)) {
            account.startEmailSignIn("owner@alpha.test")
            testScheduler.runCurrent()
            wizard.refreshDeviceBasics()
            assertTrue(account.state.value.emailSignIn.awaitingCode)
            if (exit == OobeStep.SCREEN_LOCK) wizard.previousStep() else wizard.skipSignIn()
            assertEquals(exit, wizard.state.value.step)
            assertFalse(account.state.value.emailSignIn.active)
            testScheduler.runCurrent()
            if (exit == OobeStep.SCREEN_LOCK) wizard.nextStep() else wizard.previousStep()
            assertEquals(OobeStep.SIGN_IN, wizard.state.value.step)
            assertNull(account.state.value.emailSignIn.attemptId)
        }
        account.close()
    }

    // spec/app/account/signIn.md, "Story: Change my mind"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun returningAfterBackAllowsOfflineSetupWhileTheOldGoogleVisitSettles() = runTest {
        var browser = CompletableDeferred<String>()
        val calls = mutableListOf<String>()
        val bridge = object : SettingsPlatformBridge by FakeCoreBridge(null, null) {
            override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String? {
                calls += method
                return if (method == "startGoogle") browser.await() else "{}"
            }
        }
        val account = AccountBillingController(bridge, StandardTestDispatcher(testScheduler))
        val wizard = OobeController(
            preferences = FakeOobePreferences(),
            systemAdapter = FakeOobeSystemAdapter(),
            onAbandonSignIn = account::closeEmailSignInForm,
        )
        wizard.start()
        wizard.beginSetup()
        wizard.skipScreenLock()
        account.startGoogleSignIn()
        testScheduler.runCurrent()
        assertFalse(account.state.value.canSkipSignIn)
        wizard.previousStep()
        wizard.nextStep()
        assertEquals(OobeStep.SIGN_IN, wizard.state.value.step)
        assertTrue(account.state.value.canSkipSignIn)
        account.startGoogleSignIn()
        account.startEmailSignIn("owner@alpha.test")
        testScheduler.runCurrent()
        assertEquals(listOf("startGoogle"), calls)
        wizard.skipSignIn()
        assertEquals(OobeStep.POWER_AI, wizard.state.value.step)
        browser.complete("""{"attempt":73,"verdict":"factor-asked","factors":["sms"]}""")
        testScheduler.runCurrent()
        assertEquals(listOf("startGoogle", "cancel"), calls)
        assertFalse(account.state.value.emailSignIn.active)
        assertTrue(wizard.state.value.skippedSignIn)

        wizard.previousStep()
        browser = CompletableDeferred()
        calls.clear()
        var resumed = false
        account.startGoogleSignIn { resumed = true }
        testScheduler.runCurrent()
        assertEquals(listOf("startGoogle"), calls)
        wizard.resetToWelcomePreview()
        wizard.beginSetup()
        wizard.skipScreenLock()
        assertTrue(account.state.value.canSkipSignIn)
        browser.complete("""{"attempt":74,"verdict":"factor-asked","factors":["sms"]}""")
        testScheduler.runCurrent()
        assertFalse(resumed)
        assertEquals(listOf("startGoogle", "cancel"), calls)
        assertFalse(account.state.value.emailSignIn.active)
        account.close()
    }

    @Test
    fun manualSetupCanRetryHomeAfterSavingTheCompletedSteps() {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter().apply { homeAvailable = false }
        val controller = OobeController(preferences = prefs, systemAdapter = system)
        controller.start(AlphaThemeMode.InkDark)
        controller.goToStep(OobeStep.ALL_SET)
        assertFalse(controller.completeOnboarding())
        assertTrue(prefs.isOobeCompleted())
        assertEquals(OobeStep.ALL_SET, controller.state.value.step)
        assertFalse(controller.state.value.errorMessage.isNullOrBlank())
        system.homeAvailable = true
        assertTrue(controller.completeOnboarding())
        assertTrue(controller.state.value.errorMessage == null)
        assertEquals(2, system.homeLaunchedCount)
    }

    @Test
    fun wizardStateMachineWalksSixStepsPersistsCompletionAndLaunchesHome() {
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
        assertEquals(6, controller.state.value.totalSteps)
        assertEquals(AlphaThemeMode.InkDark, controller.state.value.selectedTheme)
        assertEquals(OobeNavigationMode.GESTURAL, controller.state.value.selectedNavMode)

        controller.beginSetup()
        assertEquals(OobeStep.SCREEN_LOCK, controller.state.value.step)
        assertTrue(controller.openScreenLockSetup())
        assertTrue(controller.openBiometricEnroll())
        assertEquals(1, system.screenLockOpenedCount)
        assertEquals(1, system.biometricEnrollOpenedCount)

        system.securityStatus = OobeSecurityStatus(
            deviceSecure = true,
            biometricHardwarePresent = true,
            biometricEnrolled = true,
        )
        controller.refreshSecurityStatus()
        assertTrue(controller.state.value.securityStatus.deviceSecure)
        assertTrue(controller.state.value.securityStatus.biometricEnrolled)

        controller.nextStep()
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
        controller.selectNavigationMode(OobeNavigationMode.THREE_BUTTON)
        assertEquals(OobeNavigationMode.THREE_BUTTON, controller.state.value.selectedNavMode)

        controller.nextStep()
        assertEquals(OobeStep.ALL_SET, controller.state.value.step)

        controller.previousStep()
        assertEquals(OobeStep.CONNECT_ESSENTIALS, controller.state.value.step)
        controller.nextStep()
        assertEquals(OobeStep.ALL_SET, controller.state.value.step)

        assertTrue(controller.completeOnboarding())
        assertTrue(prefs.completed)
        assertTrue(prefs.upgradePromptedV1Flag)
        assertEquals(1_760_000_000_000L, prefs.completedAtMs)
        assertEquals("local", prefs.engine)
        assertEquals("three_button", prefs.navMode)
        assertEquals(1, system.receiverDisabledCount)
        assertEquals(1, system.homeLaunchedCount)
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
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
        assertNull(selectRecommendedLocalModel(listOf(gemma.copy(role = "embedding"), other.copy(fit = LocalAiModelFit()))))
        val installed = other.copy(installed = true, active = true)
        assertEquals(installed, selectRecommendedLocalModel(listOf(gemma, installed)))
        val local = LocalAiState(
            brokerConnected = true, loaded = true, mode = LocalAiMode.LOCAL, activeModelId = installed.id,
            activeStatus = "ready", engineAvailable = true, models = listOf(installed),
        )
        fun summary(option: OobeAiOption, state: LocalAiState) =
            configuredEngine(option, AccountBillingUiState(), ProviderKeysUiState(), state, null)
        assertNull(summary(OobeAiOption.BYOK, local.copy(mode = LocalAiMode.OWN_KEY)))
        val key = SavedLlmKeySummary("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "m", "mask", null, 1L)
        val keys = ProviderKeysUiState(activeMode = LocalAiMode.OWN_KEY, savedLlm = key, coreBridgeSynced = true)
        val direct = local.copy(mode = LocalAiMode.OWN_KEY)
        fun own(provider: HostedInference?, status: LocalAiState = direct) =
            configuredEngine(OobeAiOption.BYOK, AccountBillingUiState(), keys, status, provider)
        assertEquals("Cerebras (m)", own(HostedInference.CEREBRAS))
        assertNull(own(HostedInference.CLOUD))
        assertNull(own(HostedInference.OPENAI))
        assertNull(own(null))
        assertNull(own(HostedInference.CEREBRAS, direct.copy(brokerConnected = false)))
        assertNull(summary(OobeAiOption.ALPHA_CLOUD, local.copy(mode = LocalAiMode.CLOUD)))
        assertNull(summary(OobeAiOption.LOCAL_AI, local.copy(brokerConnected = false)))
        assertNull(summary(OobeAiOption.LOCAL_AI, local.copy(activeStatus = "idle")))
        assertNull(summary(OobeAiOption.LOCAL_AI, local.copy(activeModelId = gemma.id)))
        // spec/app/account/provider.md, "Story: See where my requests go"
        val underMinimum = installed.copy(recommended = true, fit = LocalAiModelFit(fitsDisk = true))
        assertEquals("Needs more RAM", underMinimum.deviceFitLabel)
        assertFalse(underMinimum.recommendedForDevice)
        assertEquals("Fits device", gemma.deviceFitLabel)
        assertTrue(gemma.recommendedForDevice)
        val diskLimited = gemma.copy(fit = LocalAiModelFit(fitsRam = true))
        assertEquals("Hardware limit", diskLimited.deviceFitLabel)
        assertFalse(diskLimited.recommendedForDevice)
        assertNull(selectRecommendedLocalModel(listOf(underMinimum)))
        assertNull(summary(OobeAiOption.LOCAL_AI, local.copy(models = listOf(underMinimum))))
        assertEquals(installed.displayName, summary(OobeAiOption.LOCAL_AI, local))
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
    fun bootActionsAcceptUserUnlockedAndPackageReplacedAndAwaitSetupCompleteHandlesPostProvisionDelay() = runTest {
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_USER_UNLOCKED))
        assertTrue(AlphaOobePolicy.isSupportedBootAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(AlphaOobePolicy.isUpgradeAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(AlphaOobePolicy.isUpgradeAction(Intent.ACTION_BOOT_COMPLETED))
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
    fun oobeContractExposesProvisionAndBrowserResumeExtras() {
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_AUTO_LAUNCH",
            AlphaOobeContract.EXTRA_AUTO_LAUNCH,
        )
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_RESUME_RETURN",
            AlphaOobeContract.EXTRA_RESUME_RETURN,
        )
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_PROVISION_MODE",
            AlphaOobeContract.EXTRA_PROVISION_MODE,
        )
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_RESULT_THEME_MODE",
            AlphaOobeContract.EXTRA_RESULT_THEME_MODE,
        )
        assertEquals(
            "ai.alphacompute.os.settings.EXTRA_RESULT_NAV_MODE",
            AlphaOobeContract.EXTRA_RESULT_NAV_MODE,
        )
        assertEquals("gestural", AlphaOobeContract.NAV_MODE_GESTURAL)
        assertEquals("three_button", AlphaOobeContract.NAV_MODE_THREE_BUTTON)
        assertEquals("oobe_upgrade_prompted_v1", AlphaOobeContract.KEY_OOBE_UPGRADE_PROMPTED_V1)
        assertEquals("ink_dark", AlphaOobeContract.normalizeThemeWireId(AlphaThemeMode.InkDark.id))
        assertEquals("crisp_light", AlphaOobeContract.normalizeThemeWireId(AlphaThemeMode.CrispLight.id))
        assertEquals("material_you", AlphaOobeContract.normalizeThemeWireId(AlphaThemeMode.MaterialYou.id))
    }

    @Test
    fun coldStartAfterBrowserReturnRestoresTheActiveStep() {
        val prefs = FakeOobePreferences()
        val beforeBrowser = OobeController(prefs, FakeOobeSystemAdapter())
        beforeBrowser.start()
        beforeBrowser.beginSetup()
        beforeBrowser.skipScreenLock()
        beforeBrowser.nextStep()
        assertEquals(OobeStep.POWER_AI, beforeBrowser.state.value.step)
        beforeBrowser.selectAiOption(OobeAiOption.BYOK)

        val afterProcessDeath = OobeController(prefs, FakeOobeSystemAdapter())
        afterProcessDeath.start()
        assertEquals(OobeStep.POWER_AI, afterProcessDeath.state.value.step)
        assertEquals(OobeAiOption.BYOK, afterProcessDeath.state.value.selectedAiOption)

        afterProcessDeath.resetToWelcomePreview()
        val nextLaunch = OobeController(prefs, FakeOobeSystemAdapter())
        nextLaunch.start()
        assertEquals(OobeStep.WELCOME, nextLaunch.state.value.step)
    }

    @Test
    fun provisionModeCompletesWithoutLaunchingHomeAndReturnsNormalizedResultExtras() {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter()
        val controller = OobeController(
            preferences = prefs,
            systemAdapter = system,
            clockMs = { 99_000L },
        )
        controller.start(AlphaThemeMode.InkDark)
        controller.setProvisionMode(true)
        assertTrue(controller.state.value.provisionMode)

        controller.selectTheme(AlphaThemeMode.CrispLight)
        controller.selectNavigationMode(OobeNavigationMode.THREE_BUTTON)
        assertEquals("crisp_light" to "three_button", controller.buildProvisionResultExtras())

        assertTrue(controller.completeOnboarding(launchHome = false))
        assertTrue(prefs.completed)
        assertTrue(prefs.configuredFlag)
        assertTrue(prefs.upgradePromptedV1Flag)
        assertEquals(99_000L, prefs.completedAtMs)
        assertEquals("three_button", prefs.navMode)
        assertEquals(1, system.receiverDisabledCount)
        assertEquals(0, system.homeLaunchedCount)
    }

    @Test
    fun packageReplacedTriggersOneShotUpgradeGuardWithoutNaggingAfterSkip() {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter(
            userUnlocked = true,
            deviceProvisioned = true,
            userSetupComplete = true,
        )

        val firstLaunch = AlphaFirstBootReceiver.evaluateAndApplyTrigger(
            action = Intent.ACTION_MY_PACKAGE_REPLACED,
            prefs = prefs,
            systemAdapter = system,
            hasByokKey = false,
            liveSignedIn = false,
            liveInstalledLocalModel = false,
        )
        assertTrue(firstLaunch)
        assertTrue(prefs.upgradePromptedV1Flag)
        assertFalse(prefs.completed)
        assertEquals(0, system.receiverDisabledCount)

        val secondLaunchAfterSkip = AlphaFirstBootReceiver.evaluateAndApplyTrigger(
            action = Intent.ACTION_MY_PACKAGE_REPLACED,
            prefs = prefs,
            systemAdapter = system,
            hasByokKey = false,
            liveSignedIn = false,
            liveInstalledLocalModel = false,
        )
        assertFalse(secondLaunchAfterSkip)

        val unprovisionedPrefs = FakeOobePreferences()
        val unprovisionedSystem = FakeOobeSystemAdapter(
            userUnlocked = true,
            deviceProvisioned = false,
            userSetupComplete = false,
        )
        assertFalse(
            AlphaFirstBootReceiver.evaluateAndApplyTrigger(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                prefs = unprovisionedPrefs,
                systemAdapter = unprovisionedSystem,
                hasByokKey = false,
                liveSignedIn = false,
                liveInstalledLocalModel = false,
            ),
        )
        assertFalse(unprovisionedPrefs.upgradePromptedV1Flag)

        val configuredPrefs = FakeOobePreferences()
        val configuredSystem = FakeOobeSystemAdapter(
            userUnlocked = true,
            deviceProvisioned = true,
            userSetupComplete = true,
        )
        assertFalse(
            AlphaFirstBootReceiver.evaluateAndApplyTrigger(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                prefs = configuredPrefs,
                systemAdapter = configuredSystem,
                hasByokKey = false,
                liveSignedIn = true,
                liveInstalledLocalModel = false,
            ),
        )
        assertTrue(configuredPrefs.completed)
        assertTrue(configuredPrefs.upgradePromptedV1Flag)
        assertEquals(1, configuredSystem.receiverDisabledCount)
    }

    @Test
    fun accessibilitySimAndScreenLockHelpersFormatAndGuardUnavailableIntents() {
        val activeCarrier = OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = "T-Mobile",
            simReady = true,
            simLocked = false,
            esimSupported = true,
        )
        assertEquals("T-Mobile (Active)", activeCarrier.statusLabel)
        assertTrue(activeCarrier.simActive)

        val activeUnnamed = OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = "  ",
            simReady = true,
            simLocked = false,
            esimSupported = false,
        )
        assertEquals("SIM active", activeUnnamed.statusLabel)
        assertTrue(activeUnnamed.simActive)

        val locked = OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = null,
            simReady = false,
            simLocked = true,
            esimSupported = false,
        )
        assertEquals("SIM locked", locked.statusLabel)
        assertFalse(locked.simActive)

        val esimOnly = OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = null,
            simReady = false,
            simLocked = false,
            esimSupported = true,
        )
        assertEquals("eSIM ready to add", esimOnly.statusLabel)
        assertTrue(esimOnly.esimSupported)

        val none = OobeDeviceBasicsFormatter.formatSimStatus(
            activeCarrierName = null,
            simReady = false,
            simLocked = false,
            esimSupported = false,
        )
        assertEquals("No SIM detected", none.statusLabel)
        assertFalse(none.simActive)

        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter(
            accessibilitySettingsAvailable = false,
            simSettingsAvailable = false,
            screenLockSettingsAvailable = false,
            biometricEnrollAvailable = false,
        )
        val controller = OobeController(prefs, system)
        assertFalse(controller.openAccessibilitySettings())
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("accessibility"))
        assertFalse(controller.openSimSettings())
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("mobile network"))
        assertFalse(controller.openScreenLockSetup())
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("screen lock"))
        assertFalse(controller.openBiometricEnroll())
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("fingerprint"))
    }

    @Test
    fun observeConnectivityUpdatesWifiStateLiveAndStopsAfterDispose() {
        val prefs = FakeOobePreferences()
        val system = FakeOobeSystemAdapter()
        val controller = OobeController(preferences = prefs, systemAdapter = system)
        controller.start(AlphaThemeMode.InkDark)

        assertEquals("Not connected", controller.state.value.deviceBasics.wifiStatusLabel)
        assertFalse(controller.state.value.deviceBasics.wifiConnected)
        assertFalse(controller.state.value.deviceBasics.networkConnected)

        val dispose = controller.observeConnectivity()
        assertEquals(1, system.connectivityObserverCount)

        system.emitConnectivity(
            OobeDeviceBasicsFormatter.formatWifiStatus(
                wifiConnected = true,
                hasInternet = false,
                wifiSsid = null,
                cellularConnected = false,
                ethernetConnected = false,
            ),
        )
        assertEquals("Wi-Fi connected (limited)", controller.state.value.deviceBasics.wifiStatusLabel)
        assertTrue(controller.state.value.deviceBasics.wifiConnected)
        assertFalse(controller.state.value.deviceBasics.networkConnected)
        assertTrue(controller.state.value.deviceBasics.wifiLimited)
        assertEquals("English (United States)", controller.state.value.deviceBasics.languageLabel)
        assertEquals("America/Los_Angeles", controller.state.value.deviceBasics.timeZoneLabel)
        assertEquals("eSIM ready to add", controller.state.value.deviceBasics.simStatusLabel)

        system.emitConnectivity(
            OobeDeviceBasicsFormatter.formatWifiStatus(
                wifiConnected = true,
                hasInternet = true,
                wifiSsid = "<unknown ssid>",
                cellularConnected = false,
                ethernetConnected = false,
            ),
        )
        assertEquals("Connected via Wi-Fi", controller.state.value.deviceBasics.wifiStatusLabel)
        assertTrue(controller.state.value.deviceBasics.wifiConnected)
        assertTrue(controller.state.value.deviceBasics.networkConnected)
        assertFalse(controller.state.value.deviceBasics.wifiLimited)

        system.emitConnectivity(
            OobeDeviceBasicsFormatter.formatWifiStatus(
                wifiConnected = false,
                hasInternet = false,
                wifiSsid = null,
                cellularConnected = false,
                ethernetConnected = false,
            ),
        )
        assertEquals("Not connected", controller.state.value.deviceBasics.wifiStatusLabel)
        assertFalse(controller.state.value.deviceBasics.wifiConnected)
        assertFalse(controller.state.value.deviceBasics.networkConnected)
        assertFalse(controller.state.value.deviceBasics.wifiLimited)

        dispose()
        assertEquals(1, system.connectivityDisposedCount)

        system.emitConnectivity(
            OobeDeviceBasicsFormatter.formatWifiStatus(
                wifiConnected = true,
                hasInternet = true,
                wifiSsid = "\"AlphaLab\"",
                cellularConnected = false,
                ethernetConnected = false,
            ),
        )
        assertEquals("Not connected", controller.state.value.deviceBasics.wifiStatusLabel)
        assertFalse(controller.state.value.deviceBasics.wifiConnected)
        assertFalse(controller.state.value.deviceBasics.networkConnected)
    }
}
