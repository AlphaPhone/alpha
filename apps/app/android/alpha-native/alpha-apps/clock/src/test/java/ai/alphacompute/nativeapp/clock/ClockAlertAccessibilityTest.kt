package ai.alphacompute.nativeapp.clock

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class ClockAlertAccessibilityTest {
    private fun View.composeRoot(): ViewRootForTest? {
        if (this is ViewRootForTest) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).composeRoot()?.let { return it }
        }
        return null
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text

    private fun SemanticsNode.assertTextFits() {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        val layout = results.single()
        val box = boundsInRoot
        val message = "${label()} in $box with layout ${layout.size} and line " +
            "(${layout.getLineLeft(0)}, ${layout.getLineTop(0)}, ${layout.getLineRight(0)}, ${layout.getLineBottom(0)})"
        assertEquals(2f, layout.layoutInput.density.fontScale, 0f)
        assertEquals(LayoutDirection.Rtl, layout.layoutInput.layoutDirection)
        assertEquals(label(), layout.layoutInput.text.text)
        assertEquals(1, layout.lineCount)
        assertFalse(message, layout.didOverflowHeight)
        assertFalse(message, layout.isLineEllipsized(0))
        assertEquals(message, layout.layoutInput.text.length, layout.getLineEnd(0))
        assertTrue(message, box.width >= layout.size.width && box.height >= layout.size.height)
        assertTrue(message, layout.getLineLeft(0) >= 0f && layout.getLineRight(0) <= box.width)
        assertTrue(message, layout.getLineTop(0) >= 0f && layout.getLineBottom(0) <= box.height)
    }

    private fun checkAlert(kind: RingingAlert.Kind, width: Int, height: Int) {
        RuntimeEnvironment.setFontScale(2f)
        val alarm = kind == RingingAlert.Kind.ALARM
        val secondary = if (alarm) "Snooze" else "+1 min"
        val alert = RingingAlert(
            kind, "ring", "تذكير بمراجعة مواعيد الغد مع الفريق قبل السفر ".repeat(6),
            if (alarm) AlarmScheduleCalculator.formatAlarmTime(11, 59) else AlarmScheduleCalculator.formatTimerDuration(86_400_000L),
            ringtoneUri = null, vibrate = false,
        )
        val actions = mutableListOf<String>()
        val muted = mutableStateOf(false)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val frames = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + frames
            val recomposer = Recomposer(context)
            val view = ComposeView(controller.get())
            view.setParentCompositionContext(recomposer)
            controller.get().setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    RingingAlertScreen(
                        alert, muted = muted.value, onMute = { muted.value = true },
                        onDismiss = { actions.add("dismiss") }, onSnooze = { actions.add("secondary") },
                    )
                }
            }
            val main = shadowOf(Looper.getMainLooper())
            var nanos = 0L
            fun frame() {
                Snapshot.sendApplyNotifications()
                main.idle()
                nanos += 16_666_667L
                frames.sendFrame(nanos)
                main.idle()
            }
            fun render(): ViewRootForTest {
                frame()
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, width, height)
                val root = requireNotNull(view.composeRoot())
                root.measureAndLayoutForTest()
                frame()
                root.measureAndLayoutForTest()
                return root
            }
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            try {
                checkActions(alert, secondary, width, height, muted, actions, ::render)
            } finally {
                view.disposeComposition()
                recomposer.cancel()
                runner.cancel()
            }
        }
    }

    private fun checkActions(
        alert: RingingAlert,
        secondary: String,
        width: Int,
        height: Int,
        muted: State<Boolean>,
        actions: List<String>,
        render: () -> ViewRootForTest,
    ) {
        val root = render()
        val owner = root.semanticsOwner
        val nodes = owner.unmergedRootSemanticsNode.walk()
        val labels = listOf("Dismiss", secondary, "Mute")
        for (label in labels + alert.subtitle) nodes.single { it.label() == label }.assertTextFits()
        assertTrue(nodes.any { it.label() == alert.title })
        val scroll = nodes.single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
        val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(range.maxValue() > 0f)
        val buttons = owner.rootSemanticsNode.walk().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
        assertEquals(3, buttons.size)
        val controls = labels.map { label -> buttons.single { it.label() == label } }
        val bounds = controls.map { it.boundsInRoot }
        for (box in bounds) {
            assertTrue(box.toString(), box.width >= 48f && box.height >= 48f)
            assertTrue(box.toString(), box.left >= 0f && box.right <= width)
            assertTrue(box.toString(), box.top >= scroll.boundsInRoot.bottom && box.bottom <= height - CLOCK_ASK_ALPHA_DOCK_CLEARANCE.value)
        }
        for ((a, b) in bounds.zipWithNext()) {
            if (width > height) assertTrue(a.left > b.right) else assertTrue(a.bottom < b.top)
        }
        assertTrue(scroll.config[SemanticsActions.ScrollBy].action != null)
        val clock = object : MonotonicFrameClock {
            var frame = 0L
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                check(++frame <= 180) { "Scroll did not settle" }
                return onFrame(frame * 16_666_667L)
            }
        }
        val distance = range.maxValue()
        val scrollBy = scroll.config[SemanticsActions.ScrollByOffset]
        runBlocking(clock) { scrollBy(Offset(0f, distance)) }
        Snapshot.sendApplyNotifications()
        root.measureAndLayoutForTest()
        assertEquals(distance, range.value(), 0f)
        assertEquals(bounds, controls.map { it.boundsInRoot })
        assertTrue(controls.last().config[SemanticsActions.OnClick].action!!.invoke())
        assertTrue(muted.value)
        assertTrue(actions.isEmpty())
        val after = render().semanticsOwner
        val updated = after.rootSemanticsNode.walk().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
        val mutedLabels = listOf("Dismiss", secondary, "Muted")
        assertEquals(mutedLabels, updated.map { it.label() })
        assertEquals(bounds, updated.map { it.boundsInRoot })
        val text = after.unmergedRootSemanticsNode.walk()
        for (label in mutedLabels) text.single { it.label() == label }.assertTextFits()
        assertTrue(updated.last().config.contains(SemanticsProperties.Disabled))
        for (control in updated.take(2)) {
            assertFalse(control.config.contains(SemanticsProperties.Disabled))
            assertTrue(control.config[SemanticsActions.OnClick].action!!.invoke())
        }
        assertEquals(listOf("dismiss", "secondary"), actions)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeAlarmKeepsDismissAndSnoozeVisibleWithLargeRightToLeftText() {
        checkAlert(RingingAlert.Kind.ALARM, 640, 320)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun portraitTimerKeepsDismissAndAddMinuteVisibleWithLargeRightToLeftText() {
        checkAlert(RingingAlert.Kind.TIMER, 320, 640)
    }
}
