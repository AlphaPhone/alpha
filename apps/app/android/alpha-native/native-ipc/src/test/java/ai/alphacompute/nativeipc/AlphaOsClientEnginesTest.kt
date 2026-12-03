package ai.alphacompute.nativeipc

import ai.alphacompute.control.ReversibleProfileController.SettingKey
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.notifications.NotificationPrivacyFilter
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
class AlphaOsClientEnginesTest {

    @Test
    fun reversibleProfilePreservesManualEditsDuringRestore() {
        val manager = ReversibleProfileManager()

        // Stage 1: pure dry-run preview does not mutate baseline values.
        val preview = manager.preview("recording")
        assertNotNull(preview)
        assertEquals(4, preview!!.changes.size)
        assertEquals("off", manager.currentValues()[SettingKey.DO_NOT_DISTURB])
        assertEquals("60", manager.currentValues()[SettingKey.SCREEN_TIMEOUT_SECONDS])

        // Stage 2: apply Recording Mode.
        val active = manager.apply("recording", nowMs = 1_000L)
        assertNotNull(active)
        assertEquals("alarms_only", manager.currentValues()[SettingKey.DO_NOT_DISTURB])
        assertEquals("600", manager.currentValues()[SettingKey.SCREEN_TIMEOUT_SECONDS])
        assertEquals("recording_pack", manager.currentValues()[SettingKey.HOME_SHORTCUTS])

        // Stage 3: user manually changes Do Not Disturb while Recording Mode is active.
        manager.applyManualEdit(SettingKey.DO_NOT_DISTURB, "total_silence")
        assertEquals("total_silence", manager.currentValues()[SettingKey.DO_NOT_DISTURB])

        // Stage 4: restore reverts untouched keys back to baseline while preserving manual DND edit.
        val restored = manager.restore()
        assertNotNull(restored)
        assertNull(manager.activeProfile())
        assertEquals("total_silence", manager.currentValues()[SettingKey.DO_NOT_DISTURB])
        assertEquals("disabled", manager.currentValues()[SettingKey.NOTIFICATION_SILENCE])
        assertEquals("60", manager.currentValues()[SettingKey.SCREEN_TIMEOUT_SECONDS])
        assertEquals("default", manager.currentValues()[SettingKey.HOME_SHORTCUTS])
        assertEquals(3, restored!!.restoredLabels.size)
        assertEquals(1, restored.preservedEditDescriptions.size)
        assertTrue(restored.preservedEditDescriptions.first().contains("Do Not Disturb"))
    }

