package ai.alphacompute.os.overlay

import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.ui.assist.AssistSheetInlineSearchBar
import ai.alphacompute.os.overlay.ui.assist.OgVoiceDockRow
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class VoiceDockAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    // spec/app/assistant/dock.md, "The composer sits on the bottom of the canvas frame, which ends at the keyboard while it covers the composer, and is never lifted again"
    @Test
    fun inlineSearchKeepsItsNameAfterTypingAndGivesEachMatchControlRoom() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            screen.setContent {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    AssistSheetInlineSearchBar("", 0, 0, {}, {}, {}, {})
                    AssistSheetInlineSearchBar("Orchid", 2, 1, {}, {}, {}, {})
                }
            }
            for (width in listOf(320, 280)) {
                screen.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY),
                )
                screen.layout(0, 0, width, 180)
                val nodes = (screen.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
                val labels = listOf("Search messages", "Previous match", "Next match", "Close search")
                val editors = nodes.filter { it.label() == "Search messages" }
                assertEquals(2, editors.size)
                editors.forEach { assertTrue(it.config.getOrNull(SemanticsActions.SetText) != null) }
                val bounds = labels.flatMap { name -> nodes.filter { it.label() == name }.map { it.touchBoundsInRoot } }
                assertEquals(8, bounds.size)
                bounds.forEachIndexed { i, box ->
                    assertTrue("$width ${labels[i / 2]} $box", box.width >= 48 && box.height >= 48)
                    assertTrue(bounds.take(i).none { it.overlaps(box) })
                }
                val count = nodes.single { it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite }
                assertEquals("2 of 2", count.config[SemanticsProperties.Text].single().text)
            }
        }
    }

    @Test
    fun compactDockSeparatesControlsAndOnlyOffersInterruptionWhileSpeaking() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val actions = mutableListOf<String>()
            val phases = mapOf(
                OverlayVoiceUiPhase.LISTENING to "Listening",
                OverlayVoiceUiPhase.PAUSED to "Microphone muted",
                OverlayVoiceUiPhase.TRANSCRIBING to "Transcribing",
                OverlayVoiceUiPhase.SPEAKING to "Speaking",
            )
            screen.setContent {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    for (phase in phases.keys) {
                        OgVoiceDockRow(
                            phase = phase,
                            voiceLevel = 0.25f,
                            isSpeakerMuted = phase == OverlayVoiceUiPhase.PAUSED,
                            reducedMotion = true,
                            onPause = { actions.add("pause") },
                            onResume = { actions.add("resume") },
                            onStop = { actions.add("stop") },
                            onInterrupt = { actions.add("interrupt") },
                            onToggleMute = { actions.add("speaker") },
                        )
                    }
                }
            }
            for (width in listOf(320, 240, 216)) {
                screen.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                screen.layout(0, 0, width, 640)
                val root = screen.getChildAt(0) as ViewRootForTest
                val rows = root.semanticsOwner.rootSemanticsNode.walk().filter { it.label() == "Voice conversation" }
                assertEquals(phases.size, rows.size)
                actions.clear()
                for ((phase, state) in phases) {
                    val row = rows.single { it.config[SemanticsProperties.StateDescription] == state }
                    assertEquals(LiveRegionMode.Polite, row.config[SemanticsProperties.LiveRegion])
                    val nodes = row.walk()
                    val speaker = if (phase == OverlayVoiceUiPhase.PAUSED) "Unmute speaker" else "Mute speaker"
                    val mic = when (phase) {
                        OverlayVoiceUiPhase.LISTENING -> "Mute microphone"
                        OverlayVoiceUiPhase.PAUSED -> "Unmute microphone"
                        else -> "Microphone paused while Alpha responds"
                    }
                    val speaking = phase == OverlayVoiceUiPhase.SPEAKING
                    val names = mutableListOf(speaker, mic, "Stop voice")
                    if (speaking) names.add("Interrupt and listen")
                    assertEquals(speaking, nodes.any { it.label() == "Interrupt and listen" })
                    val controls = names.associateWith { name -> nodes.single { it.label() == name } }
                    assertTrue(nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.all { it in controls.values })
                    val bounds = controls.values.map { it.touchBoundsInRoot }
                    bounds.forEachIndexed { index, target ->
                        assertTrue("$width $state $target", target.width >= 48 && target.height >= 48)
                        assertTrue("$width $state $target", target.left >= 16 && target.right <= width - 16)
                        assertTrue(bounds.take(index).none { it.overlaps(target) })
                    }
                    fun tap(name: String) {
                        val config = controls.getValue(name).config
                        assertEquals(Role.Button, config[SemanticsProperties.Role])
                        assertTrue(config[SemanticsActions.OnClick].action!!.invoke())
                    }
                    if (phase == OverlayVoiceUiPhase.LISTENING || phase == OverlayVoiceUiPhase.PAUSED) {
                        tap(mic)
                    } else {
                        assertTrue(controls.getValue(mic).config.getOrNull(SemanticsProperties.Disabled) != null)
                    }
                    if (speaking) {
                        tap("Interrupt and listen")
                        tap(speaker)
                        tap("Stop voice")
                    }
                }
                assertEquals(listOf("pause", "resume", "interrupt", "speaker", "stop"), actions)
            }
        }
    }
}
