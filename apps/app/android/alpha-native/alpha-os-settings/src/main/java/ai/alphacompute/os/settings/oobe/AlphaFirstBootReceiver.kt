package ai.alphacompute.os.settings.oobe

import ai.alphacompute.os.settings.AlphaWelcomeActivity
import ai.alphacompute.os.settings.account.AccountBillingController
import ai.alphacompute.os.settings.bridge.AndroidSettingsPlatformBridge
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.byok.AlphaByokKeyStore
import ai.alphacompute.os.settings.byok.ConfirmedTextKey
import ai.alphacompute.os.settings.bridge.CorePluginReply
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class AlphaFirstBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (!AlphaOobePolicy.isSupportedBootAction(action)) return
        val appContext = context.applicationContext
        val systemAdapter = AndroidOobeSystemAdapter(appContext)
        if (!systemAdapter.isUserUnlocked()) return

        val prefs = AndroidOobePreferences(appContext)
        val isUpgradeTrigger = AlphaOobePolicy.isUpgradeAction(action)
        if (isUpgradeTrigger && prefs.isUpgradePromptedV1()) {
            return
        }
        val keys = AlphaByokKeyStore.forAndroid(appContext)
        val alreadyConfiguredLocal = keys.mayUseSetupFlag() && prefs.isDeviceConfiguredFlag()
        if (prefs.isOobeCompleted() || alreadyConfiguredLocal) {
            if (!prefs.isOobeCompleted() && alreadyConfiguredLocal) {
                prefs.setOobeCompleted(completed = true, completedAtMs = System.currentTimeMillis())
            }
            if (isUpgradeTrigger) {
                prefs.setUpgradePromptedV1(true)
            }
            systemAdapter.disableFirstBootReceiver()
            return
        }

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            val bridge = AndroidSettingsPlatformBridge(appContext)
            try {
                if (isUpgradeTrigger) {
                    if (!systemAdapter.isDeviceProvisioned() || !systemAdapter.isUserSetupComplete()) {
                        return@launch
                    }
                } else if (!awaitUserSetupComplete(systemAdapter)) {
                    return@launch
                }
                val reviewed = keys.confirmedTextKey()
                val liveConfigured = checkLiveCoreConfigured(bridge, reviewed)
                if (reviewed != null && !liveConfigured.ownKey) {
                    runCatching { keys.forgetSelection(reviewed) }
                }
                val shouldLaunch = evaluateAndApplyTrigger(
                    action = action,
                    prefs = prefs,
                    systemAdapter = systemAdapter,
                    hasByokKey = liveConfigured.ownKey && reviewed != null && keys.confirmedTextKey() == reviewed,
                    liveSignedIn = liveConfigured.signedIn,
                    liveInstalledLocalModel = liveConfigured.installed,
                    useConfiguredFlag = keys.mayUseSetupFlag(),
                )
                if (shouldLaunch) {
                    val welcome = Intent(AlphaOobeContract.ACTION_WELCOME_SETUP)
                        .setClass(appContext, AlphaWelcomeActivity::class.java)
                        .putExtra(AlphaOobeContract.EXTRA_AUTO_LAUNCH, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    runCatching { appContext.startActivity(welcome) }
                }
            } finally {
                runCatching { bridge.close() }
                pendingResult?.finish()
                scope.cancel()
            }
        }
    }

    companion object {
        private const val LIVE_PROBE_TIMEOUT_MS = 1_500L
        private const val PROVISION_WAIT_TIMEOUT_MS = 6_000L
        private const val PROVISION_POLL_INTERVAL_MS = 250L

        internal suspend fun awaitUserSetupComplete(
            systemAdapter: OobeSystemAdapter,
            timeoutMs: Long = PROVISION_WAIT_TIMEOUT_MS,
            pollIntervalMs: Long = PROVISION_POLL_INTERVAL_MS,
        ): Boolean {
            if (systemAdapter.isUserSetupComplete()) return true
            val safeTimeout = timeoutMs.coerceAtLeast(0L)
            val safeInterval = pollIntervalMs.coerceAtLeast(1L)
            var waited = 0L
            while (waited < safeTimeout) {
                val step = minOf(safeInterval, safeTimeout - waited)
                delay(step)
                waited += step
                if (systemAdapter.isUserSetupComplete()) return true
            }
            return systemAdapter.isUserSetupComplete()
        }

        internal data class SetupStatus(val signedIn: Boolean, val installed: Boolean, val ownKey: Boolean)

        private fun CorePluginReply?.unavailable() = this == null ||
            !ok && (disconnected || errorCode == "DISCONNECTED" || errorCode == "BROKER_ERROR")

        // spec/app/account/provider.md, "Story: Restart or erase"
        internal suspend fun checkLiveCoreConfigured(
            bridge: SettingsPlatformBridge,
            reviewed: ConfirmedTextKey? = null,
        ): SetupStatus {
            var own = reviewed != null
            var installed = false
            var signedIn = false
            withTimeoutOrNull(LIVE_PROBE_TIMEOUT_MS) {
                bridge.start()
                val local = runCatching { bridge.corePluginCall("AlphaLocalLlm", "status", "{}") }.getOrNull()
                val mode = local?.result?.str("mode")
                installed = local?.ok == true && (mode == "local" || mode == null) && hasInstalledLocalModel(local.result)
                if (reviewed != null && !local.unavailable()) {
                    own = local?.ok == true && mode == "own-key"
                    if (own) {
                        val current = runCatching { bridge.corePluginCall("ElizaDirectLlm", "getConfig", "{}") }.getOrNull()
                        own = current.unavailable() || (current?.ok == true && reviewed.matches(current.result))
                    }
                }
                val signInRaw = runCatching {
                    bridge.signInCall("status", """{"environment":"production"}""")
                }.getOrNull()
                signedIn = AccountBillingController.parseSignInStatus(signInRaw).signedIn
            }
            return SetupStatus(signedIn, installed, own)
        }

        internal fun hasInstalledLocalModel(
            result: ai.alphacompute.os.settings.bridge.SettingsJsonValue.Obj?,
        ): Boolean {
            if (result == null) return false
            val models = result.arr("models")?.objects().orEmpty()
            return models.any { it.bool("installed") == true }
        }

        internal fun evaluateAndApplyFirstBoot(
            prefs: OobePreferences,
            systemAdapter: OobeSystemAdapter,
            hasByokKey: Boolean,
            liveSignedIn: Boolean,
            liveInstalledLocalModel: Boolean,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean = evaluateAndApplyTrigger(
            action = Intent.ACTION_BOOT_COMPLETED,
            prefs = prefs,
            systemAdapter = systemAdapter,
            hasByokKey = hasByokKey,
            liveSignedIn = liveSignedIn,
            liveInstalledLocalModel = liveInstalledLocalModel,
            nowMs = nowMs,
        )

        internal fun evaluateAndApplyTrigger(
            action: String?,
            prefs: OobePreferences,
            systemAdapter: OobeSystemAdapter,
            hasByokKey: Boolean,
            liveSignedIn: Boolean,
            liveInstalledLocalModel: Boolean,
            nowMs: Long = System.currentTimeMillis(),
            useConfiguredFlag: Boolean = true,
        ): Boolean {
            val isUpgrade = AlphaOobePolicy.isUpgradeAction(action)
            val alreadyConfigured = AlphaOobePolicy.isDeviceAlreadyConfigured(
                signedIn = liveSignedIn,
                hasByokKey = hasByokKey,
                hasInstalledLocalModel = liveInstalledLocalModel,
                cachedConfiguredFlag = useConfiguredFlag && prefs.isDeviceConfiguredFlag(),
            )
            if (alreadyConfigured) {
                prefs.setDeviceConfiguredFlag(true)
                prefs.setOobeCompleted(completed = true, completedAtMs = nowMs)
                if (isUpgrade) {
                    prefs.setUpgradePromptedV1(true)
                }
                systemAdapter.disableFirstBootReceiver()
                return false
            }
            if (isUpgrade) {
                val shouldPromptUpgrade = AlphaOobePolicy.shouldAutoLaunchOnUpgrade(
                    userUnlocked = systemAdapter.isUserUnlocked(),
                    deviceProvisioned = systemAdapter.isDeviceProvisioned(),
                    userSetupComplete = systemAdapter.isUserSetupComplete(),
                    oobeCompleted = prefs.isOobeCompleted(),
                    alreadyConfigured = false,
                    upgradePromptedV1 = prefs.isUpgradePromptedV1(),
                )
                if (shouldPromptUpgrade) {
                    prefs.setUpgradePromptedV1(true)
                }
                return shouldPromptUpgrade
            }
            return AlphaOobePolicy.shouldAutoLaunchFirstBoot(
                userUnlocked = systemAdapter.isUserUnlocked(),
                userSetupComplete = systemAdapter.isUserSetupComplete(),
                oobeCompleted = prefs.isOobeCompleted(),
                alreadyConfigured = false,
            )
        }
    }
}
