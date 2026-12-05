package ai.alphacompute.os.overlay

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import ai.alphacompute.os.overlay.ipc.AlphaOverlayAgentClient
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import ai.alphacompute.os.overlay.ui.hud.PhoneUseHudScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Pure native Android 16 Phone Use Live HUD, Human Takeover Overlay, and Notification Digest entrypoint.
 * Launchable via `ai.alphacompute.os.overlay.PHONE_USE_HUD` and wired to live `IAlphaAgentBroker`
 * Binder IPC (`/api/alpha/control/{state,stop}`, `/api/alpha/notifications/status`) with seamless
 * local fallback on stock Android when no resident broker is installed.
 */
class AlphaPhoneUseHudActivity : ComponentActivity() {

    private var hudState by mutableStateOf(PhoneUseHudState.defaultInteractiveState())
    private lateinit var agentClient: AlphaOverlayAgentClient
    private var brokerPollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        agentClient = AlphaOverlayAgentClient(this)
        applyIntentExtras(intent)

        setContent {
            AlphaOverlayTheme {
                PhoneUseHudScreen(
                    state = hudState,
                    onInstantStop = {
                        hudState = PhoneUseHudReducer.instantStop(hudState)
                        lifecycleScope.launch {
                            agentClient.sendControlStop(AlphaOverlayBrokerProtocol.DEFAULT_STOP_REASON)
                        }
                    },
                    onRestartLease = {
                        hudState = PhoneUseHudReducer.restartFreshLease(
                            hudState,
                            surface = ExecutionSurface.VIRTUAL_DISPLAY,
                        )
                    },
                    onToggleSheetExpanded = {
                        hudState = PhoneUseHudReducer.toggleSheetExpanded(hudState)
                    },
                    onSelectTab = { tab ->
                        hudState = PhoneUseHudReducer.selectTab(hudState, tab)
                    },
                    onSwitchSurface = { surface ->
                        hudState = PhoneUseHudReducer.switchSurface(hudState, surface)
                    },
                    onOwnerTakeOver = {
                        hudState = PhoneUseHudReducer.ownerTakeOver(hudState)
                        lifecycleScope.launch {
                            agentClient.sendControlStop("owner_takeover")
                        }
                    },
                    onReconcileAndResume = {
                        hudState = PhoneUseHudReducer.reconcileAndResume(
                            state = hudState,
                            freshSnapId = hudState.latestSnapId + 1,
                            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
                        )
                        lifecycleScope.launch {
                            agentClient.sendControlResume()
                        }
                    },
                    onTriggerTakeover = { trigger ->
                        hudState = PhoneUseHudReducer.triggerTakeover(hudState, trigger)
                    },
                    onToggleTakeoverCard = {
                        hudState = PhoneUseHudReducer.toggleTakeoverCard(hudState)
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (agentClient.bind()) {
            startBrokerPolling()
        }
    }

    override fun onStop() {
        brokerPollJob?.cancel()
        brokerPollJob = null
        agentClient.unbind()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntentExtras(intent)
    }

    private fun startBrokerPolling() {
        brokerPollJob?.cancel()
        brokerPollJob = lifecycleScope.launch {
            while (isActive) {
                if (agentClient.connected.value) {
                    val snapshot = agentClient.fetchControlState()
                    if (snapshot != null) {
                        val label = agentClient.resolveInstalledAppLabel(snapshot.packageName)
                        hudState = AlphaOverlayBrokerProtocol.applyControlSnapshot(
                            current = hudState,
                            snapshot = snapshot,
                            resolvedAppLabel = label,
                        )
                    }
                    agentClient.fetchNotificationsStatus()
                }
                delay(CONTROL_POLL_INTERVAL_MS)
            }
        }
    }

    private fun applyIntentExtras(intent: Intent?) {
        if (intent == null) return
        val tabExtra = intent.getStringExtra(EXTRA_TAB)?.lowercase(Locale.ROOT)
        val modeExtra = intent.getStringExtra(EXTRA_MODE)?.lowercase(Locale.ROOT)
        val takeoverExtra = intent.getStringExtra(EXTRA_TAKEOVER)?.lowercase(Locale.ROOT)

        val initialTab = if (tabExtra == "digest") HudSheetTab.NOTIFICATION_DIGEST else HudSheetTab.PHONE_USE
        val startPaused = modeExtra != "running"

        var next = PhoneUseHudState.defaultInteractiveState(
            initialTab = initialTab,
            startPausedForTakeover = startPaused,
        )
        when (takeoverExtra) {
            "payment" -> next = PhoneUseHudReducer.triggerTakeover(next, TakeoverTrigger.PAYMENT)
            "permission" -> next = PhoneUseHudReducer.triggerTakeover(next, TakeoverTrigger.PERMISSION)
            "signin", "sign_in" -> next = PhoneUseHudReducer.triggerTakeover(next, TakeoverTrigger.SIGN_IN)
        }
        hudState = next
    }

    companion object {
        const val ACTION_PHONE_USE_HUD: String = "ai.alphacompute.os.overlay.PHONE_USE_HUD"
        const val EXTRA_TAB: String = "tab"
        const val EXTRA_MODE: String = "mode"
        const val EXTRA_TAKEOVER: String = "takeover"

        /** Matches `spec/app/control/overlay.md` `pollEvery = 1500`. */
        const val CONTROL_POLL_INTERVAL_MS: Long = 1_500L
    }
}
