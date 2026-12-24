package ai.alphacompute.os.overlay

import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.ui.assist.AssistSheetInlineSearchBar
import ai.alphacompute.os.overlay.ui.assist.AssistSheetScreen
import ai.alphacompute.os.overlay.ui.assist.AttachMediaOverlaySheet
import ai.alphacompute.os.overlay.ui.assist.VoiceDockRow
import ai.alphacompute.os.overlay.ui.components.AlphaWaveformGeometry
import ai.alphacompute.os.overlay.ui.components.rememberReducedMotion
import ai.alphacompute.os.overlay.voice.OverlayVoiceController
import ai.alphacompute.os.overlay.voice.VoiceCaptureReducer
import ai.alphacompute.os.overlay.voice.VoiceCaptureState
import android.Manifest
import android.content.Intent
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.graphics.Insets
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionService
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.Duration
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
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class VoiceDockAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    // spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
    @Test
    fun liveVoiceLevelsRespectMotionChangesWhileVisibleAndAfterReturningFromSettings() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val resolver = controller.get().contentResolver
            val key = Settings.Global.ANIMATOR_DURATION_SCALE
            val original = Settings.Global.getString(resolver, key)
            val frames = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + frames
            val recomposer = Recomposer(context)
            val screen = ComposeView(controller.get())
            screen.setParentCompositionContext(recomposer)
            controller.get().setContentView(screen)
            val main = shadowOf(Looper.getMainLooper())
            var frame = 0L
            var moves: Boolean? = null
            fun changeScale(scale: Float) {
                Settings.Global.putFloat(resolver, key, scale)
                assertEquals(scale, Settings.Global.getFloat(resolver, key, -1f), 0f)
                resolver.notifyChange(Settings.Global.getUriFor(key), null)
            }
            fun checkBars(phase: String, expected: Boolean) {
                main.idle()
                repeat(2) {
                    Snapshot.sendApplyNotifications()
                    main.idle()
                    frames.sendFrame(++frame * 16_666_667L)
                    main.idle()
                }
                assertEquals(phase, expected, moves)
            }
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            try {
                changeScale(1f)
                screen.setContent {
                    val reduced = rememberReducedMotion()
                    SideEffect {
                        fun bar(level: Float) = AlphaWaveformGeometry.computeBarScale(
                            OverlayVoiceUiPhase.LISTENING, 0, 0f, level, reduced,
                        )
                        moves = bar(0f) != bar(1f)
                    }
                }
                checkBars("Motion enabled", true)
                changeScale(0f)
                checkBars("Remove animations while visible", false)
                controller.pause().stop()
                changeScale(1f)
                checkBars("Stopped view no longer observes changes", false)
                controller.restart().start().resume().postResume()
                checkBars("Read current scale after restart", true)
                changeScale(0f)
                checkBars("Observer reattached after restart", false)
            } finally {
                screen.disposeComposition()
                recomposer.cancel()
                runner.cancel()
                Settings.Global.putString(resolver, key, original)
            }
        }
    }

    // spec/app/assistant/chats.md, "Read aloud hands a message of Alpha's in the conversation showing to the voice area"
    @Test
    fun messageActionsStayOpenToStopReadingThatReplyWithoutOpeningTheMicrophone() {
        val turn = AssistTurn(7, "Ask", emptyList(), "Answer")
        val opened = AssistSheetReducer.toggleMessageActions(
            AssistSheetState(turns = listOf(turn), brokerConnected = true), "a:7",
        )
        val reading = AssistSheetReducer.setReadingAloudTurn(opened, turn.id)
        assertEquals(opened.selectedActionMessageKey, reading.selectedActionMessageKey)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val stops = mutableListOf<Int>()
            screen.setContent {
                AssistSheetScreen(
                    state = reading,
                    onComposerChanged = {},
                    onSubmitPrompt = { error("Sent a prompt") },
                    onToggleVoice = { error("Started the microphone") },
                    onDismiss = { error("Closed chat") },
                    onReadAloudTurn = { stops.add(it) },
                )
            }
            screen.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(880, View.MeasureSpec.EXACTLY),
            )
            screen.layout(0, 0, 320, 880)
            val root = screen.getChildAt(0) as ViewRootForTest
            val stop = root.semanticsOwner.rootSemanticsNode.walk().single { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Stop reading" }
            }
            assertEquals(Role.Button, stop.config[SemanticsProperties.Role])
            assertTrue(stop.boundsInRoot.height >= 48f)
            assertTrue(stops.isEmpty())
            assertTrue(stop.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(turn.id), stops)
            assertEquals(opened, AssistSheetReducer.setReadingAloudTurn(reading, null))
        }
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun aDeclinedHandoffStopsBlockingQuestionsWithoutAnotherMicPress() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(RecognitionService.SERVICE_INTERFACE),
            ResolveInfo().apply {
                serviceInfo = ServiceInfo().apply {
                    applicationInfo = app.applicationInfo
                    packageName = app.packageName
                    name = "TestRecognitionService"
                }
            },
        )
        val voice = OverlayVoiceController(app, {}, {})
        voice.startIfPermitted()
        val handoff = requireNotNull(voice.finishForHandoff {})
        val waiting = derivedStateOf { voice.hasHandoff }
        assertTrue(waiting.value)
        handoff.close()
        assertFalse(waiting.value)
        voice.release()
    }

    // spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"
    @Test
    fun onlyTheForegroundOwnersActiveVoiceCaptureHoldsTheSheetWindow() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val decor = controller.get().window.decorView
            val idle = VoiceCaptureState()
            val live = VoiceCaptureReducer.onMicToggle(idle, speechAvailable = true, hasAudioPermission = true)
            val finalizing = VoiceCaptureReducer.onEndOfSpeech(live)
            for (state in listOf(live, VoiceCaptureReducer.onPause(live), finalizing)) {
                decor.syncVoiceCaptureHold(state.phase, ownerInFront = true)
                assertTrue(decor.keepScreenOn)
                decor.syncVoiceCaptureHold(state.phase, ownerInFront = false)
                assertFalse(decor.keepScreenOn)
            }
            for (end in listOf(
                VoiceCaptureReducer.onFinalTranscript(finalizing, "yes"),
                VoiceCaptureReducer.onStopOrError(live),
                VoiceCaptureReducer.onMicToggle(idle, speechAvailable = false, hasAudioPermission = false),
            )) {
                decor.syncVoiceCaptureHold(live.phase, ownerInFront = true)
                decor.syncVoiceCaptureHold(end.phase, ownerInFront = true)
                assertFalse(decor.keepScreenOn)
            }
        }
    }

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

    // spec/app/assistant/dock.md, "The composer sits on the bottom of the canvas frame, which ends at the keyboard while it covers the composer, and is never lifted again"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeAttachmentMenuScrollsToSearchWithoutEnablingPrivateScreenshots() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val screen = ComposeView(controller.get())
            controller.get().setContentView(screen)
            val actions = mutableListOf<String>()
            screen.setContent {
                AttachMediaOverlaySheet(
                    canCaptureScreenshot = false,
                    screenshotDisabledReason = "Private screen",
                    onDismiss = { actions.add("dismiss") },
                    onPhotoLibrary = { actions.add("photos") },
                    onTakePhoto = { actions.add("camera") },
                    onFiles = { actions.add("files") },
                    onCaptureScreenshot = { actions.add("screenshot") },
                    onSearchChat = { actions.add("search") },
                )
            }
            screen.measure(
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            )
            screen.layout(0, 0, 640, 320)
            val root = screen.getChildAt(0) as ViewRootForTest
            fun button(label: String) = root.semanticsOwner.rootSemanticsNode.walk().single {
                it.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == label
            }
            assertTrue(button("Camera").boundsInRoot.height >= 48f)
            assertTrue(button("Screenshot").config.contains(SemanticsProperties.Disabled))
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
            val search = button("Search chat")
            assertTrue(search.boundsInRoot.height >= 48f && search.boundsInRoot.bottom <= scroll.boundsInRoot.bottom)
            assertTrue(button("Files").boundsInRoot.bottom <= search.boundsInRoot.top)
            assertTrue(button("Screenshot").config.contains(SemanticsProperties.Disabled))
            assertTrue(search.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf("search"), actions)
        }
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reconnectKeepsTheLandscapeEditorReachableWithLargeText() {
        for (scale in listOf(1.5f, 2f)) checkLandscapeEditor(scale)
    }

    private fun checkLandscapeEditor(scale: Float) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val frames = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + frames
            val recomposer = Recomposer(context)
            val screen = ComposeView(controller.get())
            screen.setParentCompositionContext(recomposer)
            controller.get().setContentView(screen)
            val actions = mutableListOf<String>()
            val state = mutableStateOf(AssistSheetState(composerText = "Draft"))
            screen.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    AssistSheetScreen(
                        state = state.value,
                        onComposerChanged = {},
                        onSubmitPrompt = { actions.add("send") },
                        onToggleVoice = { actions.add("voice") },
                        onDismiss = { actions.add("dismiss") },
                        onReconnect = { actions.add("reconnect") },
                    )
                }
            }
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            try {
                val main = shadowOf(Looper.getMainLooper())
                var frame = 0L
                fun resize(height: Int): ViewRootForTest {
                    screen.measure(
                        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                    )
                    screen.layout(0, 0, 640, height)
                    val root = screen.getChildAt(0) as ViewRootForTest
                    repeat(40) {
                        Snapshot.sendApplyNotifications()
                        main.idle()
                        frames.sendFrame(++frame * 16_666_667L)
                        main.idle()
                        root.measureAndLayoutForTest()
                    }
                    return root
                }
                val root = resize(320)
                val nodes = root.semanticsOwner.rootSemanticsNode.walk()
                val retry = nodes.single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "Reconnect" }
                val editor = nodes.single { it.label() == "Message Alpha" }
                assertEquals(Role.Button, retry.config[SemanticsProperties.Role])
                val controls = listOf("Attach media", "Send", "Expand chat", "Minimize chat").map { name ->
                    nodes.single { it.label() == name }
                }
                val boxes = (controls + retry + editor).map { it.touchBoundsInRoot }
                boxes.forEachIndexed { index, box ->
                    val message = "font=$scale target=$index box=$box all=$boxes"
                    assertTrue(message, box.width >= 48 && box.height >= 48)
                    assertTrue(message, box.left >= 0 && box.right <= 640 && box.top >= 0 && box.bottom <= 320)
                    assertTrue(message, boxes.take(index).none { it.overlaps(box) })
                }
                assertTrue(retry.touchBoundsInRoot.bottom <= editor.boundsInRoot.top)
                assertTrue(editor.config.contains(SemanticsActions.SetText))
                editor.assertTextFits("Draft", scale)
                root.semanticsOwner.unmergedRootSemanticsNode.walk().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "Reconnect"
                }.assertTextFits("Reconnect", scale)
                assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf("reconnect"), actions)

                val draft = "Can you look through this draft? ".repeat(12)
                state.value = AssistSheetState(brokerConnected = true, composerText = draft)
                val short = resize(170).semanticsOwner.rootSemanticsNode.walk()
                val field = short.single { it.label() == "Message Alpha" }
                assertEquals(draft, field.config[SemanticsProperties.EditableText].text)
                val layout = mutableListOf<TextLayoutResult>()
                assertTrue(field.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout))
                assertEquals(1, layout.single().lineCount)
                val send = short.single { it.label() == "Send" }
                val bounds = send.touchBoundsInRoot
                assertTrue("$bounds", bounds.height >= 48 && bounds.top >= 0 && bounds.bottom <= 170)
                assertFalse(bounds.overlaps(field.touchBoundsInRoot))
                assertTrue(send.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf("reconnect", "send"), actions)
            } finally {
                screen.disposeComposition()
                recomposer.cancel()
                runner.cancel()
            }
        }
    }

    private fun SemanticsNode.assertTextFits(text: String, scale: Float) {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        val layout = results.single()
        val box = boundsInRoot
        val message = "font=$scale text=$text box=$box layout=${layout.size}"
        assertEquals(scale, layout.layoutInput.density.fontScale, 0f)
        assertEquals(text, layout.layoutInput.text.text)
        assertEquals(1, layout.lineCount)
        assertTrue(message, !layout.didOverflowHeight && !layout.isLineEllipsized(0))
        assertTrue(message, box.width >= layout.size.width && box.height >= layout.size.height)
        assertTrue(message, layout.getLineLeft(0) >= 0f && layout.getLineRight(0) <= box.width)
        assertTrue(message, layout.getLineTop(0) >= 0f && layout.getLineBottom(0) <= box.height)
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun onlyTheCurrentIdleReplyOffersLabeledChoiceButtonsWithoutTheWireValues() {
        val turn = AssistTurn(7, "Ask", emptyList(), "Pick one\n[CHOICE id=question]\nprivate-one=One\nprivate-two=Two\n[/CHOICE]")
        val idle = AssistSheetState(turns = listOf(turn), brokerConnected = true)
        val older = idle.copy(turns = listOf(turn, turn.copy(id = 8, answer = "Done")))
        for (state in listOf(idle, idle.copy(composerText = "Draft"), older, idle.copy(sharedAttachments = listOf("file")))) {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
                val screen = ComposeView(controller.get())
                controller.get().setContentView(screen)
                val picked = mutableListOf<Int>()
                screen.setContent {
                    AssistSheetScreen(
                        state = state,
                        onComposerChanged = {},
                        onSubmitPrompt = { error("Choice used the draft") },
                        onToggleVoice = {},
                        onDismiss = {},
                        questionAvailable = { it == "question" },
                        onSelectChoice = { shown, name, index ->
                            assertTrue(shown === turn)
                            assertEquals("question", name)
                            picked += index
                        },
                    )
                }
                screen.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(880, View.MeasureSpec.EXACTLY),
                )
                screen.layout(0, 0, 320, 880)
                val nodes = (screen.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
                fun SemanticsNode.words() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                assertTrue(nodes.none { n -> n.words().any { "private-" in it } || "private-" in n.label().orEmpty() })
                val choices = nodes.filter { "One" in it.words() || "Two" in it.words() }
                assertTrue(picked.isEmpty())
                if (state === idle) {
                    assertEquals(2, choices.size)
                    val two = choices.single { "Two" in it.words() }
                    assertEquals(Role.Button, two.config[SemanticsProperties.Role])
                    assertTrue(two.boundsInRoot.height >= 48f)
                    assertTrue(two.config[SemanticsActions.OnClick].action!!.invoke())
                    assertEquals(listOf(1), picked)
                } else {
                    assertTrue(choices.isEmpty())
                }
            }
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    fun minimizeTransfersLiveDictationBeforeDismissalOnlyForCaptureAndTranscription() {
        for (phase in OverlayVoiceUiPhase.entries) {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
                val screen = ComposeView(controller.get())
                controller.get().setContentView(screen)
                val actions = mutableListOf<String>()
                screen.setContent {
                    AssistSheetScreen(
                        state = AssistSheetState(voicePhase = phase, brokerConnected = true),
                        onComposerChanged = {},
                        onSubmitPrompt = { error("Minimize sent a prompt") },
                        onToggleVoice = { error("Minimize opened the microphone") },
                        onDismiss = { actions.add("dismiss") },
                        onMinimizeCapture = { actions.add("transfer") },
                    )
                }
                screen.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                screen.layout(0, 0, 320, 640)
                val root = screen.getChildAt(0) as ViewRootForTest
                val button = root.semanticsOwner.rootSemanticsNode.walk().single { it.label() == "Minimize chat" }
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                when (phase) {
                    OverlayVoiceUiPhase.LISTENING, OverlayVoiceUiPhase.TRANSCRIBING ->
                        assertEquals(phase.name, listOf("transfer"), actions)
                    else -> assertTrue(phase.name, "transfer" !in actions)
                }
            }
        }
    }

    // spec/app/assistant/dock.md, "While voice owns Ask Alpha, the sheet can still be dragged and a stowed pill stays stowed once voice ends"
    @Test
    @Config(qualifiers = "w900dp-h800dp-land-mdpi")
    fun theSheetFollowsAFingerWhileItsKeyboardClosesAndWhileVoiceStarts() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val frames = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + frames
            val recomposer = Recomposer(context)
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            val screen = ComposeView(controller.get())
            screen.setParentCompositionContext(recomposer)
            controller.get().setContentView(screen)
            val actions = mutableListOf<String>()
            val state = mutableStateOf(AssistSheetState(brokerConnected = true))
            screen.setContent {
                AssistSheetScreen(
                    state = state.value,
                    onComposerChanged = {},
                    onSubmitPrompt = { error("Drag sent a prompt") },
                    onToggleVoice = { error("Drag opened the microphone") },
                    onDismiss = { actions.add("dismiss") },
                    onMinimizeCapture = { actions.add("transfer") },
                )
            }
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val root = screen.getChildAt(0) as ViewRootForTest
            var frame = 0L
            fun rest(millis: Int = 1_000) = repeat(millis / 16) {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(16))
                frames.sendFrame(++frame * 16_000_000L)
                main.idle()
                root.measureAndLayoutForTest()
            }
            rest()
            fun control(name: String) = root.semanticsOwner.rootSemanticsNode.walk().single { it.label() == name }.boundsInRoot
            fun handle() = control("Minimize chat").center.y
            fun keyboard(height: Int) {
                root.view.dispatchApplyWindowInsets(
                    WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, height)).build(),
                )
                rest(50)
            }
            var downAt = 0L
            fun touch(action: Int, y: Float) {
                if (action == MotionEvent.ACTION_DOWN) downAt = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, screen.width / 2f, y, 0)
                screen.dispatchTouchEvent(event)
                event.recycle()
                rest(100)
            }
            fun drag(from: Float, to: Float, during: () -> Unit = {}) {
                touch(MotionEvent.ACTION_DOWN, from)
                touch(MotionEvent.ACTION_MOVE, from + (to - from) / 2)
                during()
                touch(MotionEvent.ACTION_MOVE, to)
                assertEquals(to, handle(), 30f)
                touch(MotionEvent.ACTION_UP, to)
                rest()
            }

            assertTrue(control("Minimize chat").right <= 750f)
            keyboard(300)
            drag(handle(), 440f) { keyboard(0) }
            assertEquals(440f, handle(), 30f)

            keyboard(300)
            drag(handle(), 170f) { keyboard(200) }
            keyboard(0)
            assertEquals(170f, handle(), 30f)

            drag(handle(), 40f) { state.value = state.value.copy(voicePhase = OverlayVoiceUiPhase.LISTENING) }
            assertTrue(root.semanticsOwner.rootSemanticsNode.walk().any { it.label() == "Shrink chat" })

            drag(handle(), 760f)
            assertEquals(listOf("transfer"), actions)
            assertTrue(handle() < 60f)
            screen.disposeComposition()
            recomposer.cancel()
            runner.cancel()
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
                        VoiceDockRow(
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
