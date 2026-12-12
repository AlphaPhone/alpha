package ai.alphacompute.os.overlay

import android.content.Intent
import android.database.ContentObserver
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.os.overlay.ipc.AlphaOverlayAgentClient
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.ui.hud.PhoneUseHudScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Pure native Android 16 Phone Use Live HUD, Human Takeover Overlay, and Notification Digest entrypoint.
 * Launchable via `ai.alphacompute.os.overlay.PHONE_USE_HUD` and wired to live `IAlphaAgentBroker`
 * Binder IPC (`/api/alpha/control/{state,lease,stop}` and read-only `/api/notifications`),
 * presenting honest idle/disconnected states when no resident broker or active lease is present.
 */
class AlphaPhoneUseHudActivity : ScreenActionActivity<HudScreenFrame>() {

    private var hudState by mutableStateOf(PhoneUseHudState.idleState())
    private val navigation = HudScreenNavigation(::paneForActions, ::toggleSheetExpanded, ::selectTab, ::screenRendered)
    private lateinit var agentClient: AlphaOverlayAgentClient
    private var brokerPollJob: Job? = null
    private var screenOff: AutoCloseable? = null
    private var digestVersion = 0L
    private val digestPolicyObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            digestVersion++
            updateHud(PhoneUseHudReducer.clearDigest(hudState))
        }
    }
    private var owner: ResidentSession? = null
    private var actionSequence = 0L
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
                val shown = hudState
                PhoneUseHudScreen(
                    state = shown,
                    onInstantStop = { dispatchControl(stop = true) },
                    onToggleSheetExpanded = ::toggleSheetExpanded,
                    onSelectTab = ::selectTab,
                    onHudRendered = navigation::rendered,
                    onOwnerTakeOver = {
                        if (shown.canTakeOver && hudState.canTakeOver && shown.takeoverId == hudState.takeoverId) {
                            updateHud(PhoneUseHudReducer.ownerTakeOver(hudState))
                        }
                    },
                    onReconcileAndResume = {
                        if (shown.canResume) dispatchControl(stop = false, takeoverId = shown.takeoverId)
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    override fun currentScreen() = navigation.current()

    override fun describeScreen(state: HudScreenFrame) = navigation.describe(state)

    private fun paneForActions(): HudPane? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            display?.displayId == Display.DEFAULT_DISPLAY && !isInMultiWindowMode &&
            !isInPictureInPictureMode
        ) hudState.navigationPane() else null

    private fun updateHud(next: PhoneUseHudState) {
        val nextPane = next.navigationPane()
        val changesPane = hudState.navigationPane() != nextPane
        if (hudState.digestVisible != next.digestVisible) digestVersion++
        hudState = next
        if (changesPane) {
            if (nextPane == null) navigation.hide()
            else navigation.current()
        }
    }

    private fun toggleSheetExpanded() {
        updateHud(PhoneUseHudReducer.toggleSheetExpanded(hudState))
    }

    private fun selectTab(tab: HudSheetTab) {
        updateHud(PhoneUseHudReducer.selectTab(hudState, tab))
    }

    override fun onStart() {
        super.onStart()
        agentClient.bind()
        runCatching { contentResolver.registerContentObserver(NotificationDigestPolicy.uri, false, digestPolicyObserver) }
        screenOff = AlphaCrossAppIntents.onScreenOff(this) {
            leaveHud()
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        brokerPollJob = lifecycleScope.launch {
            agentClient.ownerSession.collectLatest { session ->
                owner = session
                actionJob?.cancel()
                navigation.retire()
                updateHud(PhoneUseHudState.idleState(hudState.activeTab, session != null)
                    .copy(sheetExpanded = hudState.sheetExpanded))
                if (session == null) return@collectLatest
                coroutineScope {
                    launch {
                        snapshotFlow { hudState.digestVisible }.collectLatest digest@{ visible ->
                            if (!visible) return@digest
                            while (isActive && isCurrent(session)) {
                                val version = digestVersion
                                PhoneUseHudReducer.refreshNotificationsDigest(agentClient) { reduce ->
                                    if (isActive && version == digestVersion && isCurrent(session)) updateHud(reduce(hudState))
                                }
                                delay(CONTROL_POLL_INTERVAL_MS)
                            }
                        }
                    }
                    while (isActive && isCurrent(session)) {
                        refreshFromBroker(session)
                        delay(CONTROL_POLL_INTERVAL_MS)
                    }
                }
            }
        }
    }

    private fun leaveHud() {
        brokerPollJob?.cancel()
        brokerPollJob = null
        owner = null
        digestVersion++
        actionSequence++
        navigation.retire()
        updateHud(PhoneUseHudState.idleState(hudState.activeTab).copy(sheetExpanded = hudState.sheetExpanded))
    }

    override fun onPause() {
        leaveHud()
        super.onPause()
    }

    override fun onStop() {
        runCatching { contentResolver.unregisterContentObserver(digestPolicyObserver) }
        screenOff?.close()
        screenOff = null
        actionJob?.cancel()
        actionJob = null
        agentClient.unbind()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navigation.retire()
        applyIntentExtras(intent)
    }

    private suspend fun refreshFromBroker(session: ResidentSession) {
        val sequence = actionSequence
        if (actionJob?.isActive != true) {
            PhoneUseHudReducer.refreshControlState(
                transport = agentClient,
                resolveAppLabel = agentClient::resolveInstalledAppLabel,
            ) { reduce ->
                if (isCurrent(session) && sequence == actionSequence) updateHud(reduce(hudState))
            }
        }
    }

    private fun isCurrent(session: ResidentSession) = session === owner && session === agentClient.ownerSession.value &&
        !isFinishing && AlphaCrossAppIntents.isUnlocked(this)

    private fun dispatchControl(stop: Boolean, takeoverId: String? = null) {
        if (!stop && (actionJob?.isActive == true || !hudState.canResume || takeoverId != hudState.takeoverId)) return
        val session = owner?.takeIf(::isCurrent) ?: return
        val sequence = ++actionSequence
        actionJob?.cancel()
        actionJob = lifecycleScope.launch {
            val update: ((PhoneUseHudState) -> PhoneUseHudState) -> Unit = { reduce ->
                if (isCurrent(session) && sequence == actionSequence) updateHud(reduce(hudState))
            }
            if (stop) {
                PhoneUseHudReducer.executeControlStop(
                    transport = agentClient,
                    resolveAppLabel = agentClient::resolveInstalledAppLabel,
                    updateState = update,
                )
            } else if (takeoverId != null) {
                PhoneUseHudReducer.executeControlResume(agentClient, takeoverId, agentClient::resolveInstalledAppLabel, update)
            }
        }
    }

    private fun applyIntentExtras(intent: Intent?) {
        if (intent == null) return
        val tabExtra = intent.getStringExtra(EXTRA_TAB)?.lowercase(Locale.ROOT) ?: return
        val targetTab = if (tabExtra == "digest") HudSheetTab.NOTIFICATION_DIGEST else HudSheetTab.PHONE_USE
        selectTab(targetTab)
    }

    companion object {
        const val ACTION_PHONE_USE_HUD: String = "ai.alphacompute.os.overlay.PHONE_USE_HUD"
        const val EXTRA_TAB: String = "tab"

        /** Matches `spec/app/control/overlay.md` `pollEvery = 1500`. */
        const val CONTROL_POLL_INTERVAL_MS: Long = 1_500L
    }
}
