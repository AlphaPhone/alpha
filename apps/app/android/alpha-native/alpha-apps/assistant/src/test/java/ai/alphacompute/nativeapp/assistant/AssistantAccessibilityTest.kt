package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ui.ComposerInput
import ai.alphacompute.nativeapp.common.ui.rememberComposerInput
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class AssistantAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun recreationCarriesTheLocalEditorOnceAndDropsItIfLocked() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            fun task() = ViewModelProvider(controller.get())[AssistantTask::class.java]
            fun opened() = AssistantStore(task().transport, task().local)
            val first = opened()
            first.startNewThread()
            first.updateComposer("Orchid")
            task().retainDraft(first, rotating = true)
            val thread = first.uiState.value.activeThreadId
            first.release()
            controller.recreate()
            val landscape = opened()
            task().restoreDraft(landscape, unlocked = true)
            assertEquals(thread, landscape.uiState.value.activeThreadId)
            assertEquals("Orchid", landscape.uiState.value.composerText)
            assertEquals(ComposerRightAction.SEND, landscape.uiState.value.composerRightAction)
            val other = opened()
            task().restoreDraft(other, unlocked = true)
            assertEquals("", other.uiState.value.composerText)
            task().retainDraft(landscape, rotating = true)
            landscape.release()
            controller.recreate()
            val portrait = opened()
            task().restoreDraft(portrait, unlocked = false)
            task().restoreDraft(portrait, unlocked = true)
            assertEquals("", portrait.uiState.value.composerText)
        }
    }

    @Test
    fun aReplacementWithIdenticalTextInOneFrameRetiresThePreviousImeSelectionAndComposition() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val visit = mutableStateOf(1L)
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            lateinit var current: ComposerInput
            view.setContent { current = rememberComposerInput("draft", {}, visit.value) }
            fun frame() {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 320, 640)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
            }
            frame()
            val editing = TextFieldValue("draft", TextRange(1, 3), TextRange(1, 4))
            current.change(editing)
            frame()
            assertEquals(editing, current.value)
            val old = current
            visit.value++
            frame()
            assertEquals(TextFieldValue("draft", TextRange(5)), current.value)
            old.change(editing.copy(selection = TextRange(0)))
            frame()
            assertEquals(TextFieldValue("draft", TextRange(5)), current.value)
        }
    }

    @Test
    fun compactScreenExposesDistinctEditableFieldsAndAccessibleSearchAndVoiceControls() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val navigation = AssistantScreenNavigation({ AssistantUiState() }, {}, { _, _ -> false }, { true }, { null }, {})
            val actions = mutableListOf<String>()
            screen.setContent {
                Column {
                    AssistantInlineSearchBar(
                        query = "Alpha", matchCount = 2, activeIndex = 0, onQueryChange = {},
                        onPrevious = { actions.add("previous") }, onNext = { actions.add("next") }, onClose = {},
                    )
                    AssistantBottomComposer(
                        navigation = navigation, value = "", hasAttachments = false, attachEnabled = true,
                        rightAction = ComposerRightAction.MIC, onValueChange = {}, onOpenAttachSheet = {},
                        onSend = {}, onStopSending = {}, onStartVoice = { actions.add("start") },
                    )
                    InlineVoiceStrip(
                        voicePhase = VoiceUiPhase.LISTENING, rmsLevel = 0f, isSpeakerMuted = false, isMicMuted = true,
                        onToggleSpeakerMuted = {}, onToggleMicMuted = { actions.add("unmute") },
                        onStopVoice = { actions.add("stop") },
                    )
                    AssistantScreenshotStrip(
                        attachments = listOf(AssistantScreenshotAttachment("item", "photo", "image/png", "", "", 1, 1, 1)),
                        onRemove = { actions.add(it) },
                    )
                }
            }
            screen.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            screen.layout(0, 0, 320, 640)
            val root = screen.getChildAt(0) as ViewRootForTest
            val nodes = root.semanticsOwner.rootSemanticsNode.walk()
            fun control(name: String): SemanticsNode = nodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name)
            }
            assertEquals("Microphone muted", control("Voice conversation").config[SemanticsProperties.StateDescription])
            val fields = listOf("Search messages", "Message Alpha")
            for (name in fields) assertNotNull(control(name).config.getOrNull(SemanticsActions.SetText))
            val buttons = listOf(
                "Previous match", "Next match", "Close search", "Attach", "Talk", "Mute speaker",
                "Unmute microphone", "Stop voice conversation", "Remove photo",
            )
            val targets = (fields + buttons).map { name ->
                val bounds = control(name).touchBoundsInRoot
                assertTrue("$name $bounds", bounds.width >= 48 && bounds.height >= 48)
                bounds
            }
            targets.forEachIndexed { index, target ->
                assertTrue(targets.take(index).none { it.overlaps(target) })
            }
            for (name in listOf("Next match", "Previous match", "Talk", "Unmute microphone", "Stop voice conversation", "Remove photo")) {
                assertTrue(control(name).config[SemanticsActions.OnClick].action!!.invoke())
            }
            assertEquals(listOf("next", "previous", "start", "unmute", "stop", "item"), actions)
        }
    }
}
