// spec/app/maps/index.md, "Guidance speaks the newest instruction with Maps on screen, once, and the instruction owed on coming back"
package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AndroidTextToSpeechOutput
import ai.alphacompute.nativeapp.common.ipc.NativeVoiceAccess
import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import kotlin.math.roundToInt

internal class MapsTurn(val visit: MapsVisits.Visit, val route: RoutePlan, val index: Int) {
    fun matches(next: MapsTurn?) = next != null && visit === next.visit && route === next.route && index == next.index

    // spec/app/maps/navigation.md, "An instruction is spoken for its turn and distance band: now within 50 meters, soon within 250, far beyond"
    fun words(point: GeoPoint): String {
        val step = route.steps[index]
        val away = MapsProjection.haversineMeters(point, step.point).roundToInt()
        if (away <= 50) return step.instruction
        val distance = if (away < 1000) "${(away / 10.0).roundToInt() * 10} meters"
        else String.format(Locale.US, "%.1f kilometers", away / 1000.0)
        return "In $distance, ${step.instruction}"
    }
}

internal fun MapsUiState.spokenTurn(visit: MapsVisits.Visit): MapsTurn? {
    val route = activeRoute ?: return null
    if (!isNavigating || !route.supportsGuidance || googleMapMissing || selectedPlace?.canRequestDirections != true ||
        currentNavigationStep == null) return null
    return MapsTurn(visit, route, activeStepIndex)
}

// spec/app/maps/navigation.md, "The newest instruction owns speech"
internal class MapsGuidanceSpeech(
    private val app: Context,
    private val current: () -> MapsTurn?,
    private val position: () -> GeoPoint?,
) : AutoCloseable {
    private var turn: MapsTurn? = null
    private var output: AndroidTextToSpeechOutput? = null
    private var access: NativeVoiceAccess? = null
    private var sequence = 0L

    private fun allowed() = access?.allowed() == true && position() != null && turn?.matches(current()) == true

    fun update() {
        val next = current() ?: return close()
        val point = position() ?: return close()
        if (turn?.matches(next) == true && access?.allowed() == true) return
        val visit = next.visit
        if (turn?.visit !== visit) close()
        if (access == null) access = NativeVoiceAccess(app, { current()?.visit === visit }, ::close)
        if (access?.allowed() != true) return close()
        if (output?.stop() == false) return close()
        turn = next
        val speaker = output ?: AndroidTextToSpeechOutput(app, ::allowed, ::localVoice).also { output = it }
        speaker.speak("turn-${++sequence}", next.words(point))
    }

    private fun localVoice(tts: TextToSpeech): Boolean {
        fun Voice.local() = !isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty()
        val voice = tts.voice?.takeIf { it.local() }
            ?: tts.voices?.firstOrNull { it.local() && it.locale.language == Locale.getDefault().language }
            ?: return false
        if (tts.voice != voice && tts.setVoice(voice) != TextToSpeech.SUCCESS) return false
        val navigation = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        return tts.voice?.local() == true && tts.setAudioAttributes(navigation) == TextToSpeech.SUCCESS
    }

    override fun close() {
        turn = null
        access?.close()
        access = null
        output?.release()
        output = null
    }
}
