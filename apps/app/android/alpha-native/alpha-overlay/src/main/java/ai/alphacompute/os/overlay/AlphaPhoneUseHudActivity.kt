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
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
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
 * Binder IPC (`/api/alpha/control/{state,lease,stop}` and read-only `/api/notifications`),
 * presenting honest idle/disconnected states when no resident broker or active lease is present.
 */
class AlphaPhoneUseHudActivity : ComponentActivity() {

    private var hudState by mutableStateOf(PhoneUseHudState.idleState())
    private lateinit var agentClient: AlphaOverlayAgentClient
    private var brokerPollJob: Job? = null
    private var connectionObserverJob: Job? = null
    private var actionJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        agentClient = AlphaOverlayAgentClient(this)
        applyIntentExtras(intent)

        setContent {
            AlphaOverlayTheme {
                PhoneUseHudScreen(
                    state = hudState,
                    onInstantStop = { dispatchControlStop() },
                    onToggleSheetExpanded = {
                        hudState = PhoneUseHudReducer.toggleSheetExpanded(hudState)
                    },
                    onSelectTab = { tab ->
                        hudState = PhoneUseHudReducer.selectTab(hudState, tab)
                    },
                    onOwnerTakeOver = {
                        hudState = PhoneUseHudReducer.ownerTakeOver(hudState)
                    },
                    onReconcileAndResume = { dispatchControlResume() },
                    onDismiss = { finish() },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        observeBrokerConnection()
        if (agentClient.bind()) {
            startBrokerPolling()
        } else {
            hudState = PhoneUseHudReducer.setBrokerConnected(hudState, false)
        }
    }

    override fun onStop() {
        brokerPollJob?.cancel()
        brokerPollJob = null
        connectionObserverJob?.cancel()
        connectionObserverJob = null
        actionJob?.cancel()
        actionJob = null
        agentClient.unbind()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntentExtras(intent)
    }

    private fun observeBrokerConnection() {
        connectionObserverJob?.cancel()
        connectionObserverJob = lifecycleScope.launch {
            agentClient.connected.collect { connected ->
                hudState = PhoneUseHudReducer.setBrokerConnected(hudState, connected)
                if (connected) {
                    refreshFromBroker()
                }
            }
        }
    }

    private fun startBrokerPolling() {
        brokerPollJob?.cancel()
        brokerPollJob = lifecycleScope.launch {
            while (isActive) {
                delay(CONTROL_POLL_INTERVAL_MS)
                if (agentClient.connected.value) {
                    refreshFromBroker()
                }
            }
        }
    }

    private suspend fun refreshFromBroker() {
        PhoneUseHudReducer.refreshControlState(
            transport = agentClient,
            resolveAppLabel = agentClient::resolveInstalledAppLabel,
        ) { reduce ->
            if (agentClient.connected.value) {
                hudState = reduce(hudState)
            }
        }
        PhoneUseHudReducer.refreshNotificationsDigest(
            transport = agentClient,
        ) { reduce ->
            if (agentClient.connected.value) {
                hudState = reduce(hudState)
            }
        }
    }

    private fun dispatchControlStop() {
        actionJob?.cancel()
        actionJob = lifecycleScope.launch {
            PhoneUseHudReducer.executeControlStop(
                transport = agentClient,
                reason = AlphaOverlayBrokerProtocol.DEFAULT_STOP_REASON,
                resolveAppLabel = agentClient::resolveInstalledAppLabel,
            ) { reduce ->
                hudState = reduce(hudState)
            }
        }
    }

    private fun dispatchControlResume() {
        actionJob?.cancel()
        actionJob = lifecycleScope.launch {
            PhoneUseHudReducer.executeControlResume(
                transport = agentClient,
                resolveAppLabel = agentClient::resolveInstalledAppLabel,
            ) { reduce ->
                hudState = reduce(hudState)
            }
        }
    }

    private fun applyIntentExtras(intent: Intent?) {
        if (intent == null) return
        val tabExtra = intent.getStringExtra(EXTRA_TAB)?.lowercase(Locale.ROOT) ?: return
        val targetTab = if (tabExtra == "digest") HudSheetTab.NOTIFICATION_DIGEST else HudSheetTab.PHONE_USE
        hudState = PhoneUseHudReducer.selectTab(hudState, targetTab)
    }

    companion object {
        const val ACTION_PHONE_USE_HUD: String = "ai.alphacompute.os.overlay.PHONE_USE_HUD"
        const val EXTRA_TAB: String = "tab"

        /** Matches `spec/app/control/overlay.md` `pollEvery = 1500`. */
        const val CONTROL_POLL_INTERVAL_MS: Long = 1_500L
    }
}
