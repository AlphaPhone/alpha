// spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.ContextRegistryChannel
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResidentSessions
import android.os.IBinder
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-mdpi")
class CalendarContextLifecycleTest {
    private data class PublishedContext(
        val view: String,
        val route: String,
        val snapshotJson: String,
        val sensitive: Boolean,
        val leaseMs: Long,
        val topSinceNanos: Long,
    )

    private class RecordingRegistryChannel : ContextRegistryChannel {
        override var isConnected: Boolean = false
        val published = mutableListOf<PublishedContext>()
        val clears = mutableListOf<Boolean>()
        var active: PublishedContext? = null
            private set

        override fun connect(onConnected: () -> Unit, onDisconnected: (Boolean) -> Unit) {
            isConnected = true
            onConnected()
        }

        override fun disconnect() {
            isConnected = false
        }

        override fun registerClient(clientToken: IBinder): Boolean = true

        override fun publishContext(
            view: String,
            route: String,
            snapshotJson: String,
            sensitive: Boolean,
            leaseMs: Long,
            topSinceNanos: Long,
        ): Boolean {
            val record = PublishedContext(view, route, snapshotJson, sensitive, leaseMs, topSinceNanos)
            published.add(record)
            active = record
            return true
        }

        override fun clearContext(view: String, release: Boolean): Boolean {
            clears.add(release)
            if (active?.view == view) active = null
            return true
        }
    }

    private fun fakeToken(): IBinder = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(IBinder::class.java),
    ) { _, _, _ -> error("Token must not be inspected") } as IBinder

    private fun session(ownerChar: Char, epoch: Long): ResidentSession = requireNotNull(
        ResidentSession.read(
            """{"state":"running","ownerScope":"${ownerChar.toString().repeat(64)}","epoch":$epoch}""",
        ),
    )

    private fun installFakePublisher(activity: CalendarActivity, channel: RecordingRegistryChannel) {
        val publisher = AlphaContextPublisher("calendar", channel, Executor { it.run() }) { fakeToken() }
        val field = CalendarActivity::class.java.getDeclaredField("contextPublisher")
        field.isAccessible = true
        val prior = field.get(activity) as? AlphaContextPublisher
        field.set(activity, publisher)
        prior?.close()
    }

    @Suppress("UNCHECKED_CAST")
    private fun ownerSessionFlow(activity: CalendarActivity): MutableStateFlow<ResidentSession?> {
        val taskMethod = CalendarActivity::class.java.getDeclaredMethod("getTask")
        taskMethod.isAccessible = true
        val task = taskMethod.invoke(activity) as CalendarTask
        // Ensure ResidentSessions is initialized before reading its backing flow.
        task.agentProbe.ownerSession
        val sessionsField = task.agentProbe.javaClass.getDeclaredField("sessions")
        sessionsField.isAccessible = true
        val sessions = requireNotNull(sessionsField.get(task.agentProbe) as? ResidentSessions)
        val currentField = ResidentSessions::class.java.getDeclaredField("current")
        currentField.isAccessible = true
        return currentField.get(sessions) as MutableStateFlow<ResidentSession?>
    }

    @Test
    fun ownerSessionBindAndSwitchRepublishesSignedCalendarForegroundContext() {
        val channel = RecordingRegistryChannel()
        val controller = Robolectric.buildActivity(CalendarActivity::class.java).create()
        val activity = controller.get()
        val composeView = requireNotNull(
            activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ComposeView,
        )
        val frameClock = BroadcastFrameClock()
        val composeContext = Dispatchers.Main.immediate + frameClock
        val recomposer = Recomposer(composeContext)
        composeView.setParentCompositionContext(recomposer)
        val runner = CoroutineScope(composeContext).launch { recomposer.runRecomposeAndApplyChanges() }
        val main = shadowOf(Looper.getMainLooper())
        var frameNanos = 0L
        fun pumpComposeFrames() {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                main.idle()
                frameNanos += 16_666_667L
                frameClock.sendFrame(frameNanos)
                main.idle()
            }
        }
        var flow: MutableStateFlow<ResidentSession?>? = null
        try {
            flow = ownerSessionFlow(activity).also { it.value = null }
            installFakePublisher(activity, channel)
            controller.start().resume().visible()
            pumpComposeFrames()
            activity.onTopResumedActivityChanged(true)
            pumpComposeFrames()

            assertNotNull("Initial Calendar foreground context should be published", channel.active)
            assertEquals("calendar", channel.active?.view)
            assertFalse(channel.active?.sensitive ?: true)

            val firstSession = session('a', 1L)
            flow.value = firstSession
            pumpComposeFrames()

            assertNotNull(
                "Calendar must re-publish its signed foreground context immediately after ownerSession binds",
                channel.active,
            )
            assertEquals("calendar", channel.active?.view)
            assertFalse(channel.active?.sensitive ?: true)
            assertTrue("Session bind should retire prior context before re-publishing", channel.clears.isNotEmpty())
            assertTrue(channel.published.size >= 2)

            val clearsBeforeSecondOwner = channel.clears.size
            val publishedBeforeSecondOwner = channel.published.size
            flow.value = session('b', 2L)
            pumpComposeFrames()

            assertNotNull(
                "Calendar must re-publish its signed foreground context immediately after owner switch",
                channel.active,
            )
            assertTrue("Owner switch must clear old owner's context first", channel.clears.size > clearsBeforeSecondOwner)
            assertTrue("Owner switch must publish fresh context for new owner", channel.published.size > publishedBeforeSecondOwner)
        } finally {
            flow?.value = null
            composeView.disposeComposition()
            recomposer.cancel()
            runner.cancel()
            controller.pause().stop().destroy()
            main.idle()
        }
    }
}
