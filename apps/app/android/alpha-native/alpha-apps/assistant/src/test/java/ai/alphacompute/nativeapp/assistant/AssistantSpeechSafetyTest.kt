// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AndroidTextToSpeechOutput
import ai.alphacompute.nativeapp.common.ipc.NativeVoiceAccess
import android.app.KeyguardManager
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import android.speech.tts.TextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class AssistantSpeechSafetyTest {
    // spec/app/voice/output.md, "Story: Listen to a message, a note or a page"
    @Test
    fun theEngineStillReceivesStopAfterTheCompletionCallbackReleasedItsTicket() {
        val main = shadowOf(Looper.getMainLooper())
        val output = AndroidTextToSpeechOutput(RuntimeEnvironment.getApplication(), { true })
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        try {
            var finished = 0
            output.speak("one", "A reply", { finished++ }, { error("Unexpected speech failure") })
            engine.onInitListener.onInit(TextToSpeech.SUCCESS)
            main.idle()
            assertEquals(1, finished)
            assertFalse(engine.isStopped)
            assertTrue(output.stop())
            assertTrue(engine.isStopped)

            val reply = List(900) { "Sentence $it." }.joinToString(" ")
            output.speak("two", reply, { finished++ }, { error("Unexpected speech failure") })
            main.idle()
            val spoken = engine.spokenTextList.drop(1)
            assertTrue(spoken.all { it.length < TextToSpeech.getMaxSpeechInputLength() })
            assertEquals(reply, spoken.joinToString(" "))
            assertEquals(2, finished)
        } finally {
            output.release()
        }
    }

    @Test
    fun deferredSpeechRechecksTheOwnerLockForegroundUserAndCallBeforeSpeaking() {
        val app = RuntimeEnvironment.getApplication()
        val users = shadowOf(requireNotNull(app.getSystemService(UserManager::class.java)))
        val lock = shadowOf(requireNotNull(app.getSystemService(KeyguardManager::class.java)))
        val power = shadowOf(requireNotNull(app.getSystemService(PowerManager::class.java)))
        val audio = requireNotNull(app.getSystemService(AudioManager::class.java))
        val main = shadowOf(Looper.getMainLooper())
        users.setUserUnlocked(true)
        users.setIsSystemUser(true)
        users.setUserForeground(true)
        lock.setKeyguardLocked(false)
        lock.setIsDeviceLocked(false)
        power.setIsInteractive(true)
        var owner = true
        var interruptions = 0
        val access = NativeVoiceAccess(app, { owner }) { interruptions++ }
        fun deferred(change: () -> Unit) {
            assertTrue(access.allowed())
            val output = AndroidTextToSpeechOutput(app, access::allowed)
            val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            try {
                var refused = 0
                output.speak("attempt", "Private reply", { error("Stale speech completed") }, { refused++ })
                engine.onInitListener.onInit(TextToSpeech.SUCCESS)
                change()
                main.idle()
                assertFalse(access.allowed())
                assertEquals(1, refused)
                assertNull(engine.lastSpokenText)
            } finally {
                output.release()
            }
        }
        try {
            deferred { owner = false }
            owner = true
            deferred { lock.setKeyguardLocked(true) }
            lock.setKeyguardLocked(false)
            deferred { users.setUserForeground(false) }
            users.setUserForeground(true)
            deferred { users.setIsSystemUser(false) }
            users.setIsSystemUser(true)
            deferred { audio.mode = AudioManager.MODE_IN_COMMUNICATION }
            assertTrue(interruptions > 0)
            audio.mode = AudioManager.MODE_NORMAL
            main.idle()
            val before = interruptions
            app.sendBroadcast(Intent(Intent.ACTION_USER_BACKGROUND))
            main.idle()
            assertEquals(before + 1, interruptions)
        } finally {
            access.close()
        }
        val afterClose = interruptions
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        main.idle()
        assertEquals(afterClose, interruptions)
    }
}