    @Test
    fun sandboxedPlayEnforcesStrictThreeStepOrderAndZeroPrivilegedGrants() {
        assertTrue(SandboxedPlayStateMachine.isSandboxedPath("/data/app/~~abc/com.google.android.gms/base.apk"))
        assertFalse(SandboxedPlayStateMachine.isSandboxedPath("/system/priv-app/GmsCore/GmsCore.apk"))
        assertFalse(SandboxedPlayStateMachine.isSandboxedPath("/data/app/../system/priv-app/GmsCore.apk"))

        assertTrue(SandboxedPlayStateMachine.isValidNextInstallPackage(SandboxedPlayStateMachine.PACKAGE_GSF, emptySet()))
        assertFalse(SandboxedPlayStateMachine.isValidNextInstallPackage(SandboxedPlayStateMachine.PACKAGE_GMS, emptySet()))
        assertTrue(
            SandboxedPlayStateMachine.isValidNextInstallPackage(
                SandboxedPlayStateMachine.PACKAGE_GMS,
                setOf(SandboxedPlayStateMachine.PACKAGE_GSF),
            ),
        )

        val machine = SandboxedPlayStateMachine()
        assertEquals(PlayInstallPhase.IDLE, machine.currentState().phase)

        val step1 = machine.beginInstall()
        assertEquals(PlayInstallPhase.INSTALLING_GSF, step1.phase)
        assertEquals(PlayStepStatus.IN_PROGRESS, step1.steps[0].status)
        assertEquals(PlayStepStatus.PENDING, step1.steps[1].status)

        val step2 = machine.advanceInstallStep()
        assertEquals(PlayInstallPhase.INSTALLING_GMS, step2.phase)
        assertEquals(PlayStepStatus.INSTALLED, step2.steps[0].status)
        assertEquals(PlayStepStatus.IN_PROGRESS, step2.steps[1].status)

        val step3 = machine.advanceInstallStep()
        assertEquals(PlayInstallPhase.INSTALLING_STORE, step3.phase)
        assertEquals(PlayStepStatus.INSTALLED, step3.steps[1].status)
        assertEquals(PlayStepStatus.IN_PROGRESS, step3.steps[2].status)

        val done = machine.advanceInstallStep()
        assertEquals(PlayInstallPhase.INSTALLED, done.phase)
        assertEquals(0, done.privilegedGrantCount)
        assertEquals("/data/app", done.installPartition)
        assertTrue(done.steps.all { it.status == PlayStepStatus.INSTALLED })

        // Fail-closed detection if a privileged grant or bad order appears on device.
        val privViolation = machine.syncFromDevice(
            gsfInstalled = true,
            gmsInstalled = true,
            storeInstalled = true,
            privilegedGrantCount = 1,
        )
        assertEquals(PlayInstallPhase.FAILED, privViolation.phase)

        val orderViolation = machine.syncFromDevice(
            gsfInstalled = false,
            gmsInstalled = true,
            storeInstalled = false,
        )
        assertEquals(PlayInstallPhase.FAILED, orderViolation.phase)
    }

    @Test
    fun notificationPrivacyShieldFailsClosedOnOtpBankingCredentialsAndLockscreen() {
        val engine = NotificationPolicyEngine(deviceRamGb = 12.0)
        assertTrue(engine.currentState().meetsLocalModelRamGuardrail)

        // OTP code blocked fail-closed.
        val otp = engine.evaluateNotification(
            packageName = "ai.alphacompute.native.messages",
            title = "Security Alert",
            text = "Your verification code is 482910. Do not share this code.",
        )
        assertFalse(otp.allowed)
        assertEquals(NotificationPrivacyFilter.Sensitivity.OTP_CODE, otp.sensitivity)

        // Financial package blocked and cannot be opted back in.
        val bank = engine.evaluateNotification(
            packageName = "com.chase.sig.android",
            title = "Account alert",
            text = "Your statement is ready",
        )
        assertFalse(bank.allowed)
        engine.setAppSummarizeEnabled("com.chase.sig.android", true)
        val chasePolicy = engine.currentState().appPolicies.first { it.packageName == "com.chase.sig.android" }
        assertFalse(chasePolicy.summarizeEnabled)
        assertTrue(chasePolicy.lockedByPrivacyShield)

        // Password manager blocked.
        val cred = engine.evaluateNotification(
            packageName = "com.x8bit.bitwarden",
            title = "Vault",
            text = "Approve sign-in request",
        )
        assertFalse(cred.allowed)

        // Lockscreen private notification blocked while locked.
        val lockscreen = engine.evaluateNotification(
            packageName = "ai.alphacompute.native.messages",
            title = "Alex",
            text = "See you at 5pm",
            visibility = NotificationPrivacyFilter.VISIBILITY_PRIVATE,
            deviceLocked = true,
        )
        assertFalse(lockscreen.allowed)
        assertEquals(NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE, lockscreen.sensitivity)

        // Normal message allowed until owner toggles app off.
        val normal = engine.evaluateNotification(
            packageName = "ai.alphacompute.native.messages",
            title = "Alex",
            text = "Want to grab coffee after standup?",
        )
        assertTrue(normal.allowed)

        engine.setAppSummarizeEnabled("ai.alphacompute.native.messages", false)
        val optedOut = engine.evaluateNotification(
            packageName = "ai.alphacompute.native.messages",
            title = "Alex",
            text = "Want to grab coffee after standup?",
        )
        assertFalse(optedOut.allowed)
        assertEquals(NotificationPrivacyFilter.Sensitivity.OPTED_OUT, optedOut.sensitivity)
    }

