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
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import ai.alphacompute.os.overlay.ui.hud.PhoneUseHudScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme
import java.util.Locale

/**
 * Pure native Android 16 Phone Use Live HUD, Human Takeover Overlay, and Notification Digest entrypoint.
 * Launchable via `ai.alphacompute.os.overlay.PHONE_USE_HUD` for live verification and system overlay binding.
 */
class AlphaPhoneUseHudActivity : ComponentActivity() {

    private var hudState by mutableStateOf(PhoneUseHudState.defaultInteractiveState())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        applyIntentExtras(intent)

        setContent {
            AlphaOverlayTheme {
                PhoneUseHudScreen(
                    state = hudState,
                    onInstantStop = {
                        hudState = PhoneUseHudReducer.instantStop(hudState)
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
                    },
                    onReconcileAndResume = {
                        hudState = PhoneUseHudReducer.reconcileAndResume(
                            state = hudState,
                            freshSnapId = hudState.latestSnapId + 1,
                            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
                        )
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntentExtras(intent)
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
    }
}
