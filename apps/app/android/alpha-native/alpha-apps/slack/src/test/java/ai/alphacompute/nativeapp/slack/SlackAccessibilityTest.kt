package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class SlackAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun composerKeepsItsLabelAfterTypingAndNamesTheBusySendButton() = runTest {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val probe = SlackAppTest.FakeSlackProbe().apply {
            connectedWorkspace = true
            draftOpen = false
        }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "slack-composer")))
        store.refreshAll()
        store.openConversation("C1")
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val mounts = SlackMounts {}.apply { frames.foregroundChanged(true) }
            val assistant = Any()
            val actions = ScreenActions<Any, SlackScreenFrame> { store.slackScreenSurface(it, mounts.frames) }
            var sending: Deferred<Boolean>? = null
            view.setContent {
                SlackScreen(
                    mounts = mounts, uiState = store.uiState.collectAsState().value,
                    onRetry = {}, onConnectWorkspace = {}, onCancelConnect = {}, onSelectWorkspace = {},
                    onWorkspaceSwitcherChange = {}, onMenuChange = {}, onToggleChannelsCollapsed = {},
                    onToggleDirectMessagesCollapsed = {}, onSectionChange = {}, onSearchChange = {}, onRunSearch = {},
                    onOpenConversation = {}, onCloseConversation = {}, onOpenThread = {}, onCloseThread = {},
                    onComposerChange = store::updateComposer,
                    onSendMessage = { sending = async(start = CoroutineStart.UNDISPATCHED) { store.sendMessage() } },
                    onRequestAiDraft = {}, onMessageActionTargetChange = {}, onToggleMute = {},
                    onToggleReaction = { _, _, _ -> }, onNewDmDialogChange = {}, onNewDmQueryChange = {},
                    onSelectDmUser = {}, onMemberProfile = {}, onMessageProfile = {}, onApproveDraft = {},
                    onDeclineDraft = {}, onSignOutConfirmChange = {}, onSignOut = {}, onDismissBanner = {},
                )
            }
            fun draw(): List<SemanticsNode> {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 320, 640)
                val root = view.getChildAt(0) as ViewRootForTest
                root.measureAndLayoutForTest()
                val nodes = root.semanticsOwner.rootSemanticsNode.walk()
                val field = nodes.single { it.config.contains(SemanticsProperties.EditableText) }
                assertEquals(listOf(SLACK_MESSAGE_FIELD_LABEL), field.config[SemanticsProperties.ContentDescription])
                assertEquals(store.uiState.value.composerText, field.config[SemanticsProperties.EditableText].text)
                assertTrue(nodes.none {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == SLACK_MESSAGE_FIELD_LABEL } == true
                })
                return nodes
            }
            fun frame() = mounts.frame(store.uiState.value)
            for (thread in listOf(null, "1700000002.000100")) {
                if (thread != null) store.openThread(thread)
                draw()
                val before = frame()
                val offer = requireNotNull(actions.offer(assistant, before))
                assertEquals(if (thread == null) "slack-conversation" else "slack-thread", offer.layer)
                val field = offer.targets.single { it.role == "field" }
                assertEquals(SLACK_MESSAGE_FIELD_LABEL, field.label)
                val text = if (thread == null) "Channel draft" else "Thread draft"
                val filled = async(start = CoroutineStart.UNDISPATCHED) {
                    actions.perform(assistant, before, field.id, ScreenInput.Fill(text))
                }
                draw()
                assertTrue(field.label in requireNotNull(frame()).visible)
                assertEquals(true, filled.await())
                assertEquals(text, store.uiState.value.composerText)
                assertEquals(thread, store.uiState.value.activeThreadTs)
                assertNull(sending)
                assertTrue(probe.postedMessages.isEmpty())
            }
            val gate = CompletableDeferred<Unit>()
            probe.sendGate = gate
            val send = draw().single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Send") }
            assertTrue(requireNotNull(send.config[SemanticsActions.OnClick].action).invoke())
            val busy = draw()
            assertTrue(busy.any { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Sending") })
            assertNull(actions.offer(assistant, frame()))
            gate.complete(Unit)
            assertTrue(requireNotNull(sending).await())
            assertEquals(listOf("C1@1700000002.000100:Thread draft"), probe.postedMessages)
        }
    }

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    @Test
    fun longSenderLeavesRoomForThreadActionsWithLargeRightToLeftText() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val message = SlackMessage(
                "100.001", "u", "A very long display name for a workspace member",
                text = "Plans", edited = true, replyCount = 103, latestReply = "123.456",
            )
            val actions = mutableListOf<String>()
            view.setContent {
                CompositionLocalProvider(
                    LocalDensity provides Density(1f, fontScale = 2f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    SlackMessageRow(
                        message = message, directory = emptyMap(), unknown = emptySet(),
                        onMemberProfile = {}, avatarLoader = null, groupedWithPrev = false, isThread = false,
                        onOpenThread = { actions.add("thread") }, onLongPress = { actions.add("menu") },
                        onToggleReaction = { _, _, _ -> error("Unexpected reaction") },
                    )
                }
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            fun button(label: String) = nodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label)
            }
            val reply = button("Reply in thread")
            val thread = button(SLACK_OPEN_THREAD_LABEL)
            assertTrue(reply.boundsInRoot.right <= 80)
            assertTrue(reply.boundsInRoot.bottom <= thread.boundsInRoot.top)
            for (target in listOf(reply, thread)) {
                assertTrue(target.boundsInRoot.width > 0 && target.boundsInRoot.height > 0)
                val bounds = target.touchBoundsInRoot
                assertTrue("Thread action $bounds", bounds.width >= 48 && bounds.height >= 48)
                assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
            }
            assertEquals(listOf("thread", "thread"), actions)
        }
    }

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    @Test
    fun messageActivationOpensItsOwnActionsAndLeavesThreadNavigationIndependent() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val actions = mutableListOf<String>()
            val first = SlackMessage("100.001", "u", "Alex", text = "Plans", replyCount = 1)
            val reply = first.copy(ts = "100.002", text = "Update", replyCount = 0, threadTs = first.ts)
            view.setContent {
                Column {
                    for (message in listOf(first, reply)) {
                        val inThread = message.threadTs != null
                        SlackMessageRow(
                            message = message, directory = emptyMap(), unknown = emptySet(),
                            onMemberProfile = {}, avatarLoader = null, groupedWithPrev = false,
                            isThread = inThread,
                            onOpenThread = if (inThread) null else ({ actions.add("thread") }),
                            onLongPress = { actions.add(message.ts) },
                            onToggleReaction = { _, _, _ -> error("Unexpected reaction") },
                        )
                    }
                }
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val rows = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show message actions" }
            assertEquals(2, rows.size)
            fun row(body: String) = rows.single {
                it.config[SemanticsProperties.Text].any { text -> text.text == body }
            }
            assertTrue(row("Plans").config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(row("Update").config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(row("Plans").config[SemanticsActions.OnLongClick].action!!.invoke())
            val thread = nodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(SLACK_OPEN_THREAD_LABEL)
            }
            assertTrue(thread.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(first.ts, reply.ts, first.ts, "thread"), actions)
        }
    }
}
