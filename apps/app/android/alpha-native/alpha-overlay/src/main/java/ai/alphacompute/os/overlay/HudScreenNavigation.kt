package ai.alphacompute.os.overlay

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal data class HudPane(val expanded: Boolean, val tab: HudSheetTab)

internal fun hudResizeLabel(expanded: Boolean): String = if (expanded) "Collapse HUD sheet" else "Expand HUD sheet"

class HudScreenFrame internal constructor(internal val visit: Any, internal val pane: HudPane)

internal fun PhoneUseHudState.navigationPane(): HudPane? =
    if (lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER || takeoverTrigger != TakeoverTrigger.NONE ||
        reconciliationRequired
    ) null else HudPane(sheetExpanded, activeTab)

internal class HudScreenNavigation(
    private val requestedPane: () -> HudPane?,
    private val resize: () -> Unit,
    private val select: (HudSheetTab) -> Unit,
    private val onRendered: (HudScreenFrame?) -> Unit,
) {
    private data class Presentation(val expected: HudScreenFrame?, val rendered: HudScreenFrame?)

    private var visit = Any()
    private var placedPane: HudPane? = null
    private val presentation = MutableStateFlow(Presentation(null, null))

    fun rendered(pane: HudPane?) {
        placedPane = pane
        current()
    }

    fun retire() {
        visit = Any()
        publish(Presentation(null, null))
    }

    fun hide() {
        placedPane = null
        retire()
    }

    fun current(): HudScreenFrame? {
        val expected = requestedPane()?.let { pane ->
            presentation.value.expected?.takeIf { it.visit === visit && it.pane == pane }
                ?: HudScreenFrame(visit, pane)
        }
        return publish(Presentation(expected, expected?.takeIf { it.pane == placedPane }))
    }

    private fun publish(next: Presentation): HudScreenFrame? {
        onRendered(next.rendered)
        presentation.value = next
        return next.rendered
    }

    fun describe(frame: HudScreenFrame): ScreenSurface {
        val pane = frame.pane
        val resizeControl = press(frame, hudResizeLabel(pane.expanded), pane.copy(expanded = !pane.expanded), resize)
        if (!pane.expanded) return ScreenSurface("phone-use-hud", "phone-use-hud-collapsed", listOf(resizeControl))
        val (layer, target) = when (pane.tab) {
            HudSheetTab.PHONE_USE -> "phone-use-hud-phone" to HudSheetTab.NOTIFICATION_DIGEST
            HudSheetTab.NOTIFICATION_DIGEST -> "phone-use-hud-digest" to HudSheetTab.PHONE_USE
        }
        val otherTab = press(frame, target.label, pane.copy(tab = target)) { select(target) }
        return ScreenSurface("phone-use-hud", layer, listOf(otherTab, resizeControl))
    }

    private fun press(
        source: HudScreenFrame,
        label: String,
        destination: HudPane,
        perform: () -> Unit,
    ) = ScreenControl.Button(label) {
        if (current() !== source) return@Button false
        perform()
        current()
        val expected = presentation.value.expected?.takeIf { it.visit === source.visit && it.pane == destination }
            ?: return@Button null
        presentation.first { it.expected !== expected || it.rendered === expected }
        if (current() === expected) true else null
    }
}
