package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.ipc.HostedInference
import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ui.ComposerInput
import ai.alphacompute.nativeapp.common.ui.rememberComposerInput
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeActionsKeepOnlySearchOfferedWhileTheOwnerScrollsToFiles() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val state = AssistantUiState(isAttachSheetOpen = true)
            val navigation = AssistantScreenNavigation({ state }, {}, { _, _ -> false }, { true }, { null }, {})
            navigation.committed(state, { AssistantPanel.ATTACH }) { false }
            val actions = mutableListOf<String>()
            screen.setContent {
                AssistantAttachmentActions(
                    navigation = navigation,
                    onPhotoLibrary = { actions.add("photos") },
                    onTakePhoto = { actions.add("camera") },
                    onFiles = { actions.add("files") },
                    onCaptureScreenshot = { actions.add("screenshot") },
                    onSearchChat = { actions.add("search") },
                )
            }
            screen.measure(
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.AT_MOST),
            )
            screen.layout(0, 0, screen.measuredWidth, screen.measuredHeight)
            val root = screen.getChildAt(0) as ViewRootForTest
            fun button(label: String) = root.semanticsOwner.rootSemanticsNode.walk().single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
            }
            val search = AssistantNavigationControl.OPEN_SEARCH
            val target = button(search.label).boundsInRoot
            assertTrue(target.height >= 48f && target.bottom <= screen.height)
            assertEquals(setOf(search), navigation.current()?.controls)
            val scroll = root.semanticsOwner.unmergedRootSemanticsNode.walk().single {
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }
            val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
            val distance = range.maxValue()
            assertTrue(distance > 0f)
            val clock = object : MonotonicFrameClock {
                var frame = 0L
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    check(++frame <= 180) { "Scroll did not settle" }
                    return onFrame(frame * 16_666_667L)
                }
            }
            val scrollBy = scroll.config[SemanticsActions.ScrollByOffset]
            runBlocking(clock) { scrollBy(Offset(0f, distance)) }
            Snapshot.sendApplyNotifications()
            root.measureAndLayoutForTest()
            assertEquals(distance, range.value(), 0f)
            assertTrue(actions.isEmpty())
            assertEquals(target, button(search.label).boundsInRoot)
            assertEquals(setOf(search), navigation.current()?.controls)
            val files = button("Files")
            assertTrue(files.boundsInRoot.height >= 48f && files.boundsInRoot.bottom <= target.top)
            assertTrue(files.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(button(search.label).config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf("files", "search"), actions)
        }
    }

    // spec/app/assistant/dock.md, "The composer sits on the bottom of the canvas frame, which ends at the keyboard while it covers the composer, and is never lifted again"
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aShortWindowKeepsSendReachableWithALongDraftAndAttachmentNotice() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val draft = "Please check the list of items before confirming. ".repeat(8)
            val state = AssistantUiState(composerText = draft, attachmentNotice = "Please retry this attachment. ".repeat(12))
            val navigation = AssistantScreenNavigation({ state }, {}, { _, _ -> false }, { true }, { null }, {})
            val sent = mutableListOf<String>()
            screen.setContent {
                AssistantBottomDock(
                    navigation = navigation, uiState = state, onComposerChange = { error("Resizing edited the draft") },
                    onRemoveScreenshot = {}, onDismissAttachmentNotice = {}, onClearReplyQuote = {},
                    onCancelEditing = {}, onOpenAttachSheet = {}, onSend = { sent.add(state.composerText) },
                    onStopSending = {}, onStartVoice = {}, onToggleSpeakerMuted = {}, onToggleVoiceMicMuted = {},
                    onStopVoice = {}, onInterruptVoice = {},
                )
            }
            for (height in listOf(560, 150, 560)) {
                screen.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                screen.layout(0, 0, 320, height)
                val nodes = (screen.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
                fun control(label: String) = nodes.single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label)
                }
                val editor = control("Message Alpha")
                assertEquals(draft, editor.config[SemanticsProperties.EditableText].text)
                val layout = mutableListOf<TextLayoutResult>()
                assertTrue(editor.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout))
                assertEquals(height == 150, layout.single().lineCount == 1)
                val send = control("Send")
                val bounds = send.touchBoundsInRoot
                assertTrue("$bounds", bounds.height >= 48 && bounds.top >= 0 && bounds.bottom <= height)
                assertTrue(!bounds.overlaps(editor.touchBoundsInRoot))
                if (height == 150) assertTrue(send.config[SemanticsActions.OnClick].action!!.invoke())
            }
            assertEquals(listOf(draft), sent)
        }
    }

    // spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
    @Test
    fun onlyASpokenReplyOffersInterruptAndListenBesideStopAndMute() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val tapped = mutableListOf<VoiceUiPhase>()
            screen.setContent {
                Column {
                    for (phase in listOf(VoiceUiPhase.LISTENING, VoiceUiPhase.THINKING, VoiceUiPhase.SPEAKING)) {
                        InlineVoiceStrip(
                            voicePhase = phase, rmsLevel = 0f, isSpeakerMuted = false, isMicMuted = false,
                            onToggleSpeakerMuted = { error("Speaker changed") }, onToggleMicMuted = {},
                            onStopVoice = { error("Stopped Talk") }, onInterruptVoice = { tapped.add(phase) },
                        )
                    }
                }
            }
            for (width in listOf(292, 188)) {
                screen.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                screen.layout(0, 0, width, 640)
                val nodes = (screen.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
                fun SemanticsNode.named(name: String) = config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name)
                val speaking = nodes.single { it.named("Voice conversation") && it.config[SemanticsProperties.StateDescription] == "Speaking" }
                assertEquals(LiveRegionMode.Polite, speaking.config[SemanticsProperties.LiveRegion])
                val interrupt = nodes.single { it.named("Interrupt and listen") }
                assertEquals(Role.Button, interrupt.config[SemanticsProperties.Role])
                val target = interrupt.touchBoundsInRoot
                assertTrue("$width $target", target.width >= 48 && target.height >= 48)
                assertTrue("$width $target", target.left >= 0 && target.right <= width)
                val controls = speaking.walk()
                assertEquals(interrupt.id, controls.single { it.named("Interrupt and listen") }.id)
                for (label in listOf("Stop voice conversation", "Microphone paused while Alpha responds", "Mute speaker")) {
                    val other = controls.single { it.named(label) }.touchBoundsInRoot
                    assertTrue("$width $label $other", other.width >= 48 && other.height >= 48 && !other.overlaps(target))
                }
                assertTrue(interrupt.config[SemanticsActions.OnClick].action!!.invoke())
            }
            assertEquals(listOf(VoiceUiPhase.SPEAKING, VoiceUiPhase.SPEAKING), tapped)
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
                        navigation = navigation, query = "Alpha", matchCount = 2, activeIndex = 0, onQueryChange = {},
                        onPrevious = { actions.add("previous") }, onNext = { actions.add("next") }, onClose = {},
                    )
                    AssistantBottomComposer(
                        compact = false,
                        navigation = navigation, value = "", hasAttachments = false, attachEnabled = true,
                        rightAction = ComposerRightAction.MIC, onValueChange = {}, onOpenAttachSheet = {},
                        onSend = {}, onStopSending = {}, onStartVoice = { actions.add("start") },
                    )
                    InlineVoiceStrip(
                        voicePhase = VoiceUiPhase.LISTENING, rmsLevel = 0f, isSpeakerMuted = false, isMicMuted = true,
                        onToggleSpeakerMuted = {}, onToggleMicMuted = { actions.add("unmute") },
                        onStopVoice = { actions.add("stop") }, onInterruptVoice = { error("Muted") },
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

    // spec/app/assistant/composer.md, "A shared result adds its file and leaves the owner's draft as written"
    @Test
    fun everyShareReachesTheAssistantAlreadyOpenInsteadOfASecondOneOnTheSameDatabase() {
        val app = RuntimeEnvironment.getApplication()
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT)) {
            val modes = app.packageManager.queryIntentActivities(Intent(action).setType("image/png").setPackage(app.packageName), 0)
                .map { it.activityInfo.launchMode }
            assertEquals(action, setOf(ActivityInfo.LAUNCH_SINGLE_TASK), modes.toSet())
        }
    }

    @Test
    fun openThreadsRequestOpensDrawerToSettledThreadsPanelBeforeConsumingNonce() {
        for (coldStart in listOf(false, true)) {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
                val frameClock = BroadcastFrameClock()
                val scope = CoroutineScope(Dispatchers.Unconfined + frameClock)
                val recomposer = Recomposer(scope.coroutineContext)
                scope.launch { recomposer.runRecomposeAndApplyChanges() }
                try {
                    val screen = ComposeView(controller.get())
                    screen.setParentCompositionContext(recomposer)
                    controller.get().setContentView(screen)
                    val lastUsed = System.currentTimeMillis() / 1_000L - Duration.ofDays(3).seconds
                    val state = mutableStateOf(
                        AssistantUiState(
                            threads = (1..40).map {
                                AssistantThread("thread-$it", "Chat $it", "Now", emptyList(), updatedEpochSec = lastUsed)
                            },
                            openThreadsRequestNonce = if (coldStart) 1L else 0L,
                        ),
                    )
                    val handled = mutableListOf<Long>()
                    val selected = mutableListOf<String>()
                    val navigation = AssistantScreenNavigation(
                        { state.value },
                        {},
                        { _, _ -> false },
                        { true },
                        { null },
                        {},
                    )
                    screen.setContent {
                        AssistantScreen(
                            uiState = state.value,
                            connectionState = AgentConnectionState(),
                            inferenceProvider = HostedInference.CLOUD,
                            navigation = navigation,
                            keyboardViewportBottom = { 640 },
                            onSelectThread = { selected.add(it) },
                            onNewThread = {},
                            onComposerChange = {},
                            onSendPrompt = {},
                            onCancelEditing = { state.value = state.value.copy(editingTurn = null) },
                            onOpenVoice = {},
                            onCloseVoice = { _, _ -> true },
                            onStopVoice = {},
                            onInterruptVoice = {},
                            onVoiceTranscriptChange = { _, _ -> },
                            onSubmitVoiceTranscript = { _, _ -> },
                            onCopyMessage = { true },
                            onRuntimeSheetOpenChange = {},
                            onOpenThreadsHandled = { nonce ->
                                handled.add(nonce)
                                if (state.value.openThreadsRequestNonce == nonce) {
                                    state.value = state.value.copy(openThreadsRequestNonce = 0L)
                                }
                            },
                            onRetryLastPrompt = {},
                        )
                    }
                    var frame = 0L
                    fun layoutScreen() {
                        screen.measure(
                            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                        )
                        screen.layout(0, 0, 320, 640)
                    }
                    layoutScreen()
                    val root = screen.getChildAt(0) as ViewRootForTest
                    fun pump(frames: Int) {
                        repeat(frames) {
                            Snapshot.sendApplyNotifications()
                            frameClock.sendFrame(++frame * 16_666_667L)
                            Snapshot.sendApplyNotifications()
                            if (screen.isLayoutRequested) layoutScreen()
                            root.measureAndLayoutForTest()
                        }
                    }
                    fun assertProviderAbsent() {
                        assertTrue(root.semanticsOwner.rootSemanticsNode.walk().none { node ->
                            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == HostedInference.CLOUD.label } == true
                        })
                    }
                    pump(5)
                    if (!coldStart) {
                        assertEquals(AssistantPanel.CHAT, navigation.current()?.panel)
                        assertProviderAbsent()
                        // spec/app/assistant/composer.md, "Back, or removing the mark, leaves an edit as an ordinary draft"
                        state.value = state.value.copy(
                            composerText = "Edited",
                            editingTurn = AssistantTurn("sent", TurnAuthor.USER, "Sent", "Now"),
                        )
                        pump(5)
                        controller.get().onBackPressedDispatcher.onBackPressed()
                        assertEquals(null, state.value.editingTurn)
                        assertEquals("Edited", state.value.composerText)
                        assertEquals(false, controller.get().isFinishing)
                        pump(5)
                        state.value = state.value.copy(openThreadsRequestNonce = 1L)
                    }
                    pump(45)
                    assertEquals("coldStart=$coldStart", listOf(1L), handled)
                    assertEquals("coldStart=$coldStart", 0L, state.value.openThreadsRequestNonce)
                    assertEquals("coldStart=$coldStart", AssistantPanel.THREADS, navigation.current()?.panel)
                    assertProviderAbsent()
                    if (coldStart) {
                        // spec/app/assistant/chats.md, "Story: Find my conversations"
                        val list = root.semanticsOwner.rootSemanticsNode.walk().single {
                            it.config.contains(SemanticsActions.ScrollToIndex)
                        }
                        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(39))
                        pump(5)
                        val oldest = root.semanticsOwner.rootSemanticsNode.walk().single { node ->
                            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Chat 40" } == true
                        }
                        assertTrue(oldest.boundsInRoot.height >= 48f)
                        assertTrue(oldest.config[SemanticsProperties.Text].none { it.text == "Now" })
                        assertTrue(oldest.config[SemanticsActions.OnClick].action!!.invoke())
                        assertEquals(listOf("thread-40"), selected)
                    }
                } finally {
                    recomposer.cancel()
                    scope.cancel()
                }
            }
        }
    }
}
