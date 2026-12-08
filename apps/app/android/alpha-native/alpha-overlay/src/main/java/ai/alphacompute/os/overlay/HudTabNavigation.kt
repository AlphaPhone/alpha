package ai.alphacompute.os.overlay

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

class HudTabFrame internal constructor(internal val visit: Any, internal val tab: HudSheetTab)

internal fun PhoneUseHudState.actionableTab(): HudSheetTab? =
    activeTab.takeIf {
        sheetExpanded && lifecycle != HudLifecycleState.PAUSED_FOR_TAKEOVER &&
            takeoverTrigger == TakeoverTrigger.NONE && !reconciliationRequired
    }

internal class HudTabNavigation(
    private val activeTab: () -> HudSheetTab?,
    private val select: (HudSheetTab) -> Unit,
    private val onRendered: (HudTabFrame?) -> Unit,
) {
    private var visit = Any()
    private var placedTab: HudSheetTab? = null
    private val frames = MutableStateFlow<HudTabFrame?>(null)

    fun rendered(tab: HudSheetTab?) {
        placedTab = tab
        current()
    }

    fun retire() {
        visit = Any()
        publish(null)
    }

    fun hide() {
        placedTab = null
        retire()
    }

    fun current(): HudTabFrame? {
        val tab = activeTab()?.takeIf { it == placedTab }
        return publish(tab?.let { selected ->
            frames.value?.takeIf { frame -> frame.visit === visit && frame.tab == selected }
                ?: HudTabFrame(visit, selected)
        })
    }

    private fun publish(frame: HudTabFrame?): HudTabFrame? {
        onRendered(frame)
        frames.value = frame
        return frame
    }

    fun describe(frame: HudTabFrame): ScreenSurface {
        val (layer, target) = when (frame.tab) {
            HudSheetTab.PHONE_USE -> "phone-use-hud-phone" to HudSheetTab.NOTIFICATION_DIGEST
            HudSheetTab.NOTIFICATION_DIGEST -> "phone-use-hud-digest" to HudSheetTab.PHONE_USE
        }
        return ScreenSurface("phone use hud", layer, listOf(ScreenControl.Button(target.label) {
            if (current() !== frame) return@Button false
            select(target)
            frames.first { visit !== frame.visit || (it != null && it.visit === frame.visit && it.tab == target) }
            val destination = current()
            if (destination != null && destination.visit === frame.visit && destination.tab == target) true else null
        }))
    }
}
