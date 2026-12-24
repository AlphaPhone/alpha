package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.ChatMessageBubble
import ai.alphacompute.nativeapp.chatkit.JsonParser
import android.content.ClipboardManager
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class SignalAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun SemanticsNode.shows(body: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == body } == true

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    fun listedReadMenuActionHasTheScopedLabelAndATouchTarget() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            var presses = 0
            view.setContent { SignalMarkListedReadItem(enabled = true) { presses++ } }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val row = nodes.single { it.shows("Mark listed chats read") }
            assertTrue(row.boundsInRoot.height >= 48f)
            assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, presses)
        }
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    fun aMessageArrivingInAFullConversationScrollsIntoView() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val chat = SignalChat("aci:maya", "direct", "Maya")
            fun showing(ids: IntRange) = SignalUiState(
                status = SignalStatus(SignalConnectionState.CONNECTED, connected = true, linking = false),
                chats = listOf(chat),
                activeChatId = chat.id,
                messages = ids.map {
                    SignalMessage("$it", chat.id, "aci:maya", "Maya", "inbound", "Message $it", it.toLong(), true)
                },
            )
            var state by mutableStateOf(showing(1..50))
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            view.setContent {
                SignalScreen(
                    mounts = SignalScreenMounts {}, uiState = state,
                    onRetryStatus = {}, onSyncFromPhone = {}, onMarkListedRead = {}, onDeviceNameChange = {}, onStartLink = {},
                    onPollLinkStatus = {}, onFilterChange = {}, onSearchChange = {}, onRunSearch = {}, onOpenChat = { _, _ -> },
                    onCloseChat = {}, onComposerChange = {}, onSendMessage = {}, onRequestAiDraft = {}, onPhotoViewerChange = {},
                    onInChatSearchToggle = {}, onInChatSearchQueryChange = {}, onRunInChatSearch = {}, onEditProposal = {},
                    onApproveProposal = {}, onDeclineProposal = {}, onUnlinkConfirmChange = {}, onConfirmUnlink = {}, onDismissBanner = {},
                )
            }
            fun shows(body: String): Boolean {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
                return (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk().any { it.shows(body) }
            }
            assertTrue(shows("Message 50"))
            state = showing(2..51)
            assertTrue(shows("Message 51"))
        }
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    fun liveMessagesOpenActionsAndDeletedMessagesStayInert() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val actions = mutableListOf<String>()
            val first = SignalMessage("1", "chat", "a", "Alex", "inbound", "Plans", 1L, true)
            val messages = listOf(
                first,
                first.copy(id = "2", text = "Update", direction = "outbound"),
                first.copy(id = "3", deletedForMe = true),
                first.copy(id = "4", direction = "outbound", deletedForEveryone = true),
            )
            view.setContent {
                Column {
                    for (message in messages) {
                        SignalMessageBubble(
                            message, quote = null, senderName = null, timeLabel = "",
                            groupedWithPrev = false, groupedWithNext = false, showMeta = false,
                            onLongPress = { actions.add(message.id) },
                            onTapReaction = { error("Unexpected reaction") },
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
            val rows = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertEquals(2, rows.size)
            assertEquals(rows, nodes.filter { it.config.getOrNull(SemanticsActions.OnLongClick) != null })
            for (body in listOf("Update", "Plans")) {
                val row = rows.single { it.shows(body) }
                val click = row.config[SemanticsActions.OnClick]
                assertEquals("Show message actions", click.label)
                assertTrue(click.action!!.invoke())
                assertTrue(row.config[SemanticsActions.OnLongClick].action!!.invoke())
            }
            assertEquals(listOf("2", "2", "1", "1"), actions)
        }
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    fun nestedAndPlainQuotesHideServiceIdsButKeepNamesAndText() {
        val id = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val authors = listOf(id, "ACI:$id", "pni:$id", "Mina")
        val messages = authors.mapIndexed { index, author ->
            val json = if (index < 2) {
                """{"id":${index + 2},"text":"Reply $index","quote":{"id":1,"author":"$author","text":"Quote $index"}}"""
            } else {
                """{"id":${index + 2},"text":"Reply $index","replyTo":1,"quoteAuthor":"$author","quoteText":"Quote $index"}"""
            }
            val row = requireNotNull(JsonParser.parseObjectOrNull(json))
            requireNotNull(SignalApiClient.parseMessage(row, fallbackChatId = "group:fixture"))
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            view.setContent {
                Column {
                    for (message in messages) {
                        SignalMessageBubble(
                            message, quote = message.quote, senderName = null, timeLabel = "",
                            groupedWithPrev = false, groupedWithNext = false, showMeta = false,
                            onLongPress = {}, onTapReaction = {},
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
            assertEquals(authors, messages.map { it.quoteAuthor })
            for ((index, author) in authors.withIndex()) {
                val row = nodes.single { it.shows("Reply $index") }
                assertTrue(row.shows("Quote $index"))
                assertTrue(row.shows(if (author == "Mina") author else "Signal contact"))
                assertTrue(row.config[SemanticsProperties.Text].none { id in it.text })
            }
        }
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    fun openingASearchHitDoesNotCopyItAndOnlyTextCanBeCopied() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val clipboard = requireNotNull(controller.get().getSystemService(ClipboardManager::class.java))
            clipboard.clearPrimaryClip()
            val opened = mutableListOf<String>()
            view.setContent {
                Column {
                    ChatMessageBubble("Match", false, "12:30", onOpen = { opened.add("first") })
                    ChatMessageBubble("", true, "12:31", onOpen = { opened.add("second") })
                }
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val rows = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertEquals(2, rows.size)
            val hit = rows.single { it.shows("Match") }
            val blank = rows.single { it.shows("12:31") }
            for (row in listOf(hit, blank)) {
                val click = row.config[SemanticsActions.OnClick]
                assertEquals("Return to conversation", click.label)
                assertTrue(click.action!!.invoke())
            }
            assertNull(clipboard.primaryClip)
            assertNull(blank.config.getOrNull(SemanticsActions.OnLongClick))
            val copy = hit.config[SemanticsActions.OnLongClick]
            assertEquals("Copy message", copy.label)
            assertTrue(copy.action!!.invoke())
            assertEquals("Match", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(listOf("first", "second"), opened)
        }
    }
}
