package ai.alphacompute.nativeipc

import ai.alphacompute.control.AppFunctionsBridge
import ai.alphacompute.control.AvfTerminalBridge
import ai.alphacompute.control.ReversibleProfileController.InMemorySettingStore
import ai.alphacompute.control.ReversibleProfileController.SettingKey
import ai.alphacompute.control.ReversibleProfileController.SettingStore
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.notifications.NotificationPrivacyFilter
import ai.alphacompute.playbridge.AlphaPlayBridge
import ai.alphacompute.playbridge.SandboxedPlayPolicy
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
    fun phoneUseListsOnlyVerifiedLiveActionsAndClearsThemOnFailedRefresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = AlphaOsClient(dispatcher = dispatcher, ioDispatcher = dispatcher)
        fun phone() = client.state.value.phoneUse
        fun action(id: String, enabled: Boolean) = AppFunctionsBridge.FunctionSchema(
            id, "org.mozilla.firefox", "", "", "", "", enabled, emptyList(),
        )
        try {
            assertFalse(phone().appFunctionsAvailable)
            assertTrue(phone().discoveredFunctions.isEmpty())
            assertFalse(phone().controlTierLabel.contains("AppFunctions"))
            client.refreshAppFunctions { AppFunctionsBridge.DiscoveryOutcome.success(36, "", emptyList()) }
            advanceUntilIdle()
            assertTrue(phone().appFunctionsAvailable)
            assertTrue(phone().discoveredFunctions.isEmpty())
            assertFalse(phone().controlTierLabel.contains("AppFunctions"))

            client.refreshAppFunctions {
                AppFunctionsBridge.DiscoveryOutcome.success(36, "", listOf(action("open", true), action("remove", false)))
            }
            advanceUntilIdle()
            assertEquals(listOf("open"), phone().discoveredFunctions.map { it.displayName })
            assertTrue(phone().controlTierLabel.contains("AppFunctions"))
            client.refreshAppFunctions { AppFunctionsBridge.DiscoveryOutcome.refused("APP_FUNCTIONS_DENIED", 36, "") }
            assertTrue(phone().discoveredFunctions.isEmpty())
            advanceUntilIdle()
            assertFalse(phone().appFunctionsAvailable)
            assertFalse(phone().controlTierLabel.contains("AppFunctions"))

            var superseded = false
            client.refreshAppFunctions {
                superseded = true
                AppFunctionsBridge.DiscoveryOutcome.success(36, "", listOf(action("stale", true)))
            }
            client.refreshAppFunctions { throw SecurityException() }
            advanceUntilIdle()
            assertFalse(superseded)
            assertFalse(phone().appFunctionsAvailable)
            assertTrue(phone().discoveredFunctions.isEmpty())
        } finally {
            client.close()
        }
    }

    @Test
    fun accessibilityStartsUnconfirmedAndRejectsUnrelatedServices() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = AlphaOsClient(dispatcher = dispatcher, ioDispatcher = dispatcher)
        assertFalse(client.state.value.phoneUse.accessibilityActive)
        client.setAccessibilityEnabled(true)
        advanceUntilIdle()
        assertFalse(client.state.value.phoneUse.accessibilityActive)
        assertFalse(client.state.value.phoneUse.controlTierLabel.contains("Accessibility"))
        client.close()

        val pkg = "ai.alphacompute.alphaphone"
        val service = "ai.alphacompute.control.AlphaAccessibilityService"
        assertTrue(AlphaOsClient.isCoreAccessibilityService(pkg, service))
        assertFalse(AlphaOsClient.isCoreAccessibilityService("other", service))
        assertFalse(AlphaOsClient.isCoreAccessibilityService(pkg, "${service}2"))
        assertFalse(AlphaOsClient.isCoreAccessibilityService(pkg, null))
    }

    @Test
    fun accessibilityReportsOnlyAndroidReadbackIncludingRejectedAndDelayedChanges() = runTest {
        assertTrue(AlphaOsClient.accessibilityAfter(null, { true }) { error("no user action") })
        assertFalse(AlphaOsClient.accessibilityAfter(true, { false }) { false })
        assertTrue(AlphaOsClient.accessibilityAfter(false, { true }) { throw SecurityException() })
        assertFalse(AlphaOsClient.accessibilityAfter(true, { throw SecurityException() }) { true })
        assertFalse(AlphaOsClient.accessibilityAfter(true, { false }) { true })
        assertTrue(AlphaOsClient.accessibilityAfter(false, { true }) { true })
        var polls = 0
        var writes = 0
        assertTrue(AlphaOsClient.accessibilityAfter(true, { ++polls == 3 }) { ++writes == 1 })
        assertEquals(3, polls)
        assertEquals(1, writes)
        assertFalse(AlphaOsClient.accessibilityAfter(false, { false }) { true })
    }

    // spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
    @Test
    fun reversibleProfilePreservesManualEditsDuringRestore() {
        val store = InMemorySettingStore(ReversibleProfileManager.defaultBaselineSettings())
        val manager = ReversibleProfileManager(store)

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
        assertTrue(store.write(SettingKey.DO_NOT_DISTURB, "total_silence"))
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

    // spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
    @Test
    fun phoneUseShowsDeniedProfileWritesAndRetriesOnlyTheRemainingKeys() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dnd = SettingKey.DO_NOT_DISTURB
        val timeout = SettingKey.SCREEN_TIMEOUT_SECONDS
        val silence = SettingKey.NOTIFICATION_SILENCE
        val shortcuts = SettingKey.HOME_SHORTCUTS
        val osValues = ReversibleProfileManager.defaultBaselineSettings().toMutableMap()
        osValues[timeout] = "120"
        osValues[SettingKey.MEDIA_VOLUME] = "7"
        val refused = mutableSetOf(dnd, timeout)
        val store = object : SettingStore {
            override fun read(key: SettingKey?): String? = osValues[key]
            override fun write(key: SettingKey?, value: String?): Boolean {
                if (key == null || key in refused) return false
                if (value == null) osValues.remove(key) else osValues[key] = value
                return true
            }
        }
        val client = AlphaOsClient(
            profileManager = ReversibleProfileManager(store, isLiveAndroidStore = true),
            dispatcher = dispatcher, ioDispatcher = dispatcher,
        )
        fun phone() = client.state.value.phoneUse
        try {
            assertEquals("120", phone().currentSettingValues[timeout])
            assertEquals("7", phone().currentSettingValues[SettingKey.MEDIA_VOLUME])
            client.applyProfile("recording")
            val receipt = requireNotNull(phone().activeProfile)
            assertEquals(2, receipt.appliedKeyCount)
            assertEquals(setOf(dnd, timeout), phone().profileChange?.failedKeys?.toSet())
            assertEquals("off", phone().currentSettingValues[dnd])
            assertEquals("120", phone().currentSettingValues[timeout])
            assertEquals("recording_pack", osValues[shortcuts])
            assertEquals("enabled", osValues[silence])
            assertNull(client.previewProfile("focus", onlyWhenClosed = false))
            client.applyProfile("focus")
            assertEquals(receipt, phone().activeProfile)

            osValues[timeout] = "300"
            refused.clear()
            refused.add(silence)
            client.restoreActiveProfile()
            assertEquals(receipt.receiptId, phone().activeProfile?.receiptId)
            assertEquals(listOf(silence), phone().profileChange?.failedKeys)
            assertEquals("300", phone().currentSettingValues[timeout])
            assertEquals("off", phone().currentSettingValues[dnd])
            assertEquals("default", osValues[shortcuts])
            osValues[shortcuts] = "recording_pack"
            refused.clear()
            client.restoreActiveProfile()
            assertNull(phone().activeProfile)
            assertEquals("recording_pack", osValues[shortcuts])
            assertEquals("disabled", osValues[silence])
            val summary = phone().profileChange as ProfileRestoreSummary
            assertEquals(2, summary.restoredLabels.size)
            assertTrue(summary.failedKeys.isEmpty())

            refused.addAll(listOf(dnd, silence))
            client.applyProfile("focus")
            assertNull(phone().activeProfile)
            assertEquals(setOf(dnd, silence), phone().profileChange?.failedKeys?.toSet())
            refused.clear()
            osValues[dnd] = "priority"
            osValues[silence] = "enabled"
            client.applyProfile("focus")
            assertNull(phone().activeProfile)
            assertTrue(requireNotNull(phone().profileChange).failedKeys.isEmpty())

            osValues.remove(dnd)
            client.applyProfile("focus")
            assertNull(phone().activeProfile)
            assertEquals(listOf(dnd), phone().profileChange?.failedKeys)
            assertFalse(osValues.containsKey(dnd))
            osValues[dnd] = "off"
            client.applyProfile("focus")
            val focus = requireNotNull(phone().activeProfile)
            osValues.remove(dnd)
            client.restoreActiveProfile()
            assertEquals(focus.receiptId, phone().activeProfile?.receiptId)
            assertEquals(listOf(dnd), phone().profileChange?.failedKeys)
            osValues[dnd] = "total_silence"
            client.restoreActiveProfile()
            assertNull(phone().activeProfile)
            assertEquals("total_silence", osValues[dnd])
            assertEquals(1, (phone().profileChange as ProfileRestoreSummary).preservedEditDescriptions.size)
        } finally {
            client.close()
        }
    }

    @Test
    fun sandboxedPlayEnforcesPartitionFlagSystemChecksAndPlayBridgeAudit() {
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

        assertFalse(SandboxedPlayStateMachine.isValidNextInstallPackage("com.google.android.gsf", emptySet()))
        assertTrue(SandboxedPlayStateMachine.isValidNextInstallPackage(SandboxedPlayStateMachine.PACKAGE_GMS, emptySet()))
        assertTrue(
            SandboxedPlayStateMachine.isValidNextInstallPackage(
                SandboxedPlayStateMachine.PACKAGE_VENDING,
                setOf(SandboxedPlayStateMachine.PACKAGE_GMS),
            ),
        )

        // Stock Android audit (GmsCompat absent, GMS preinstalled in /system_ext) reports real count
        // cleanly without throwing and keeps interactive /data/app flow usable.
        val stockAudit = SandboxedPlayPolicy.auditSandbox(
            false,
            false,
            SandboxedPlayPolicy.PackageInspection(
                SandboxedPlayPolicy.PACKAGE_GMS, true, 1L, "/product/priv-app/GMS/GMS.apk",
                true, false, true, false, listOf(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_SHA256),
            ),
            SandboxedPlayPolicy.PackageInspection.absent(SandboxedPlayPolicy.PACKAGE_VENDING),
        )
        val machine = SandboxedPlayStateMachine()
        val stockSynced = machine.syncFromAlphaPlayAudit(stockAudit)
        assertTrue(stockSynced.usingStockRomPreview)
        assertEquals(1, stockSynced.systemInstalledGoogleCount)
        assertEquals(PlayInstallPhase.IDLE, stockSynced.phase)
        assertTrue(stockSynced.liveDeviceAuditSummary.contains("1/2"))

        val step1 = machine.beginInstall()
        assertEquals(PlayInstallPhase.INSTALLING_GMS, step1.phase)
        assertEquals(PlayStepStatus.IN_PROGRESS, step1.steps[0].status)
        assertEquals(SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER, step1.steps.map { it.packageName })
        assertEquals(listOf(1, 2), step1.steps.map { it.stepIndex })

        val step2 = machine.advanceInstallStep()
        assertEquals(PlayInstallPhase.INSTALLING_STORE, step2.phase)
        assertEquals(PlayStepStatus.INSTALLED, step2.steps[0].status)
        assertEquals(PlayStepStatus.IN_PROGRESS, step2.steps[1].status)

        val done = machine.advanceInstallStep()
        assertEquals(PlayInstallPhase.INSTALLED, done.phase)
        assertEquals(0, done.privilegedGrantCount)
        assertEquals("/data/app", done.installPartition)
        assertTrue(done.steps.all { it.status == PlayStepStatus.INSTALLED })

        // Fail-closed detection on Alpha ROM (GmsCompat present) when privileged grant or bad order appears.
        val privViolation = machine.syncFromDevice(
            gmsInstalled = true,
            storeInstalled = true,
            privilegedGrantCount = 1,
        )
        assertEquals(PlayInstallPhase.FAILED, privViolation.phase)
        assertFalse(privViolation.usingStockRomPreview)

        val orderViolation = machine.syncFromDevice(
            gmsInstalled = false,
            storeInstalled = true,
        )
        assertEquals(PlayInstallPhase.FAILED, orderViolation.phase)
    }

    // spec/app/notices/collection.md, "Story: Let Alpha see my notifications"
    @Test
    fun appDiscoveryKeepsLargeListsAndRetainsOptOutAcrossEmptyOrStaleRefresh() {
        val prefs = InMemorySettingsPreferenceStore()
        val engine = NotificationPolicyEngine(prefs = prefs)
        assertTrue(engine.currentState().appPolicies.isEmpty())
        assertFalse(engine.currentState().livePackagesDiscovered)
        val apps = List(83) { InstalledAppDescriptor("org.example.app$it", "Same name") }
        val target = apps.last().packageName
        val loaded = engine.updateInstalledApps(apps + apps.reversed())
        assertEquals(83, loaded.installedUserAppsCount)
        assertEquals(apps.map { it.packageName }.sorted(), loaded.appPolicies.map { it.packageName })
        engine.setAppSummarizeEnabled(target, false)
        val refreshing = engine.beginAppDiscovery()
        assertFalse(refreshing.livePackagesDiscovered)
        assertEquals(loaded.appPolicies.map { it.packageName }, refreshing.appPolicies.map { it.packageName })
        engine.setSmartBundlesEnabled(false)
        engine.setAppSummarizeEnabled(target, true)
        assertFalse(engine.evaluateNotification(target, "Updates", "Hello").allowed)
        val empty = engine.updateInstalledApps(emptyList())
        assertTrue(empty.appPolicies.isEmpty())
        assertEquals(0, empty.installedUserAppsCount)
        assertFalse(empty.livePackagesDiscovered)
        engine.setAppSummarizeEnabled(target, true)
        assertFalse(engine.evaluateNotification(target, "Updates", "Hello").allowed)
        val restored = NotificationPolicyEngine(prefs = prefs, initialApps = apps.reversed())
        assertFalse(restored.currentState().appPolicies.single { it.packageName == target }.summarizeEnabled)
        restored.setShadeSummariesEnabled(false)
        assertFalse(restored.evaluateNotification(apps.first().packageName, "Updates", "Hello").allowed)
        restored.setAppSummarizeEnabled(target, true)
        restored.setShadeSummariesEnabled(true)
        assertFalse(restored.evaluateNotification(target, "Updates", "Hello").allowed)
        restored.setAppSummarizeEnabled(target, true)
        assertTrue(restored.evaluateNotification(target, "Updates", "Hello").allowed)
    }

    // spec/app/notices/collection.md, "Story: Let Alpha see my notifications"
    @Test
    fun notificationChangesKeepExclusionsFromAnotherSettingsWindow() {
        val prefs = InMemorySettingsPreferenceStore()
        val chat = InstalledAppDescriptor("org.example.chat", "Chat")
        val news = InstalledAppDescriptor("org.example.news", "News")
        val first = NotificationPolicyEngine(prefs = prefs, initialApps = listOf(chat, news))
        val second = NotificationPolicyEngine(prefs = prefs, initialApps = listOf(news))

        first.setAppSummarizeEnabled(chat.packageName, false)
        second.setAppSummarizeEnabled(news.packageName, false)
        assertFalse(first.evaluateNotification(news.packageName, "Updates", "Hello").allowed)
        assertFalse(second.evaluateNotification(chat.packageName, "Updates", "Hello").allowed)
        assertFalse(second.evaluateNotification("org.example.\u200Bchat", "Updates", "Hello").allowed)
        val restored = NotificationPolicyEngine(prefs = prefs, initialApps = listOf(chat, news))
        assertTrue(restored.currentState().appPolicies.none { it.summarizeEnabled })
        second.setAppSummarizeEnabled(news.packageName, true)
        val refreshed = first.updateInstalledApps(listOf(chat, news))
        assertEquals(listOf(news.packageName), refreshed.appPolicies.filter { it.summarizeEnabled }.map { it.packageName })
    }

    // spec/app/notices/collection.md, "Story: Let Alpha see my notifications"
    @Test
    fun staleNotificationPageCannotUndoAnExclusionWhenSummariesAreOff() {
        val prefs = InMemorySettingsPreferenceStore()
        val app = InstalledAppDescriptor("org.example.news", "News")
        val first = NotificationPolicyEngine(prefs = prefs, initialApps = listOf(app))
        first.setAppSummarizeEnabled(app.packageName, false)
        val second = NotificationPolicyEngine(prefs = prefs, initialApps = listOf(app))
        first.setSmartBundlesEnabled(false)
        first.setShadeSummariesEnabled(false)

        val staleAttempt = second.setAppSummarizeEnabled(app.packageName, true)
        assertFalse(staleAttempt.shadeSummariesEnabled)
        assertFalse(staleAttempt.appPolicies.single().summarizeEnabled)
        assertFalse(second.evaluateNotification("org.example.chat", "Updates", "Hello").allowed)
        assertFalse(second.updateInstalledApps(emptyList()).smartBundlesEnabled)
        first.setShadeSummariesEnabled(true)
        val resumed = second.updateInstalledApps(listOf(app))
        assertTrue(resumed.shadeSummariesEnabled)
        assertFalse(resumed.appPolicies.single().summarizeEnabled)
    }

    // spec/app/notices/collection.md, "Story: Let Alpha see my notifications"
    @Test
    fun failedNotificationSaveRestoresTheOptOutBeforeAnotherEditCanPublishIt() {
        val store = InMemorySettingsPreferenceStore()
        val chat = InstalledAppDescriptor("org.example.chat", "Chat")
        val news = InstalledAppDescriptor("org.example.news", "News")
        val key = SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES
        store.putStringSet(key, setOf(chat.packageName))
        val failing = object : SettingsPreferenceStore by store {
            override fun putStringSet(key: String, values: Set<String>) {
                commitPreference(store.getStringSet(key), values) {
                    store.putStringSet(key, it)
                    // SharedPreferences updates its memory even on a failed disk write.
                    chat.packageName in it
                }
            }
        }
        val engine = NotificationPolicyEngine(prefs = failing, initialApps = listOf(chat, news))
        val rejected = engine.setAppSummarizeEnabled(chat.packageName, true)
        assertNotNull(rejected.preferenceError)
        assertFalse(rejected.appPolicies.single { it.packageName == chat.packageName }.summarizeEnabled)
        assertFalse(engine.evaluateNotification(chat.packageName, "Updates", "Hello").allowed)
        assertNull(engine.setAppSummarizeEnabled(news.packageName, false).preferenceError)
        assertEquals(setOf(chat.packageName, news.packageName), store.getStringSet(key))
    }

    // spec/app/notices/collection.md, "Story: Let Alpha see my notifications"
    @Test
    fun unreadableNotificationChoicesDoNotEnableOrOverwriteSummaries() {
        val store = InMemorySettingsPreferenceStore()
        val app = InstalledAppDescriptor("org.example.chat", "Chat")
        val broken = object : SettingsPreferenceStore by store {
            override fun getStringSet(key: String, defaultValue: Set<String>): Set<String> = error("unavailable")
        }
        val engine = NotificationPolicyEngine(prefs = broken, initialApps = listOf(app))
        assertFalse(engine.currentState().shadeSummariesEnabled)
        assertNotNull(engine.setSmartBundlesEnabled(false).preferenceError)
        assertTrue(store.getBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, true))
        assertFalse(engine.evaluateNotification(app.packageName, "Updates", "Hello").allowed)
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
    fun appearanceReportsEnabledPackagesAndRejectsAStaleOrFailedConfirmation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemorySettingsPreferenceStore()
        val mode = AlphaThemeMode.InkDark
        prefs.putString(AlphaThemeOverlayController.KEY_THEME_MODE, mode.id)
        val active = mutableSetOf<String>()
        var fail = false
        var unreadable = false
        var supported = true
        var duringRead: (() -> Unit)? = null
        var attempts = 0
        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported(): Boolean = supported
            override fun isOverlayEnabled(overlayPackage: String): Boolean? {
                val hook = duringRead
                duringRead = null
                hook?.invoke()
                return if (unreadable) null else overlayPackage in active
            }
            override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean {
                attempts++
                return !fail
            }
        }
        val controller = AlphaThemeOverlayController(backend, prefs)
        val client = AlphaOsClient(
            prefsStore = prefs, themeController = controller, dispatcher = dispatcher, ioDispatcher = dispatcher,
        )
        try {
            val saved = client.state.value.themes
            assertEquals(0, saved.activeSystemOverlayCount)
            assertEquals(4, saved.rroTargets.size)
            assertTrue(saved.rroTargets.none { it.activeOnSystem })
            assertEquals("Ink Dark is set for Alpha apps only.", saved.appearanceNotice)
            assertEquals(0, attempts)
            assertFalse(client.selectThemeMode(mode, localOnly = true))
            assertEquals(0, attempts)
            assertFalse(client.selectThemeMode(mode))
            assertEquals(4, attempts)
            active.add(saved.rroTargets.first().overlayPackage)
            client.refreshAppearance()
            advanceUntilIdle()
            assertEquals(1, client.state.value.themes.activeSystemOverlayCount)
            assertEquals("Only part of Android uses Ink Dark.", client.state.value.themes.appearanceNotice)
            assertEquals(4, attempts)
            active.addAll(saved.rroTargets.map { it.overlayPackage })
            assertTrue(client.selectThemeMode(mode))
            assertNull(client.state.value.themes.appearanceNotice)
            fail = true
            assertFalse(client.selectThemeMode(mode))
            assertEquals(mode, client.state.value.themes.failedTheme)
            assertTrue(client.state.value.themes.appearanceNotice.orEmpty().contains("Couldn’t apply"))
            fail = false
            unreadable = true
            assertFalse(client.selectThemeMode(mode))
            assertEquals("Couldn’t check the system theme.", client.state.value.themes.appearanceNotice)
            unreadable = false

            val before = attempts
            duringRead = { assertFalse(client.selectThemeMode(AlphaThemeMode.MaterialYou)) }
            client.refreshAppearance()
            advanceUntilIdle()
            val dynamic = client.state.value.themes
            assertEquals(AlphaThemeMode.MaterialYou, dynamic.activeThemeMode)
            assertTrue(dynamic.customSystemThemeRemains)
            assertNotNull(dynamic.appearanceNotice)
            assertEquals(0, dynamic.activeSystemOverlayCount)
            assertEquals(before, attempts)
            active.clear()
            client.refreshAppearance()
            advanceUntilIdle()
            assertNull(client.state.value.themes.appearanceNotice)
            assertTrue(client.selectThemeMode(AlphaThemeMode.MaterialYou))
            supported = false
            assertTrue(client.selectThemeMode(mode, localOnly = true))
            assertEquals("Ink Dark is set for Alpha apps only.", client.state.value.themes.appearanceNotice)
            assertEquals(before, attempts)
        } finally {
            client.close()
        }
    }

    @Test
    fun themeOverlayControllerDelegatesAtomicRollbackToAlphaThemeBridge() {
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

        // Apply Ink Dark cleanly across all 4 targets via AlphaThemeBridge.
        val ink = controller.selectTheme(AlphaThemeMode.InkDark)
        assertEquals(AlphaThemeMode.InkDark, ink.activeThemeMode)
        assertEquals(4, ink.activeSystemOverlayCount)
        assertEquals(4, calls.size)

        // Fail on Tokyo Night launcher3 (3rd target) -> must roll back systemui & framework to Ink Dark.
        calls.clear()
        failPackage = "ai.alphacompute.alpha.theme.tokyonight.launcher3"
        val afterFailure = controller.selectTheme(AlphaThemeMode.TokyoNight)
        assertEquals(AlphaThemeMode.InkDark, afterFailure.activeThemeMode)
        assertEquals(AlphaThemeMode.TokyoNight, afterFailure.failedTheme)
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
    fun reviewedAppearancePrecheckBlocksUnsupportedOrStaleOverlayTransitionsWithoutMutation() {
        val prefs = InMemorySettingsPreferenceStore()
        val notified = mutableListOf<AlphaThemeMode>()
        val enabled = mutableSetOf<String>()
        var supported = false
        var unreadable = false
        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported(): Boolean = supported
            override fun isOverlayEnabled(overlayPackage: String): Boolean? =
                if (unreadable) null else overlayPackage in enabled
            override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean {
                val suffix = overlayPackage.substringAfterLast('.')
                enabled.removeAll { it.endsWith(".$suffix") }
                enabled.add(overlayPackage)
                return true
            }
        }
        val controller = AlphaThemeOverlayController(backend, prefs, themeBridge = null) { notified.add(it) }

        assertFalse(controller.canApplyReviewedAppearance(AlphaThemeMode.CrispLight))
        assertFalse(controller.applyReviewedAppearance(AlphaThemeMode.CrispLight))
        assertEquals(AlphaThemeMode.MaterialYou.id, prefs.getString(AlphaThemeOverlayController.KEY_THEME_MODE, AlphaThemeMode.MaterialYou.id))
        assertTrue(notified.isEmpty())

        supported = true
        assertTrue(controller.canApplyReviewedAppearance(AlphaThemeMode.InkDark))
        assertTrue(controller.applyReviewedAppearance(AlphaThemeMode.InkDark))
        assertEquals(AlphaThemeMode.InkDark.id, prefs.getString(AlphaThemeOverlayController.KEY_THEME_MODE, ""))
        assertEquals(listOf(AlphaThemeMode.InkDark), notified)

        assertFalse(controller.canApplyReviewedAppearance(AlphaThemeMode.MaterialYou))
        assertFalse(controller.applyReviewedAppearance(AlphaThemeMode.MaterialYou))
        assertEquals(AlphaThemeMode.InkDark.id, prefs.getString(AlphaThemeOverlayController.KEY_THEME_MODE, ""))
        assertEquals(listOf(AlphaThemeMode.InkDark), notified)

        unreadable = true
        assertFalse(controller.canApplyReviewedAppearance(AlphaThemeMode.CrispLight))
        assertFalse(controller.applyReviewedAppearance(AlphaThemeMode.CrispLight))
        assertEquals(AlphaThemeMode.InkDark.id, prefs.getString(AlphaThemeOverlayController.KEY_THEME_MODE, ""))
        unreadable = false

        enabled.clear()
        assertTrue(controller.canApplyReviewedAppearance(AlphaThemeMode.MaterialYou))
        assertTrue(controller.applyReviewedAppearance(AlphaThemeMode.MaterialYou))
        assertEquals(AlphaThemeMode.MaterialYou.id, prefs.getString(AlphaThemeOverlayController.KEY_THEME_MODE, ""))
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
            assertEquals(PlayInstallPhase.INSTALLING_GMS, client1.state.value.sandboxedPlay.phase)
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

            val status = client.refreshAvfTerminal()
            advanceUntilIdle()
            assertEquals(client.state.value.avfTerminal, status.await())
            assertTrue(order.isEmpty())

            client.launchLinuxTerminal()
            advanceUntilIdle()
            assertEquals(listOf("evict_local_llm", "start_terminal"), order)
            assertTrue(client.state.value.avfTerminal.lastEvictedBeforeLaunch)
            assertEquals(
                "Released local model weights and launched Linux Terminal",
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
                "Launched Linux Terminal (could not confirm local model eviction)",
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
                "Launched Linux Terminal (could not confirm local model eviction)",
                failedEvictClient.state.value.avfTerminal.lastLaunchMessage,
            )
        } finally {
            failedEvictClient.close()
        }
    }

    @Test
    fun alphaOsClientManagesLinuxBridgeLifecycleAndRedactsSecrets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val commands = mutableListOf<String>()
        val scriptBody = "#!/bin/sh\nset -eu\nprintf '%s\\n' '{\"ok\":true}'\n"
        val tokenInitial = "tok_initial_1234567890abcdef"
        val tokenRotated = "tok_rotated_fedcba0987654321"
        var running = false
        var currentToken = tokenInitial
        var duringScriptRead: () -> Unit = {}

        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onLifecycleCommand = { command ->
                commands.add(command)
                when (command) {
                    AlphaOsClient.CMD_LINUX_BRIDGE_STATUS -> if (running) {
                        """{"ok":true,"running":true,"port":41234,"baseUrl":"http://127.0.0.1:41234","cliAsset":"alpha-cli.sh","cliAvailable":true}"""
                    } else {
                        """{"ok":true,"running":false,"port":0,"baseUrl":null,"cliAsset":"alpha-cli.sh","cliAvailable":true}"""
                    }
                    AlphaOsClient.CMD_LINUX_BRIDGE_START -> {
                        running = true
                        currentToken = tokenInitial
                        """{"ok":true,"running":true,"port":41234,"baseUrl":"http://127.0.0.1:41234","bearerToken":"$currentToken"}"""
                    }
                    AlphaOsClient.CMD_LINUX_BRIDGE_ROTATE_TOKEN -> {
                        currentToken = tokenRotated
                        """{"ok":true,"running":true,"port":41234,"baseUrl":"http://127.0.0.1:41234","bearerToken":"$currentToken"}"""
                    }
                    AlphaOsClient.CMD_LINUX_BRIDGE_CLI_SCRIPT -> {
                        duringScriptRead()
                        val escaped = scriptBody.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                        """{"ok":true,"asset":"alpha-cli.sh","script":"$escaped"}"""
                    }
                    AlphaOsClient.CMD_LINUX_BRIDGE_STOP -> {
                        running = false
                        """{"ok":true,"running":false,"port":0,"baseUrl":null,"cliAsset":"alpha-cli.sh","cliAvailable":true}"""
                    }
                    else -> """{"ok":false,"code":"UNKNOWN"}"""
                }
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            assertFalse(client.state.value.linuxBridge.running)
            assertFalse(client.state.value.linuxBridge.hasSessionToken)

            val status = requireNotNull(client.refreshLinuxBridgeStatus())
            assertNull(client.refreshLinuxBridgeStatus())
            advanceUntilIdle()
            assertEquals(client.state.value.linuxBridge, status.await())
            assertTrue(client.state.value.linuxBridge.brokerConnected)
            assertFalse(client.state.value.linuxBridge.running)
            assertTrue(client.state.value.linuxBridge.cliAvailable)

            client.startLinuxBridge()
            advanceUntilIdle()
            val started = client.state.value.linuxBridge
            assertTrue(started.running)
            assertEquals(41234, started.port)
            assertEquals("http://127.0.0.1:41234", started.baseUrl)
            assertTrue(started.hasSessionToken)
            assertFalse(started.toString().contains(tokenInitial))

            client.rotateLinuxBridgeToken()
            advanceUntilIdle()
            val rotated = client.state.value.linuxBridge
            assertTrue(rotated.running)
            assertTrue(rotated.hasSessionToken)
            assertFalse(rotated.toString().contains(tokenRotated))

            val setup = client.prepareLinuxBridgeSetupCommand()
            assertTrue(setup.ok)
            assertNotNull(setup.command)
            val cmd = setup.command!!
            assertTrue(cmd.contains("umask 077"))
            assertTrue(cmd.contains("chmod 600"))
            assertTrue(cmd.contains("http://127.0.0.1:41234"))
            assertTrue(cmd.contains(tokenRotated))
            assertFalse(cmd.contains(tokenInitial))
            val expectedEncoded = Base64.getEncoder().encodeToString(scriptBody.toByteArray(StandardCharsets.UTF_8))
            assertTrue(cmd.contains(expectedEncoded))
            assertFalse(setup.toString().contains(tokenRotated))
            assertFalse(setup.toString().contains(expectedEncoded))

            duringScriptRead = client::stopLinuxBridge
            val retired = client.prepareLinuxBridgeSetupCommand()
            assertFalse(retired.ok)
            assertNull(retired.command)
            advanceUntilIdle()
            val stopped = client.state.value.linuxBridge
            assertFalse(stopped.running)
            assertEquals(0, stopped.port)
            assertNull(stopped.baseUrl)
            assertFalse(stopped.hasSessionToken)
            assertEquals(
                listOf(
                    AlphaOsClient.CMD_LINUX_BRIDGE_STATUS,
                    AlphaOsClient.CMD_LINUX_BRIDGE_START,
                    AlphaOsClient.CMD_LINUX_BRIDGE_ROTATE_TOKEN,
                    AlphaOsClient.CMD_LINUX_BRIDGE_CLI_SCRIPT,
                    AlphaOsClient.CMD_LINUX_BRIDGE_CLI_SCRIPT,
                    AlphaOsClient.CMD_LINUX_BRIDGE_STOP,
                ),
                commands,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun linuxOwnerChangesRetirePendingReadsAndCredentialsFromOtherEndpoints() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var port = 41234
        var urlPort = port
        val commands = mutableListOf<String>()
        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onLifecycleCommand = { command ->
                commands += command
                when (command) {
                    AlphaOsClient.CMD_LINUX_BRIDGE_STOP -> """{"ok":true,"running":false}"""
                    else -> """{"ok":true,"running":true,"port":$port,"baseUrl":"http://127.0.0.1:$urlPort","bearerToken":"test_token"}"""
                }
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            client.startLinuxBridge()
            advanceUntilIdle()
            assertTrue(client.state.value.linuxBridge.hasSessionToken)
            port++
            urlPort = port
            val changed = requireNotNull(client.refreshLinuxBridgeStatus()).await()
            assertEquals(port, changed?.port)
            assertFalse(requireNotNull(changed).hasSessionToken)
            assertNull(client.prepareLinuxBridgeSetupCommand().command)
            val pending = requireNotNull(client.refreshLinuxBridgeStatus())
            client.rotateLinuxBridgeToken()
            advanceUntilIdle()
            assertTrue(pending.isCancelled)
            assertTrue(client.state.value.linuxBridge.hasSessionToken)
            val skipped = requireNotNull(client.refreshLinuxBridgeStatus())
            client.stopLinuxBridge()
            advanceUntilIdle()
            assertTrue(skipped.isCancelled)
            assertEquals(AlphaOsClient.CMD_LINUX_BRIDGE_STOP, commands.last())
            assertFalse(client.state.value.linuxBridge.running)
            urlPort++
            client.startLinuxBridge()
            advanceUntilIdle()
            assertFalse(client.state.value.linuxBridge.hasSessionToken)
            assertNull(requireNotNull(client.refreshLinuxBridgeStatus()).await())
        } finally {
            client.close()
        }
    }

    @Test
    fun lateLinuxSessionReplyCannotPublishCredentialsAfterClientClose() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        lateinit var client: AlphaOsClient
        client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onLifecycleCommand = {
                client.close()
                """{"ok":true,"running":true,"port":41234,"baseUrl":"http://127.0.0.1:41234","bearerToken":"retired_token"}"""
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        client.startLinuxBridge()
        advanceUntilIdle()
        assertFalse(client.state.value.linuxBridge.hasSessionToken)
        assertFalse(client.state.value.linuxBridge.running)
        assertNull(client.prepareLinuxBridgeSetupCommand().command)
    }

    @Test
    fun alphaOsClientLinuxBridgeFailsClosedWhenDisconnectedDeniedOrMalformed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        val unbound = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            val avf = unbound.refreshAvfTerminal()
            val disconnected = requireNotNull(unbound.refreshLinuxBridgeStatus())
            advanceUntilIdle()
            assertNull(avf.await())
            assertNull(disconnected.await())
            assertFalse(unbound.state.value.linuxBridge.brokerConnected)
            assertFalse(unbound.state.value.linuxBridge.running)
            assertEquals("Resident agent service is disconnected.", unbound.state.value.linuxBridge.errorMessage)
            val setup = unbound.prepareLinuxBridgeSetupCommand()
            assertFalse(setup.ok)
            assertNull(setup.command)
        } finally {
            unbound.close()
        }

        val denied = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onLifecycleCommand = { throw SecurityException("caller uid not authorized") },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            denied.startLinuxBridge()
            advanceUntilIdle()
            assertFalse(denied.state.value.linuxBridge.running)
            assertEquals("Alpha Core denied Linux bridge access.", denied.state.value.linuxBridge.errorMessage)
        } finally {
            denied.close()
        }

        val preRunning = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onLifecycleCommand = { command ->
                when (command) {
                    AlphaOsClient.CMD_LINUX_BRIDGE_STATUS ->
                        """{"ok":true,"running":true,"port":45555,"baseUrl":"http://127.0.0.1:45555","cliAsset":"alpha-cli.sh","cliAvailable":true}"""
                    AlphaOsClient.CMD_LINUX_BRIDGE_ROTATE_TOKEN ->
                        """{"ok":false,"code":"NOT_RUNNING","error":"Linux loopback bridge is not running"}"""
                    else -> null
                }
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            preRunning.refreshLinuxBridgeStatus()
            advanceUntilIdle()
            assertTrue(preRunning.state.value.linuxBridge.running)
            assertFalse(preRunning.state.value.linuxBridge.hasSessionToken)
            val setupBeforeRotate = preRunning.prepareLinuxBridgeSetupCommand()
            assertFalse(setupBeforeRotate.ok)
            assertTrue(setupBeforeRotate.errorMessage!!.contains("Rotate token"))

            preRunning.rotateLinuxBridgeToken()
            advanceUntilIdle()
            assertFalse(preRunning.state.value.linuxBridge.running)
            assertFalse(preRunning.state.value.linuxBridge.hasSessionToken)
            assertEquals("Linux loopback bridge is not running", preRunning.state.value.linuxBridge.errorMessage)
        } finally {
            preRunning.close()
        }

        val nonLoopback = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onLifecycleCommand = { command ->
                when (command) {
                    AlphaOsClient.CMD_LINUX_BRIDGE_STATUS ->
                        """{"ok":true,"running":true,"port":8080,"baseUrl":"http://192.168.1.10:8080","cliAsset":"alpha-cli.sh","cliAvailable":true}"""
                    AlphaOsClient.CMD_LINUX_BRIDGE_START ->
                        """{"ok":true,"running":true,"port":8080,"baseUrl":"http://192.168.1.10:8080","bearerToken":"valid_tok_123"}"""
                    else -> null
                }
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            val invalid = requireNotNull(nonLoopback.refreshLinuxBridgeStatus())
            advanceUntilIdle()
            assertNull(invalid.await())
            assertFalse(nonLoopback.state.value.linuxBridge.running)
            assertNull(nonLoopback.state.value.linuxBridge.baseUrl)
            assertEquals("Rejected non-loopback bridge endpoint.", nonLoopback.state.value.linuxBridge.errorMessage)

            nonLoopback.startLinuxBridge()
            advanceUntilIdle()
            assertFalse(nonLoopback.state.value.linuxBridge.running)
            assertFalse(nonLoopback.state.value.linuxBridge.hasSessionToken)
            assertEquals("Received malformed loopback bridge session.", nonLoopback.state.value.linuxBridge.errorMessage)
        } finally {
            nonLoopback.close()
        }
    }

    @Test
    fun linuxBridgeSetupCommandRejectsUnsafeInputs() {
        assertTrue(LinuxBridgeSetupCommand.isValidLoopbackUrl("http://127.0.0.1:41234"))
        assertTrue(LinuxBridgeSetupCommand.isValidLoopbackUrl("http://localhost:8080"))
        assertFalse(LinuxBridgeSetupCommand.isValidLoopbackUrl("http://10.0.0.1:8080"))
        assertFalse(LinuxBridgeSetupCommand.isValidLoopbackUrl("https://127.0.0.1:8080"))
        assertFalse(LinuxBridgeSetupCommand.isValidLoopbackUrl("http://127.0.0.1:0"))
        assertFalse(LinuxBridgeSetupCommand.isValidLoopbackUrl("http://127.0.0.1:70000"))
        assertFalse(LinuxBridgeSetupCommand.isValidLoopbackUrl("http://127.0.0.1:8080/path"))

        assertTrue(LinuxBridgeSetupCommand.isValidBearerToken("abcXYZ_0123-456.789"))
        assertFalse(LinuxBridgeSetupCommand.isValidBearerToken(""))
        assertFalse(LinuxBridgeSetupCommand.isValidBearerToken("tok'injection"))
        assertFalse(LinuxBridgeSetupCommand.isValidBearerToken("tok with space"))
        assertFalse(LinuxBridgeSetupCommand.isValidBearerToken("tok;rm -rf /"))

        val badUrl = LinuxBridgeSetupCommand.build("http://10.0.0.5:8080", "valid_tok", "#!/bin/sh\necho ok\n")
        assertFalse(badUrl.ok)
        assertNull(badUrl.command)

        val badToken = LinuxBridgeSetupCommand.build("http://127.0.0.1:8080", "bad'token", "#!/bin/sh\necho ok\n")
        assertFalse(badToken.ok)
        assertNull(badToken.command)

        val badScript = LinuxBridgeSetupCommand.build("http://127.0.0.1:8080", "valid_tok", "not a shell script")
        assertFalse(badScript.ok)
        assertNull(badScript.command)
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test
    fun localAiJsonParserParsesCoreStatusProgressAndFormatting() {
        val emptyEnv = LocalAiJsonParser.parseEnvelope("")
        assertTrue(emptyEnv is LocalAiJsonParser.PluginEnvelope.Failure)
        val badEnv = LocalAiJsonParser.parseEnvelope("{broken")
        assertTrue(badEnv is LocalAiJsonParser.PluginEnvelope.Failure)
        val errEnv = LocalAiJsonParser.parseEnvelope("""{"ok":false,"error":"METERED_NETWORK_REQUIRED","message":"Connect to Wi-Fi"}""")
        assertTrue(errEnv is LocalAiJsonParser.PluginEnvelope.Failure)
        assertEquals(LocalAiJsonParser.ERROR_METERED_NETWORK, (errEnv as LocalAiJsonParser.PluginEnvelope.Failure).code)
        assertEquals("Connect to Wi-Fi", errEnv.message)

        val rawStatus = """
            {
              "ok": true,
              "result": {
                "mode": "local",
                "activeModelId": "gemma-4-e2b-it-q4",
                "activeStatus": "ready",
                "engineAvailable": true,
                "metered": false,
                "deviceRamMb": 7326,
                "availableRamMb": 2950,
                "lowMemory": false,
                "constrainedRamDevice": true,
                "freeDiskMb": 42000,
                "ramTier": "standard",
                "lastEvictionReason": "avf_terminal_launch",
                "lastEvictionAtMs": 1765000000000,
                "models": [
                  {
                    "id": "gemma-4-e2b-it-q4",
                    "displayName": "Gemma 4 E2B",
                    "family": "gemma",
                    "role": "chat",
                    "sizeBytes": 1932735283,
                    "minRamMb": 6144,
                    "contextLength": 8192,
                    "recommended": true,
                    "description": "Fast on-device multimodal assistant model.",
                    "installPhase": "installed",
                    "installed": true,
                    "active": true,
                    "downloadedBytes": 1932735283,
                    "percent": 100,
                    "installedOptionalArtifacts": ["mtp", "vision"],
                    "fit": {
                      "fits": true,
                      "fitsRam": true,
                      "fitsDisk": true,
                      "ramTier": "standard",
                      "reason": "Ready for standard memory profile (8192 token context)",
                      "recommendedContextTokens": 8192
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val okEnv = LocalAiJsonParser.parseEnvelope(rawStatus) as LocalAiJsonParser.PluginEnvelope.Ok
        val state = requireNotNull(LocalAiJsonParser.parseStatusPayload(okEnv.result))
        assertTrue(state.brokerConnected)
        assertTrue(state.loaded)
        assertEquals(LocalAiMode.LOCAL, state.mode)
        assertEquals("gemma-4-e2b-it-q4", state.activeModelId)
        assertEquals("ready", state.activeStatus)
        assertTrue(state.engineAvailable)
        assertEquals(7326L, state.deviceRamMb)
        assertEquals(2950L, state.availableRamMb)
        assertTrue(state.constrainedRamDevice)
        assertEquals("avf_terminal_launch", state.lastEvictionReason)
        assertEquals(1, state.models.size)
        val model = state.models.single()
        assertTrue(model.installed)
        assertTrue(model.active)
        assertEquals(listOf("mtp", "vision"), model.installedOptionalArtifacts)
        assertEquals(8192, model.fit.recommendedContextTokens)

        val catalog = okEnv.result.getJSONArray("models")
        catalog.getJSONObject(0).remove("installedOptionalArtifacts")
        catalog.put(
            org.json.JSONObject(
                """{"id":"gemma-4-e2b-it-q4-vision","role":"vision","sizeBytes":557368096,"installPhase":"absent"}""",
            ),
        )
        val withVision = requireNotNull(LocalAiJsonParser.parseStatusPayload(okEnv.result))
        val installing = LocalAiJsonParser.applyDownloadProgress(
            withVision,
            requireNotNull(
                LocalAiJsonParser.parseDownloadProgress(
                    """{"modelId":"gemma-4-e2b-it-q4-vision","phase":"downloading","downloadedBytes":278684048,"totalBytes":557368096,"percent":50}""",
                ),
            ),
        )
        val companion = installing.models.single { it.isDownloading }
        assertFalse(companion.isChatModel)
        assertEquals(557368096L, companion.sizeBytes)
        assertEquals(50, companion.percent)
        assertEquals(withVision.activeModel, installing.activeModel)
        assertEquals(model.id, installing.models.single { it.isChatModel && it.active }.id)

        val unknownMode = org.json.JSONObject("""{"mode":"auto","models":[]}""")
        assertNull(LocalAiJsonParser.parseStatusPayload(unknownMode))
        val missingModels = org.json.JSONObject("""{"mode":"local"}""")
        assertNull(LocalAiJsonParser.parseStatusPayload(missingModels))

        val progress = requireNotNull(
            LocalAiJsonParser.parseDownloadProgress(
                """{"modelId":"gemma-4-e2b-it-q4","phase":"downloading","downloadedBytes":966367641,"totalBytes":1932735283,"percent":50}""",
            ),
        )
        val downloading = LocalAiJsonParser.applyDownloadProgress(
            state.copy(models = listOf(model.copy(installed = false, active = false, installPhase = "absent", percent = 0))),
            progress,
        )
        assertEquals("downloading", downloading.models.single().installPhase)
        assertEquals(50, downloading.models.single().percent)

        val paused = LocalAiJsonParser.applyDownloadProgress(
            downloading,
            requireNotNull(
                LocalAiJsonParser.parseDownloadProgress(
                    """{"modelId":"gemma-4-e2b-it-q4","phase":"cancelled","downloadedBytes":966367641,"totalBytes":1932735283,"percent":50}""",
                ),
            ),
        )
        assertEquals("partial", paused.models.single().installPhase)
        assertTrue(paused.models.single().isPartial)
        assertEquals("Download paused. Partial file kept for resume.", paused.statusMessage)
        val empty = LocalAiJsonParser.applyDownloadProgress(
            downloading,
            progress.copy(phase = "cancelled", downloadedBytes = 0L, percent = 0),
        )
        assertEquals("absent", empty.models.single().installPhase)
        assertEquals("Download cancelled.", empty.statusMessage)

        assertEquals("1.80 GB", LocalAiJsonParser.formatBytes(1932735283L))
        assertEquals("512 MB", LocalAiJsonParser.formatBytes(512L * 1024L * 1024L))
        assertEquals("7.2 GB", LocalAiJsonParser.formatMegabytes(7326L))
        assertEquals("512 MB", LocalAiJsonParser.formatMegabytes(512L))
    }

    @Test
    fun alphaOsClientManagesLocalAiOverPlatformBrokerAndHandlesMeteredAndLiveProgress() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val calls = mutableListOf<Pair<String, String>>()
        var currentMode = "cloud"
        var installed = false
        var active = false
        var installPhase = "absent"
        var percent = 0
        var downloadedBytes = 0L
        var evictedCount = 0

        fun statusEnvelope(): String = """
            {
              "ok": true,
              "result": {
                "mode": "$currentMode",
                "activeModelId": "gemma-4-e2b-it-q4",
                "activeStatus": "${if (active) "ready" else "idle"}",
                "loaded": $active,
                "engineAvailable": true,
                "metered": true,
                "deviceRamMb": 7326,
                "availableRamMb": 3100,
                "lowMemory": false,
                "constrainedRamDevice": true,
                "freeDiskMb": 32000,
                "ramTier": "standard",
                "models": [
                  {
                    "id": "gemma-4-e2b-it-q4",
                    "displayName": "Gemma 4 E2B",
                    "family": "gemma",
                    "role": "chat",
                    "sizeBytes": 1000000000,
                    "minRamMb": 6144,
                    "contextLength": 8192,
                    "recommended": true,
                    "description": "Default local model.",
                    "installPhase": "$installPhase",
                    "installed": $installed,
                    "active": $active,
                    "downloadedBytes": $downloadedBytes,
                    "percent": $percent,
                    "installedOptionalArtifacts": [],
                    "fit": {
                      "fits": true,
                      "fitsRam": true,
                      "fitsDisk": true,
                      "ramTier": "standard",
                      "reason": "Ready for standard memory profile (8192 token context)",
                      "recommendedContextTokens": 8192
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onEvictLocalLlm = {
                evictedCount += 1
                true
            },
            onPlatformPluginCall = { plugin, method, argsJson ->
                assertEquals(AlphaOsClient.PLUGIN_LOCAL_LLM, plugin)
                calls.add(method to argsJson)
                val args = org.json.JSONObject(argsJson)
                when (method) {
                    "status" -> statusEnvelope()
                    "setMode" -> {
                        currentMode = args.getString("mode")
                        """{"ok":true,"result":{"ok":true,"mode":"$currentMode","activeModelId":"gemma-4-e2b-it-q4"}}"""
                    }
                    "download" -> {
                        if (!args.optBoolean("allowMetered", false)) {
                            """{"ok":false,"error":"METERED_NETWORK_REQUIRED","message":"Connect to Wi-Fi or confirm cellular download"}"""
                        } else {
                            installPhase = "downloading"
                            percent = 10
                            downloadedBytes = 100000000L
                            """{"ok":true,"result":{"ok":true,"modelId":"gemma-4-e2b-it-q4"}}"""
                        }
                    }
                    "cancelDownload" -> {
                        installPhase = "partial"
                        """{"ok":true,"result":{"ok":true,"modelId":"gemma-4-e2b-it-q4"}}"""
                    }
                    "activate" -> {
                        installed = true
                        active = true
                        installPhase = "installed"
                        percent = 100
                        downloadedBytes = 1000000000L
                        """{"ok":true,"result":{"ok":true,"activeModelId":"gemma-4-e2b-it-q4","activeStatus":"ready","loaded":true}}"""
                    }
                    "unload" -> {
                        active = false
                        """{"ok":true,"result":{"ok":true,"activeStatus":"idle"}}"""
                    }
                    "delete" -> {
                        installed = false
                        active = false
                        installPhase = "absent"
                        percent = 0
                        downloadedBytes = 0L
                        """{"ok":true,"result":{"ok":true,"deletedModelId":"gemma-4-e2b-it-q4"}}"""
                    }
                    "adoptPreStaged" -> {
                        installed = true
                        installPhase = "installed"
                        percent = 100
                        downloadedBytes = 1000000000L
                        val body = org.json.JSONObject(statusEnvelope()).getJSONObject("result").put("adoptedCount", 1)
                        org.json.JSONObject().put("ok", true).put("result", body).toString()
                    }
                    else -> """{"ok":false,"error":"UNSUPPORTED_METHOD","message":"Unsupported"}"""
                }
            },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            val refresh = requireNotNull(client.refreshLocalAiStatus())
            assertNull(client.refreshLocalAiStatus())
            advanceUntilIdle()
            assertEquals(client.state.value.localAi, refresh.await())
            assertTrue(client.state.value.localAi.loaded)
            assertEquals(LocalAiMode.CLOUD, client.state.value.localAi.mode)
            assertEquals("Gemma 4 E2B", client.state.value.agent.modelLabel)
            assertEquals("Alpha Cloud", client.state.value.agent.routingLabel)

            client.setLocalAiMode(LocalAiMode.LOCAL)
            advanceUntilIdle()
            assertEquals(LocalAiMode.LOCAL, client.state.value.localAi.mode)
            assertEquals("This phone (Local)", client.state.value.agent.routingLabel)

            client.downloadLocalAiModel("gemma-4-e2b-it-q4", allowMetered = false)
            advanceUntilIdle()
            val pending = requireNotNull(client.state.value.localAi.meteredPrompt)
            assertEquals("gemma-4-e2b-it-q4", pending.modelId)
            assertEquals(1, client.state.value.localAi.models.size)

            val beforeDismiss = calls.toList()
            assertTrue(client.dismissMeteredDownloadPrompt(pending))
            assertNull(client.state.value.localAi.meteredPrompt)
            assertEquals(beforeDismiss, calls)
            assertFalse(client.state.value.localAi.models.single().isDownloading)

            client.downloadLocalAiModel(pending.modelId, allowMetered = false)
            advanceUntilIdle()
            val reopened = requireNotNull(client.state.value.localAi.meteredPrompt)
            assertFalse(client.dismissMeteredDownloadPrompt(pending))
            assertTrue(client.state.value.localAi.meteredPrompt === reopened)

            client.downloadLocalAiModel("gemma-4-e2b-it-q4", allowMetered = true)
            advanceUntilIdle()
            assertNull(client.state.value.localAi.meteredPrompt)
            assertEquals("downloading", client.state.value.localAi.models.single().installPhase)

            client.applyLocalAiDownloadProgressJson(
                """{"modelId":"gemma-4-e2b-it-q4","phase":"downloading","downloadedBytes":420000000,"totalBytes":1000000000,"percent":42}""",
            )
            assertEquals(42, client.state.value.localAi.models.single().percent)

            client.cancelLocalAiDownload("gemma-4-e2b-it-q4")
            advanceUntilIdle()
            assertEquals("partial", client.state.value.localAi.models.single().installPhase)

            client.adoptPreStagedLocalAiModels()
            advanceUntilIdle()
            assertTrue(client.state.value.localAi.models.single().installed)

            client.setLocalAiMode(LocalAiMode.CLOUD)
            advanceUntilIdle()
            assertEquals(LocalAiMode.CLOUD, client.state.value.localAi.mode)

            val callsBeforeActivate = calls.size
            client.activateLocalAiModel("gemma-4-e2b-it-q4")
            advanceUntilIdle()
            assertTrue(client.state.value.localAi.models.single().active)
            assertEquals("ready", client.state.value.localAi.activeStatus)
            assertEquals(LocalAiMode.LOCAL, client.state.value.localAi.mode)
            assertEquals("This phone (Local)", client.state.value.agent.routingLabel)
            val activateCalls = calls.drop(callsBeforeActivate)
            assertEquals("activate", activateCalls[0].first)
            assertEquals("setMode", activateCalls[1].first)
            val setModeArgs = org.json.JSONObject(activateCalls[1].second)
            assertEquals(LocalAiMode.LOCAL.id, setModeArgs.getString("mode"))
            assertEquals("gemma-4-e2b-it-q4", setModeArgs.getString("modelId"))

            client.unloadLocalAiModels()
            advanceUntilIdle()
            assertFalse(client.state.value.localAi.models.single().active)
            assertEquals("idle", client.state.value.localAi.activeStatus)
            assertEquals(0, evictedCount)

            client.deleteLocalAiModel("gemma-4-e2b-it-q4")
            advanceUntilIdle()
            assertFalse(client.state.value.localAi.models.single().installed)
            assertEquals("absent", client.state.value.localAi.models.single().installPhase)
            assertTrue(calls.any { it.first == "setMode" })
            assertTrue(calls.any { it.first == "download" })
            assertTrue(calls.any { it.first == "cancelDownload" })
            assertTrue(calls.any { it.first == "activate" })
            assertTrue(calls.any { it.first == "unload" })
            assertTrue(calls.any { it.first == "delete" })
        } finally {
            client.close()
        }
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun cancellationReadsTheWinningDownloadStateWithoutClaimingAPause() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = "gemma-4-e2b-it-q4"
        var receipt = ""
        var phase = "installed"
        var duringStatus: (() -> Unit)? = null
        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            ioDispatcher = dispatcher,
            onPlatformPluginCall = { _, method, _ ->
                when (method) {
                    "cancelDownload" -> """{"ok":true,"result":$receipt}"""
                    "status" -> {
                        val installed = phase == "installed"
                        val model = """{"id":"$id","installed":$installed,"installPhase":"$phase","downloadedBytes":42}"""
                        duringStatus?.invoke()
                        """{"ok":true,"result":{"mode":"local","models":[$model]}}"""
                    }
                    else -> error("Unexpected method $method")
                }
            },
        )
        try {
            for (reply in listOf(
                """{"ok":false,"modelId":"$id"}""",
                """{"ok":"true","modelId":"$id"}""",
                """{"ok":true,"modelId":"other"}""",
                """{"ok":true}""",
            )) {
                receipt = reply
                client.cancelLocalAiDownload(id)
                advanceUntilIdle()
                val state = client.state.value.localAi
                assertTrue(state.models.single().installed)
                assertFalse(state.busy)
                assertNull(state.statusMessage)
            }
            phase = "downloading"
            receipt = """{"ok":true,"modelId":"$id"}"""
            client.cancelLocalAiDownload(id)
            advanceUntilIdle()
            assertTrue(client.state.value.localAi.models.single().isDownloading)
            assertEquals("Cancellation requested.", client.state.value.localAi.statusMessage)

            duringStatus = {
                duringStatus = null
                phase = "partial"
                client.applyLocalAiDownloadProgressJson("""{"modelId":"$id","phase":"cancelled","downloadedBytes":42}""")
            }
            client.refreshLocalAiStatus()
            advanceUntilIdle()
            assertTrue(client.state.value.localAi.models.single().isPartial)
        } finally {
            client.close()
        }
    }

    @Test
    fun failedOrUnconfirmedLocalActivationNeverSwitchesTheMode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = "gemma-4-e2b-it-q4"
        val methods = mutableListOf<String>()
        var reply = ""
        var readback = ""
        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
            onPlatformPluginCall = { _, method, _ ->
                methods += method
                when (method) {
                    "activate" -> reply
                    "setMode" -> """{"ok":true,"result":{"ok":true,"mode":"local","activeModelId":"$id"}}"""
                    "status" -> readback
                    else -> error("Unexpected method $method")
                }
            },
        )
        try {
            val receipt = org.json.JSONObject().put("ok", true).put("activeModelId", id).put("activeStatus", "ready")
            for (candidate in listOf(
                receipt.toString(),
                receipt.put("loaded", false).toString(),
                receipt.put("loaded", "true").toString(),
                receipt.put("loaded", true).put("activeModelId", "other").toString(),
                receipt.put("activeModelId", id).put("activeStatus", "idle").toString(),
                receipt.put("activeStatus", "ready").put("ok", false).toString(),
            )) {
                reply = """{"ok":true,"result":$candidate}"""
                methods.clear()
                client.activateLocalAiModel(id)
                advanceUntilIdle()
                assertEquals(listOf("activate"), methods)
                assertFalse(client.state.value.localAi.busy)
                assertFalse(client.state.value.localAi.errorMessage.isNullOrBlank())
                assertEquals(null, client.state.value.localAi.statusMessage)
            }
            reply = """{"ok":true,"result":{"ok":true,"activeModelId":"$id","activeStatus":"ready","loaded":true}}"""
            readback = """{"ok":true,"result":{"mode":"local","activeModelId":"$id","activeStatus":"idle","engineAvailable":true,"loaded":false,"models":[]}}"""
            methods.clear()
            client.activateLocalAiModel(id)
            advanceUntilIdle()
            assertEquals(listOf("activate", "setMode", "status"), methods)
            assertEquals("The selected model is not active.", client.state.value.localAi.errorMessage)
            assertEquals(null, client.state.value.localAi.statusMessage)
        } finally {
            client.close()
        }
    }

    @Test
    fun alphaOsClientLocalAiFailsClosedWhenDisconnectedDeniedOrMalformed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        val disconnected = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            disconnected.refreshLocalAiStatus()
            advanceUntilIdle()
            assertFalse(disconnected.state.value.localAi.brokerConnected)
            assertFalse(disconnected.state.value.localAi.loaded)
            assertTrue(disconnected.state.value.localAi.models.isEmpty())
            assertEquals("Alpha Core platform service is disconnected.", disconnected.state.value.localAi.errorMessage)
        } finally {
            disconnected.close()
        }

        val denied = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onPlatformPluginCall = { _, _, _ -> throw SecurityException("caller signature rejected") },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            denied.refreshLocalAiStatus()
            advanceUntilIdle()
            assertFalse(denied.state.value.localAi.loaded)
            assertTrue(denied.state.value.localAi.models.isEmpty())
            assertEquals("Alpha Core denied Local AI access.", denied.state.value.localAi.errorMessage)
        } finally {
            denied.close()
        }

        val malformed = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            onPlatformPluginCall = { _, _, _ -> """{"ok":true,"result":{"mode":"invalid-mode"}}""" },
            dispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )
        try {
            val refresh = requireNotNull(malformed.refreshLocalAiStatus())
            advanceUntilIdle()
            assertNull(refresh.await())
            assertFalse(malformed.state.value.localAi.loaded)
            assertTrue(malformed.state.value.localAi.models.isEmpty())
            assertEquals("Received invalid Local AI status from Alpha Core.", malformed.state.value.localAi.errorMessage)
        } finally {
            malformed.close()
        }
    }

    @Test
    fun notificationPolicyEngineScreensBigTextCopiesOptOutSetDefensivelyAndRejectsBlankPackages() {
        val persistedSets = mutableListOf<Set<String>>()
        val trackingPrefs = object : SettingsPreferenceStore {
            private val backing = InMemorySettingsPreferenceStore()
            override fun getString(key: String, defaultValue: String): String = backing.getString(key, defaultValue)
            override fun putString(key: String, value: String) = backing.putString(key, value)
            override fun getBoolean(key: String, defaultValue: Boolean): Boolean = backing.getBoolean(key, defaultValue)
            override fun putBoolean(key: String, value: Boolean) = backing.putBoolean(key, value)
            override fun getStringSet(key: String, defaultValue: Set<String>): Set<String> =
                backing.getStringSet(key, defaultValue)
            override fun putStringSet(key: String, values: Set<String>) {
                persistedSets.add(values)
                backing.putStringSet(key, values)
            }
        }

        val engine = NotificationPolicyEngine(
            deviceRamGb = 8.0,
            prefs = trackingPrefs,
            initialApps = listOf(
                InstalledAppDescriptor("com.example.chat", "Chat", "Messaging"),
                InstalledAppDescriptor("com.example.news", "News", "Updates"),
            ),
        )

        engine.setAppSummarizeEnabled("   ", false)
        assertTrue(persistedSets.isEmpty())

        engine.setAppSummarizeEnabled(" com.example.chat ", false)
        assertEquals(1, persistedSets.size)
        val firstSnapshot = persistedSets[0]
        assertTrue(firstSnapshot.contains("com.example.chat"))

        engine.setAppSummarizeEnabled("com.example.news", false)
        assertEquals(2, persistedSets.size)
        assertEquals(setOf("com.example.chat"), firstSnapshot)
        assertEquals(setOf("com.example.chat", "com.example.news"), persistedSets[1])

        val updated = engine.updateInstalledApps(
            listOf(
                InstalledAppDescriptor("   ", "Blank", "Invalid"),
                InstalledAppDescriptor(" com.example.chat ", "Chat", "Messaging"),
            ),
        )
        assertEquals(1, updated.installedUserAppsCount)
        assertEquals("com.example.chat", updated.appPolicies.single().packageName)
        assertFalse(updated.appPolicies.single().summarizeEnabled)

        val bigTextOtp = engine.evaluateNotification(
            packageName = "ai.alphacompute.native.messages",
            title = "Messages",
            text = "New message",
            bigText = "Your Apple ID code is: 482910",
            category = "msg",
        )
        assertFalse(bigTextOtp.allowed)
        assertEquals(NotificationPrivacyFilter.Sensitivity.OTP_CODE, bigTextOtp.sensitivity)
    }

    @Test
    fun agentBrokerBindFlagsIncludeCapabilitiesOnApi29AndAbove() = runTest {
        val client = AlphaOsClient(
            context = null,
            prefsStore = InMemorySettingsPreferenceStore(),
            dispatcher = StandardTestDispatcher(testScheduler),
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            assertEquals(
                Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES,
                client.agentBrokerBindFlags(Build.VERSION_CODES.Q),
            )
            assertEquals(
                Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES,
                client.agentBrokerBindFlags(36),
            )
            assertEquals(
                Context.BIND_AUTO_CREATE,
                client.agentBrokerBindFlags(Build.VERSION_CODES.P),
            )
        } finally {
            client.close()
        }
    }
}
