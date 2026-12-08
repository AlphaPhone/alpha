package ai.alphacompute.nativeapp.common.screen

import java.util.UUID

// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
sealed class ScreenControl(val label: String, val role: String) {
    class Button(label: String, val press: suspend () -> Boolean?) : ScreenControl(label, "button")
    class Field(label: String, val multiline: Boolean = false, val fill: suspend (String) -> Boolean?) : ScreenControl(label, "field")
}

data class ScreenSurface(val view: String, val layer: String, val controls: List<ScreenControl>)

sealed interface ScreenInput {
    data object Press : ScreenInput
    data class Fill(val value: String) : ScreenInput
}

class ScreenActions<Caller : Any, State : Any>(private val describe: (State) -> ScreenSurface?) {
    data class Target(val id: String, val label: String, val role: String)

    data class Offer(
        val view: String,
        val layer: String,
        val revision: Long,
        val targets: List<Target>,
    )

    private data class LiveOffer<Caller, State>(
        val caller: Caller,
        val state: State,
        val controlsById: Map<String, ScreenControl>,
        val offer: Offer,
    )

    private var revision = 0L
    private var live: LiveOffer<Caller, State>? = null

    fun offer(caller: Caller, state: State?): Offer? {
        val current = live
        if (state != null && current != null && current.caller === caller && current.state === state) {
            return current.offer
        }
        invalidate()
        if (state == null) return null
        val surface = describe(state) ?: return null
        val controls = surface.controls.associateBy { UUID.randomUUID().toString() }
        val offer = Offer(surface.view, surface.layer, ++revision, controls.map { (id, control) ->
            Target(id, control.label, control.role)
        })
        live = LiveOffer(caller, state, controls, offer)
        return offer
    }

    suspend fun perform(caller: Caller, state: State?, actionId: String, input: ScreenInput): Boolean? {
        val current = live ?: return false
        if (current.caller !== caller || current.state !== state) return false
        val run: (suspend () -> Boolean?) = when (val control = current.controlsById[actionId]) {
            is ScreenControl.Button -> control.press.takeIf { input == ScreenInput.Press }
            is ScreenControl.Field -> {
                val value = (input as? ScreenInput.Fill)?.value ?: return false
                if (value.length > 4000 || value.any {
                    it == '\u2028' || it == '\u2029' ||
                        (it.isISOControl() && !(control.multiline && (it == '\t' || it == '\n')))
                }) return false
                val fill: suspend () -> Boolean? = { control.fill(value) }
                fill
            }
            null -> null
        } ?: return false
        invalidate()
        return run()
    }

    fun invalidate() {
        live = null
    }
}