    @Test
    fun themeOverlayControllerRollsBackAtomicallyOnRroActivationFailure() {
        val storeMap = mutableMapOf<String, String>()
        val calls = mutableListOf<String>()
        var failPackage: String? = null

        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported(): Boolean = true
            override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean {
                calls.add(overlayPackage)
                return overlayPackage != failPackage
            }
        }
        val store = object : AlphaThemeOverlayController.KeyValueStore {
            override fun getString(key: String, defaultValue: String): String = storeMap[key] ?: defaultValue
            override fun putString(key: String, value: String) {
                storeMap[key] = value
            }
        }

        val controller = AlphaThemeOverlayController(backend, store)
        assertEquals(AlphaThemeMode.MaterialYou, controller.currentState().activeThemeMode)

        // Apply Ink Dark cleanly across all 4 targets.
        val ink = controller.selectTheme(AlphaThemeMode.InkDark)
        assertEquals(AlphaThemeMode.InkDark, ink.activeThemeMode)
        assertEquals(4, calls.size)

        // Fail on Tokyo Night launcher3 (3rd target) -> must roll back systemui & framework to Ink Dark.
        calls.clear()
        failPackage = "ai.alphacompute.alpha.theme.tokyonight.launcher3"
        val afterFailure = controller.selectTheme(AlphaThemeMode.TokyoNight)
        assertEquals(AlphaThemeMode.InkDark, afterFailure.activeThemeMode)
        assertEquals(
            listOf(
                "ai.alphacompute.alpha.theme.tokyonight.framework",
                "ai.alphacompute.alpha.theme.tokyonight.systemui",
                "ai.alphacompute.alpha.theme.tokyonight.launcher3",
                "ai.alphacompute.alpha.theme.inkdark.systemui",
                "ai.alphacompute.alpha.theme.inkdark.framework",
            ),
            calls,
        )
    }

    @Test
    fun alphaOsClientDrivesPlayInstallThemeSwitchAndProfileFlowOverStateFlow() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = AlphaOsClient(
            context = null,
            dispatcher = dispatcher,
            playStepDelayMs = 10L,
        )
        try {
            assertEquals(AlphaThemeMode.MaterialYou, client.state.value.themes.activeThemeMode)

            // Live theme + navigation switch.
            client.selectThemeMode(AlphaThemeMode.TokyoNight)
            client.selectNavPolicyMode(NavPolicyMode.FOCUSED_HOME_BACK)
            assertEquals(AlphaThemeMode.TokyoNight, client.state.value.themes.activeThemeMode)
            assertEquals(NavPolicyMode.FOCUSED_HOME_BACK, client.state.value.themes.activeNavMode)

            // 1-tap Sandboxed Play 3-step coroutine progression.
            client.startSandboxedPlayInstall()
            assertEquals(PlayInstallPhase.INSTALLING_GSF, client.state.value.sandboxedPlay.phase)
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.INSTALLED, client.state.value.sandboxedPlay.phase)
            assertEquals(0, client.state.value.sandboxedPlay.privilegedGrantCount)

            client.uninstallSandboxedPlay()
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.IDLE, client.state.value.sandboxedPlay.phase)

            // Reversible profile flow through AlphaOsClient.
            client.previewProfile("focus")
            assertNotNull(client.state.value.phoneUse.previewingProfile)
            client.applyProfile("focus")
            assertEquals("focus", client.state.value.phoneUse.activeProfile?.profileId)
            client.applyManualProfileEdit(SettingKey.DO_NOT_DISTURB, "total_silence")
            client.restoreActiveProfile()
            assertNull(client.state.value.phoneUse.activeProfile)
            assertEquals(
                "total_silence",
                client.state.value.phoneUse.currentSettingValues[SettingKey.DO_NOT_DISTURB],
            )
            assertEquals(1, client.state.value.phoneUse.lastRestoreSummary?.preservedEditDescriptions?.size)
        } finally {
            client.close()
        }
    }
}
