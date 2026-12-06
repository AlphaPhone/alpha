package ai.alphacompute.nativeipc

import ai.alphacompute.control.AvfTerminalBridge
import ai.alphacompute.control.ReversibleProfileController.SettingKey
import ai.alphacompute.control.ReversibleProfileController.SettingStore
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.notifications.NotificationPrivacyFilter
import ai.alphacompute.playbridge.AlphaPlayBridge
import ai.alphacompute.playbridge.SandboxedPlayPolicy
import android.content.pm.ApplicationInfo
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
    fun hybridAndroidSettingStoreReadsLiveOsValuesAndFallsBackCleanlyWhenWriteDenied() {
        val osValues = mutableMapOf(
            SettingKey.DO_NOT_DISTURB to "off",
            SettingKey.SCREEN_TIMEOUT_SECONDS to "120",
            SettingKey.MEDIA_VOLUME to "7",
            SettingKey.NOTIFICATION_SILENCE to "disabled",
            SettingKey.HOME_SHORTCUTS to "default",
        )
        // Simulate stock Android where NotificationManager/Settings.System refuse ungranted writes,
        // while Alpha-owned SharedPreferences keys succeed directly.
        val fakeAndroidStore = object : SettingStore {
            override fun read(key: SettingKey?): String? = osValues[key]
            override fun write(key: SettingKey?, value: String?): Boolean {
                if (key == SettingKey.NOTIFICATION_SILENCE || key == SettingKey.HOME_SHORTCUTS) {
                    if (value == null) osValues.remove(key) else osValues[key] = value
                    return true
                }
                return false
            }
        }

        val hybrid = ReversibleProfileManager.HybridAndroidSettingStore(fakeAndroidStore)
        val manager = ReversibleProfileManager(settingStore = hybrid, isLiveAndroidStore = true)

        assertEquals("120", manager.currentValues()[SettingKey.SCREEN_TIMEOUT_SECONDS])
        assertEquals("7", manager.currentValues()[SettingKey.MEDIA_VOLUME])

        manager.apply("recording", nowMs = 5_000L)
        assertEquals("alarms_only", manager.currentValues()[SettingKey.DO_NOT_DISTURB])
        assertEquals("600", manager.currentValues()[SettingKey.SCREEN_TIMEOUT_SECONDS])
        // Alpha-owned pref wrote directly into the real store.
        assertEquals("recording_pack", osValues[SettingKey.HOME_SHORTCUTS])
        assertEquals("enabled", osValues[SettingKey.NOTIFICATION_SILENCE])

        manager.applyManualEdit(SettingKey.SCREEN_TIMEOUT_SECONDS, "300")
        val restored = manager.restore()
        assertNotNull(restored)
        assertEquals("300", manager.currentValues()[SettingKey.SCREEN_TIMEOUT_SECONDS])
        assertEquals("off", manager.currentValues()[SettingKey.DO_NOT_DISTURB])
        assertEquals("default", osValues[SettingKey.HOME_SHORTCUTS])
        assertEquals(1, restored!!.preservedEditDescriptions.size)
    }

    @Test
    fun sandboxedPlayEnforcesPartitionFlagSystemChecksAndPhase1Audit() {
        assertEquals(
            "ai.alphacompute.playinstaller.IAlphaPlayInstaller",
            SandboxedPlayStateMachine.INSTALLER_BINDER_DESCRIPTOR,
        )
        assertTrue(
            SandboxedPlayStateMachine.isUnprivilegedDataAppPackage(
                sourceDir = "/data/app/~~abc/com.google.android.gms/base.apk",
                applicationFlags = 0,
            ),
        )
        assertFalse(
            SandboxedPlayStateMachine.isUnprivilegedDataAppPackage(
                sourceDir = "/data/app/~~abc/com.google.android.gms/base.apk",
                applicationFlags = ApplicationInfo.FLAG_SYSTEM,
            ),
        )
        assertFalse(
            SandboxedPlayStateMachine.isUnprivilegedDataAppPackage(
                sourceDir = "/data/app/~~abc/com.google.android.gms/base.apk",
                applicationFlags = ApplicationInfo.FLAG_UPDATED_SYSTEM_APP,
            ),
        )
        assertFalse(
            SandboxedPlayStateMachine.isUnprivilegedDataAppPackage(
                sourceDir = "/system_ext/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk",
                applicationFlags = 0,
            ),
        )
        assertFalse(
            SandboxedPlayStateMachine.isSandboxedPath("/data/app/../system/priv-app/GmsCore.apk"),
        )

        assertTrue(SandboxedPlayStateMachine.isValidNextInstallPackage(SandboxedPlayStateMachine.PACKAGE_GSF, emptySet()))
        assertFalse(SandboxedPlayStateMachine.isValidNextInstallPackage(SandboxedPlayStateMachine.PACKAGE_GMS, emptySet()))
        assertTrue(
            SandboxedPlayStateMachine.isValidNextInstallPackage(
                SandboxedPlayStateMachine.PACKAGE_GMS,
                setOf(SandboxedPlayStateMachine.PACKAGE_GSF),
            ),
        )

        // Stock Android audit (GmsCompat absent, GMS preinstalled in /system_ext) reports real count
        // cleanly without throwing and keeps interactive /data/app flow usable.
        val stockAudit = SandboxedPlayPolicy.auditSandbox(
            false,
            false,
            SandboxedPlayPolicy.PackageInspection(
                SandboxedPlayPolicy.PACKAGE_GSF, true, 1L, "/system_ext/priv-app/GSF/GSF.apk",
                true, false, true, false, listOf(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_SHA256),
            ),
            SandboxedPlayPolicy.PackageInspection(
                SandboxedPlayPolicy.PACKAGE_GMS, true, 1L, "/product/priv-app/GMS/GMS.apk",
                true, false, true, false, listOf(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_SHA256),
            ),
            SandboxedPlayPolicy.PackageInspection.absent(SandboxedPlayPolicy.PACKAGE_VENDING),
        )
        val machine = SandboxedPlayStateMachine()
        val stockSynced = machine.syncFromAlphaPlayAudit(stockAudit)
        assertTrue(stockSynced.usingStockRomPreview)
        assertEquals(2, stockSynced.systemInstalledGoogleCount)
        assertEquals(PlayInstallPhase.IDLE, stockSynced.phase)
        assertTrue(stockSynced.liveDeviceAuditSummary.contains("2/3"))

        // Strict 3-step progression GSF -> GMS -> Play Store -> INSTALLED.
        val step1 = machine.beginInstall()
        assertEquals(PlayInstallPhase.INSTALLING_GSF, step1.phase)
        assertEquals(PlayStepStatus.IN_PROGRESS, step1.steps[0].status)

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

        // Fail-closed detection on Alpha ROM (GmsCompat present) when privileged grant or bad order appears.
        val privViolation = machine.syncFromDevice(
            gsfInstalled = true,
            gmsInstalled = true,
            storeInstalled = true,
            privilegedGrantCount = 1,
        )
        assertEquals(PlayInstallPhase.FAILED, privViolation.phase)
        assertFalse(privViolation.usingStockRomPreview)

        val orderViolation = machine.syncFromDevice(
            gsfInstalled = false,
            gmsInstalled = true,
            storeInstalled = false,
        )
        assertEquals(PlayInstallPhase.FAILED, orderViolation.phase)
    }

    @Test
    fun ramGuardrailCalculationAndInstalledAppsPrivacyShieldClassification() {
        assertEquals(3.0, NotificationPolicyEngine.bytesToRamGb(3L * 1024L * 1024L * 1024L), 0.01)
        assertEquals(7.2, NotificationPolicyEngine.bytesToRamGb(7_682_899_968L), 0.01)
        assertEquals(8.0, NotificationPolicyEngine.bytesToRamGb(8L * 1024L * 1024L * 1024L), 0.01)
        assertEquals(12.0, NotificationPolicyEngine.bytesToRamGb(12L * 1024L * 1024L * 1024L), 0.01)
        assertFalse(NotificationPolicyEngine.meetsLocalModelRamGuardrail(3.0))
        assertFalse(NotificationPolicyEngine.meetsLocalModelRamGuardrail(6.0))
        assertTrue(NotificationPolicyEngine.meetsLocalModelRamGuardrail(7.0))
        assertTrue(NotificationPolicyEngine.meetsLocalModelRamGuardrail(7.2))
        assertTrue(NotificationPolicyEngine.meetsLocalModelRamGuardrail(8.0))
        assertTrue(NotificationPolicyEngine.meetsLocalModelRamGuardrail(12.0))

        val ram6Gb = NotificationPolicyEngine(deviceRamGb = 6.0, prefs = InMemorySettingsPreferenceStore())
        assertFalse(ram6Gb.currentState().meetsLocalModelRamGuardrail)
        assertEquals(NotificationSummaryMode.CLOUD_ONLY, ram6Gb.currentState().mode)

        val ram72Gb = NotificationPolicyEngine(deviceRamGb = 7.2, prefs = InMemorySettingsPreferenceStore())
        assertTrue(ram72Gb.currentState().meetsLocalModelRamGuardrail)
        assertEquals(NotificationSummaryMode.HYBRID, ram72Gb.currentState().mode)

        val prefs = InMemorySettingsPreferenceStore()
        val engine = NotificationPolicyEngine(deviceRamGb = 3.0, prefs = prefs)
        assertFalse(engine.currentState().meetsLocalModelRamGuardrail)
        assertEquals(NotificationSummaryMode.CLOUD_ONLY, engine.currentState().mode)
        assertEquals(3.0, engine.currentState().deviceRamGb, 0.01)

        // Discover real installed packages from PackageManager including a banking app and normal apps.
        val updated = engine.updateInstalledApps(
            listOf(
                InstalledAppDescriptor("ai.alphacompute.native.messages", "Messages", "User app"),
                InstalledAppDescriptor("com.android.chrome", "Chrome", "System app"),
                InstalledAppDescriptor("com.chase.sig.android", "Chase Mobile", "User app"),
                InstalledAppDescriptor("com.x8bit.bitwarden", "Bitwarden", "User app"),
            ),
        )
        assertTrue(updated.livePackagesDiscovered)
        assertEquals(4, updated.installedUserAppsCount)

        // Sensitive packages stay locked fail-closed even if toggled on.
        val chase = updated.appPolicies.first { it.packageName == "com.chase.sig.android" }
        assertTrue(chase.lockedByPrivacyShield)
        assertFalse(chase.summarizeEnabled)
        engine.setAppSummarizeEnabled("com.chase.sig.android", true)
        assertFalse(engine.currentState().appPolicies.first { it.packageName == "com.chase.sig.android" }.summarizeEnabled)

        // OTP code blocked fail-closed.
        val otp = engine.evaluateNotification(
            packageName = "ai.alphacompute.native.messages",
            title = "Security Alert",
            text = "Your verification code is 482910. Do not share this code.",
        )
        assertFalse(otp.allowed)
        assertEquals(NotificationPrivacyFilter.Sensitivity.OTP_CODE, otp.sensitivity)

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

        // Opting out Chrome persists durably across NotificationPolicyEngine re-instantiation.
        engine.setAppSummarizeEnabled("com.android.chrome", false)
        engine.setShadeSummariesEnabled(false)
        engine.setSummaryMode(NotificationSummaryMode.LOCAL_ONLY)

        val reloaded = NotificationPolicyEngine(
            deviceRamGb = 8.0,
            prefs = prefs,
            initialApps = listOf(
                InstalledAppDescriptor("ai.alphacompute.native.messages", "Messages", "User app"),
                InstalledAppDescriptor("com.android.chrome", "Chrome", "System app"),
            ),
        )
        assertFalse(reloaded.currentState().shadeSummariesEnabled)
        assertEquals(NotificationSummaryMode.LOCAL_ONLY, reloaded.currentState().mode)
        assertFalse(reloaded.currentState().appPolicies.first { it.packageName == "com.android.chrome" }.summarizeEnabled)
        assertTrue(reloaded.currentState().appPolicies.first { it.packageName == "ai.alphacompute.native.messages" }.summarizeEnabled)
    }

    @Test
    fun themeOverlayControllerDelegatesAtomicRollbackToPhase1AlphaThemeBridge() {
        val storeMap = mutableMapOf<String, String>()
        val calls = mutableListOf<String>()
        var failPackage: String? = null

        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported(): Boolean = true
            override fun isOverlayEnabled(overlayPackage: String): Boolean = true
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

        // Apply Ink Dark cleanly across all 4 targets via Phase 1 AlphaThemeBridge.
        val ink = controller.selectTheme(AlphaThemeMode.InkDark)
        assertEquals(AlphaThemeMode.InkDark, ink.activeThemeMode)
        assertEquals(4, ink.activeSystemOverlayCount)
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
    fun alphaOsClientPersistsThemeNavExecutionModeAndNotificationsAcrossProcessRestart() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sharedPrefs = InMemorySettingsPreferenceStore()

        val client1 = AlphaOsClient(
            context = null,
            prefsStore = sharedPrefs,
            dispatcher = dispatcher,
            playStepDelayMs = 10L,
            detectedRamGbOverride = 3.0,
        )
        try {
            assertEquals(AlphaThemeMode.MaterialYou, client1.state.value.themes.activeThemeMode)
            assertEquals(3.0, client1.state.value.notifications.deviceRamGb, 0.01)
            assertFalse(client1.state.value.notifications.meetsLocalModelRamGuardrail)

            // Mutate preferences across all subsystems.
            client1.selectThemeMode(AlphaThemeMode.TokyoNight)
            client1.selectNavPolicyMode(NavPolicyMode.FOCUSED_HOME_BACK)
            client1.setExecutionMode(PhoneUseExecutionMode.FOREGROUND)
            client1.setSmartBundlesEnabled(false)
            client1.setNotificationSummaryMode(NotificationSummaryMode.LOCAL_ONLY)

            // 1-tap Sandboxed Play 3-step coroutine progression + uninstall.
            client1.startSandboxedPlayInstall()
            assertEquals(PlayInstallPhase.INSTALLING_GSF, client1.state.value.sandboxedPlay.phase)
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.INSTALLED, client1.state.value.sandboxedPlay.phase)
            assertEquals(0, client1.state.value.sandboxedPlay.privilegedGrantCount)
            client1.uninstallSandboxedPlay()
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.IDLE, client1.state.value.sandboxedPlay.phase)
        } finally {
            client1.close()
        }

        // Simulate `am force-stop` by instantiating a brand-new AlphaOsClient over the same prefs store.
        val client2 = AlphaOsClient(
            context = null,
            prefsStore = sharedPrefs,
            dispatcher = dispatcher,
            playStepDelayMs = 10L,
            detectedRamGbOverride = 8.0,
        )
        try {
            assertEquals(AlphaThemeMode.TokyoNight, client2.state.value.themes.activeThemeMode)
            assertEquals(NavPolicyMode.FOCUSED_HOME_BACK, client2.state.value.themes.activeNavMode)
            assertEquals(PhoneUseExecutionMode.FOREGROUND, client2.state.value.phoneUse.executionMode)
            assertFalse(client2.state.value.notifications.smartBundlesEnabled)
            assertEquals(NotificationSummaryMode.LOCAL_ONLY, client2.state.value.notifications.mode)
            assertTrue(client2.state.value.notifications.meetsLocalModelRamGuardrail)
            assertEquals(AlphaPlayBridge.INSTALLER_BINDER_DESCRIPTOR, client2.state.value.sandboxedPlay.installerBinderDescriptor)
        } finally {
            client2.close()
        }
    }

    @Test
    fun alphaOsClientProbesAvfTerminalAndEvictsLocalLlmBeforeLaunchOnEightGb() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val order = mutableListOf<String>()
        val env = object : AvfTerminalBridge.Environment {
            override fun sdkInt(): Int = 36
            override fun hasVirtualizationFeature(): Boolean = true
            override fun vmCapabilities(): Int =
                AvfTerminalBridge.CAPABILITY_PROTECTED_VM or AvfTerminalBridge.CAPABILITY_NON_PROTECTED_VM
            override fun hasKvmDevice(): Boolean = true
            override fun systemProperty(key: String): String = ""
            override fun probePackage(packageName: String): AvfTerminalBridge.PackageProbe =
                AvfTerminalBridge.PackageProbe(true, true, true)
            override fun memorySnapshot(): AvfTerminalBridge.MemorySnapshot =
                AvfTerminalBridge.MemorySnapshot(8_192L, 2_414L, false, 512L)
            override fun startTerminalActivity(): Boolean {
                order.add("start_terminal")
                return true
            }
            override fun openDeveloperOptions(): Boolean {
                order.add("open_dev_options")
                return true
            }
        }
        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            avfBridge = AvfTerminalBridge(env),
            onEvictLocalLlm = {
                order.add("evict_local_llm")
                true
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
            detectedRamGbOverride = 8.0,
        )
        try {
            assertEquals("ready", client.state.value.avfTerminal.availability)
            assertTrue(client.state.value.avfTerminal.protectedVmSupported)
            assertTrue(client.state.value.avfTerminal.requiresLocalLlmEviction)

            client.launchLinuxTerminal()
            advanceUntilIdle()
            assertEquals(listOf("evict_local_llm", "start_terminal"), order)
            assertTrue(client.state.value.avfTerminal.lastEvictedBeforeLaunch)
            assertEquals(
                "Released local Gemma weights and launched Linux Terminal",
                client.state.value.avfTerminal.lastLaunchMessage,
            )
        } finally {
            client.close()
        }

        order.clear()
        val unboundClient = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            avfBridge = AvfTerminalBridge(env),
            onEvictLocalLlm = null,
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
            detectedRamGbOverride = 8.0,
        )
        try {
            unboundClient.launchLinuxTerminal()
            advanceUntilIdle()
            assertEquals(listOf("start_terminal"), order)
            assertFalse(unboundClient.state.value.avfTerminal.lastEvictedBeforeLaunch)
            assertEquals(
                "Launched Linux Terminal (could not confirm local Gemma eviction)",
                unboundClient.state.value.avfTerminal.lastLaunchMessage,
            )
        } finally {
            unboundClient.close()
        }

        order.clear()
        val failedEvictClient = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            avfBridge = AvfTerminalBridge(env),
            onEvictLocalLlm = {
                order.add("evict_failed")
                false
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
            detectedRamGbOverride = 8.0,
        )
        try {
            failedEvictClient.launchLinuxTerminal()
            advanceUntilIdle()
            assertEquals(listOf("evict_failed", "start_terminal"), order)
            assertFalse(failedEvictClient.state.value.avfTerminal.lastEvictedBeforeLaunch)
            assertEquals(
                "Launched Linux Terminal (could not confirm local Gemma eviction)",
                failedEvictClient.state.value.avfTerminal.lastLaunchMessage,
            )
        } finally {
            failedEvictClient.close()
        }
    }
}
