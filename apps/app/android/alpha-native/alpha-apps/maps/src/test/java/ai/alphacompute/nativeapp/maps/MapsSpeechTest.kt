// spec/app/maps/index.md, "Guidance speaks the newest instruction with Maps on screen, once, and the instruction owed on coming back"
package ai.alphacompute.nativeapp.maps

import android.app.KeyguardManager
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapsSpeechTest {
    private val app = RuntimeEnvironment.getApplication()
    private val here = GeoPoint(0.0, 0.0)
    private val route = RoutePlan(
        TravelMode.WALK, 2_000.0, 1_200.0, listOf(here, GeoPoint(0.0, 0.018)),
        listOf(RouteStep("Turn right", "right", 1_000.0, here), RouteStep("Turn left", "left", 1_000.0, GeoPoint(0.0, 0.009))),
        "OSM", MapsDataSource.OPENSTREETMAP,
    )
    private var current = MapsTurn(MapsVisits.Visit(null, "owner"), route, 0)
    private var focused = true
    private var fix: GeoPoint? = here

    private fun speech(): MapsGuidanceSpeech {
        shadowOf(requireNotNull(app.getSystemService(UserManager::class.java))).apply {
            setUserUnlocked(true)
            setIsSystemUser(true)
            setUserForeground(true)
        }
        shadowOf(requireNotNull(app.getSystemService(KeyguardManager::class.java))).apply {
            setKeyguardLocked(false)
            setIsDeviceLocked(false)
        }
        shadowOf(requireNotNull(app.getSystemService(PowerManager::class.java))).setIsInteractive(true)
        return MapsGuidanceSpeech(app, { current.takeIf { focused } }, { fix })
    }

    private fun ready(network: Boolean = false): ShadowTextToSpeech {
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        val engine = shadowOf(tts)
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        tts.voice = Voice("test", Locale.getDefault(), Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, network, emptySet())
        shadowOf(Looper.getMainLooper()).idle()
        return engine
    }

    // spec/app/maps/navigation.md, "The newest instruction owns speech"
    @Test
    fun newerTurnWinsDuringStartupAndReturningReplaysOnlyTheCurrentInstruction() {
        speech().use { speech ->
            speech.update()
            current = MapsTurn(current.visit, route, 1)
            speech.update()
            val engine = ready()
            assertEquals(listOf("In 1.0 kilometers, Turn left"), engine.spokenTextList)
            fix = GeoPoint(0.0, 0.008)
            speech.update()
            assertEquals(1, engine.spokenTextList.size)
            focused = false
            speech.update()
            assertTrue(engine.isStopped && engine.isShutdown)
            focused = true
            speech.update()
            val returned = ready()
            assertEquals(listOf("In 110 meters, Turn left"), returned.spokenTextList)
            fix = null
            speech.update()
            assertTrue(returned.isStopped && returned.isShutdown)
            fix = here
            current = MapsTurn(current.visit, route, 0)
            speech.update()
            assertEquals("Turn right", ready().lastSpokenText)
        }
    }

    @Test
    fun losingTheFixVisitOrForegroundBeforeTheEngineIsReadyDoesNotLeakTheTurn() {
        for (change in listOf<() -> Unit>(
            { fix = null },
            { focused = false },
            { current = MapsTurn(MapsVisits.Visit(null, "replacement"), route, 0) },
            { current = MapsTurn(current.visit, route.copy(), 0) },
        )) {
            fix = here
            focused = true
            speech().use { speech ->
                speech.update()
                change()
                assertNull(ready().lastSpokenText)
            }
        }
    }

    @Test
    fun unavailableLocalSpeechDoesNotSendInstructionsToANetworkVoice() {
        speech().use { speech ->
            speech.update()
            val engine = ready(network = true)
            assertTrue(engine.spokenTextList.isEmpty())
        }
    }
}
