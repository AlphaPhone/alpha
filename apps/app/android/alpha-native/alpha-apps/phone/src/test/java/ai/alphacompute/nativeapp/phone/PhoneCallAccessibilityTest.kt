package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.ui.rememberAppBarOwnerInsets
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class PhoneCallAccessibilityTest {
    private val call = ActiveCallState("A very long caller name ".repeat(12), "+1 555 0100", token = 1)
    private val state = mutableStateOf(PhoneUiState())
    private val actions = mutableListOf<String>()
    private var dockTop = 0
    private val buttons = ScreenPlacements(PhoneTab.RECENTS) {}
    private val visibleKeys get() = buttons.visibleButtons(PhoneTab.KEYPAD, dockTop.toFloat())
    private val mounts = PhoneScreenMounts({ dockTop.toFloat() }) { _, _ -> false }
    private val drawnDraft get() = mounts.drawn.value.contactDraft?.draft

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.press() = assertTrue(config[SemanticsActions.OnClick].action!!.invoke())

    private fun screen(width: Int, height: Int, check: (ComponentActivity, () -> List<SemanticsNode>) -> Unit) {
        RuntimeEnvironment.setFontScale(2f)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val clock = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + clock
            val recomposer = Recomposer(context)
            val view = ComposeView(controller.get())
            view.setParentCompositionContext(recomposer)
            controller.get().setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    val density = LocalDensity.current
                    dockTop = height - rememberAppBarOwnerInsets(Unit).getBottom(density)
                    PhoneScreen(
                        uiState = state.value, onSelectTab = {}, onSelectRecentsFilter = {},
                        buttons = buttons, onRetryVoicemail = {}, onSearchChange = {},
                        onSearchPillPlaced = { _, _ -> }, onToggleExpandRecent = {},
                        onRecentRowDrawn = { _, _ -> }, onEnrichRecent = {}, onSelectContact = {},
                        onContactRowDrawn = { _, _ -> }, onOpenRecentContact = {},
                        onRecentContactDrawn = { _, _ -> }, onCloseContactDetail = {},
                        onContactDetailDrawn = { _, _ -> }, onToggleFavorite = {}, onNewContact = {},
                        onAddToContacts = {}, onContactDraftSourceDrawn = { _, _ -> },
                        onNewContactDraftChange = { _, _, _ -> }, onCloseContactDraft = { error("Discarded draft") },
                        onSaveContactDraft = { error("Saved draft") }, onContactDraftDrawn = mounts::contactDraft,
                        onContactDraftRemoved = mounts::retireContactDraft, onDialChar = {}, onDialBackspace = {},
                        onDialClear = {}, onStartCall = { _, _ -> error("Unexpected dial") },
                        onToggleMute = { actions.add("mute") }, onToggleSpeaker = { actions.add("speaker") },
                        onAnswerCall = { actions.add("answer") }, onEndCall = { actions.add("end") },
                        callLogAsked = false, onCallLogAction = {},
                    )
                }
            }
            val main = shadowOf(Looper.getMainLooper())
            var time = 0L
            fun tick() {
                Snapshot.sendApplyNotifications()
                main.idle()
                time += 16_666_667L
                clock.sendFrame(time)
                main.idle()
            }
            fun frame(): List<SemanticsNode> {
                tick()
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, width, height)
                val root = view.getChildAt(0) as ViewRootForTest
                root.measureAndLayoutForTest()
                repeat(30) { tick() }
                root.measureAndLayoutForTest()
                return root.semanticsOwner.rootSemanticsNode.walk()
            }
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            try {
                check(controller.get(), ::frame)
            } finally {
                view.disposeComposition()
                recomposer.cancel()
                runner.cancel()
            }
        }
    }

    private fun controls(nodes: List<SemanticsNode>, vararg names: String): Map<String, SemanticsNode> {
        val controls = names.associateWith { name ->
            nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name) }
        }
        val targets = controls.values.map { it.touchBoundsInRoot }
        targets.forEachIndexed { index, box ->
            assertTrue("Call control ${names[index]} $box", box.width >= 48 && box.height >= 48)
            assertTrue("Call control under dock $box", box.top >= 0 && box.bottom <= dockTop)
            assertFalse("Overlapping call controls $targets", targets.take(index).any { it.overlaps(box) })
        }
        return controls
    }

    // spec/app/phone/index.md, "Story: Type a number"
    @Test
    @Config(qualifiers = "w390dp-h980dp-mdpi")
    fun portraitCentersTheTwelveKeysAndCallButtonBetweenTheTabsAndAskAlpha() {
        state.value = PhoneUiState(selectedTab = PhoneTab.KEYPAD, dialInput = "25")
        screen(390, 980) { _, frame ->
            val nodes = frame()
            val panel = nodes.filter { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
                .maxBy { it.boundsInRoot.height }
            val keys = nodes.filter { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any {
                        it.text.length == 1 && it.text[0] in "0123456789*#"
                    } == true
            }.map { it.touchBoundsInRoot }
            assertEquals(12, keys.size)
            assertEquals("123456789*0#".map(Char::toString).toSet() + "Backspace", visibleKeys)
            val call = controls(nodes, "Place call").getValue("Place call").touchBoundsInRoot
            keys.forEachIndexed { index, key ->
                assertTrue(key.toString(), key.width >= 48 && key.height >= 48 && key.bottom <= call.top)
                assertFalse(keys.take(index).any { it.overlaps(key) })
            }
            val above = keys.minOf { it.top } - panel.boundsInRoot.top
            val below = dockTop - call.bottom
            assertTrue("Keypad needs space above the dock $below", below > 0f)
            assertEquals("Keypad margins above and below", above, below, 2f)
            assertTrue(actions.isEmpty())
        }
    }

    // spec/app/shell/index.md, "On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeCanScrollTheCallButtonAndLastKeypadRowAboveAskAlpha() {
        state.value = PhoneUiState(selectedTab = PhoneTab.KEYPAD, dialInput = "2")
        screen(640, 320) { _, frame ->
            val panel = frame().single {
                it.boundsInRoot.width > 320f && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            }
            val range = panel.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(range.maxValue() > 0f)
            val lastRow = setOf("*", "0", "#")
            assertTrue(visibleKeys.intersect(lastRow).isEmpty())
            assertTrue(panel.config[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue()))
            frame()
            val shown = frame()
            assertTrue(visibleKeys.containsAll(lastRow))
            val call = controls(shown, "Place call").getValue("Place call")
            val row = shown.filter { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text in listOf("*", "0", "#") } == true
            }
            assertEquals(3, row.size)
            for (key in row) {
                val box = key.touchBoundsInRoot
                assertTrue(box.toString(), box.width >= 48 && box.height >= 48 && box.bottom <= dockTop)
                assertFalse(call.touchBoundsInRoot.overlaps(box))
            }
            assertTrue(actions.isEmpty())
        }
    }

    // spec/app/phone/index.md, "Story: Know when a call is live"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeReservesCallActionsAndAnnouncesAudioStateAboveTheDock() {
        state.value = PhoneUiState(activeCall = call.copy(isIncomingRinging = true))
        screen(640, 320) { _, frame ->
            val incoming = controls(frame(), "Answer call", "Decline call")
            incoming.getValue("Answer call").press()
            incoming.getValue("Decline call").press()
            state.value = PhoneUiState(activeCall = call.copy(isHeld = true, isMuted = true))
            val held = controls(frame(), "Mute", "Speaker", "Notes", "Resume call", "End call")
            assertEquals(ToggleableState.On, held.getValue("Mute").config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.Off, held.getValue("Speaker").config[SemanticsProperties.ToggleableState])
            assertEquals(Role.Button, held.getValue("Notes").config[SemanticsProperties.Role])
            held.getValue("Resume call").press()
            state.value = PhoneUiState(activeCall = call.copy(isSpeakerOn = true, connectedAtMs = 1))
            val live = controls(frame(), "Mute", "Speaker", "Notes", "End call")
            assertEquals(ToggleableState.Off, live.getValue("Mute").config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.On, live.getValue("Speaker").config[SemanticsProperties.ToggleableState])
            for (name in listOf("Mute", "Speaker", "End call")) live.getValue(name).press()
            assertEquals(listOf("answer", "end", "answer", "mute", "speaker", "end"), actions)
        }
    }

    // spec/app/phone/index.md, "Story: Know when a call is live"
    @Test
    fun anotherCallFromTheSameNumberTakesPrecedenceOverTheMinimizedCallsDraft() {
        val draft = NewContactDraft(4, "My draft")
        state.value = PhoneUiState(activeCall = call, newContactDraft = draft)
        screen(320, 640) { activity, frame ->
            controls(frame(), "Mute", "Speaker", "Notes", "End call")
            assertNull(drawnDraft)
            assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
            activity.onBackPressedDispatcher.onBackPressed()
            val minimized = frame()
            assertFalse(activity.isFinishing)
            assertTrue("Back should minimize the call", minimized.any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Return" } == true
            })
            assertEquals(draft, drawnDraft)
            state.value = state.value.copy(activeCall = call.copy(token = 2, isIncomingRinging = true))
            controls(frame(), "Answer call", "Decline call")
            assertNull(drawnDraft)
            assertTrue(actions.isEmpty())
        }
    }
}
