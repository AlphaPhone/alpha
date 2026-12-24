package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.ChatComposerBar
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class SlackAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun composerKeepsItsLabelAfterTypingAndNamesTheBusySendButton() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val placeholder = "Message Private channel"
            view.setContent {
                Column {
                    ChatComposerBar(
                        visit = Unit, value = "", placeholder = placeholder, fieldLabel = SLACK_MESSAGE_FIELD_LABEL,
                        onValueChange = {}, onSend = {},
                    )
                    ChatComposerBar(
                        visit = Unit, value = "Unsent", placeholder = "Reply in thread",
                        onValueChange = {}, onSend = {}, isSending = true,
                    )
                }
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val fields = nodes.filter { it.config.contains(SemanticsProperties.EditableText) }
            fun label(text: String) = fields.single {
                it.config[SemanticsProperties.EditableText].text == text
            }.config[SemanticsProperties.ContentDescription]
            assertEquals(listOf(SLACK_MESSAGE_FIELD_LABEL), label(""))
            assertEquals(listOf("Reply in thread"), label("Unsent"))
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Sending") })
            assertTrue(nodes.none { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == placeholder } == true })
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

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    @Test
    fun replyAlsoSentToTheChannelOpensTheThreadItBelongsTo() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val opened = mutableListOf<String>()
            val state = SlackUiState(
                accounts = listOf(SlackAccount("T1", "T1", "Acme", "U1", "nubs")),
                activeAccountId = "T1",
                activeChannelId = "C1",
                openedFromConversation = SlackConversation("C1", "channel", "design", "design"),
                messages = listOf(SlackMessage("100.002", "u", "Alex", text = "Update", threadTs = "100.001")),
                historyLoaded = true,
            )
            view.setContent {
                SlackScreen(
                    mounts = SlackMounts {}, uiState = state, onRetry = {}, onConnectWorkspace = {}, onCancelConnect = {},
                    onSelectWorkspace = {}, onWorkspaceSwitcherChange = {}, onMenuChange = {},
                    onToggleChannelsCollapsed = {}, onToggleDirectMessagesCollapsed = {}, onSectionChange = {},
                    onSearchChange = {}, onRunSearch = {}, onOpenConversation = {}, onCloseConversation = {},
                    onOpenThread = { opened.add(it) }, onCloseThread = {}, onComposerChange = {}, onSendMessage = {},
                    onRequestAiDraft = {}, onMessageActionTargetChange = {}, onToggleMute = {},
                    onToggleReaction = { _, _, _ -> }, onNewDmDialogChange = {}, onNewDmQueryChange = {}, onSelectDmUser = {},
                    onMemberProfile = {}, onMessageProfile = {}, onApproveDraft = {}, onDeclineDraft = {},
                    onSignOutConfirmChange = {}, onSignOut = {}, onDismissBanner = {},
                )
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val reply = nodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Reply in thread")
            }
            assertTrue(reply.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf("100.001"), opened)
        }
    }
}
