package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import android.content.ClipboardManager
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class TelegramAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun SemanticsNode.shows(body: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == body } == true

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun coveredSavedMessagesAndNewChatWithdrawTheirActionsUntilRevealed() = runTest {
        val probe = TelegramMediaAndProfileTest.MediaTelegramProbe(byteArrayOf(), byteArrayOf())
        val client = BinderResidentAgentClient(probe, "tg-mounted")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val mounts = TelegramMounts {}
            view.setContent {
                TelegramChatsListScreen(
                    uiState = store.uiState.value, mediaLoader = null, mounts = mounts,
                    onFilterChange = {}, onSearchChange = {}, onSearchPlaced = mounts.frames.list::placed,
                    onRunSearch = {}, onOpenChat = {}, onRefresh = {}, onChatsMenuChange = {},
                    onNewChatClick = { store.setNewChatDialogOpen(true) }, onEditProfileClick = {}, onSignOutClick = {},
                    onApproveProposal = {}, onDeclineProposal = {}, onDismissBanner = {},
                )
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val root = view.getChildAt(0) as ViewRootForTest
            root.measureAndLayoutForTest()
            val saved = root.semanticsOwner.rootSemanticsNode.walk().single { it.shows(TELEGRAM_SAVED_LABEL) }
            var bottom = view.height.toFloat()
            fun frame() = mounts.frame(store.uiState.value, store.chatVisit, bottom)
            val caller = Any()
            val actions = ScreenActions<Any, TelegramScreenFrame> { shown ->
                store.telegramScreenSurface(shown) { matches -> frame()?.let(matches) }
            }
            fun targets() = requireNotNull(actions.offer(caller, frame())).targets
            val staleRow = targets().single { it.label == TELEGRAM_SAVED_LABEL }
            bottom = saved.boundsInWindow.bottom - 1f
            assertEquals(false, actions.perform(caller, frame(), staleRow.id, ScreenInput.Press))
            assertNull(store.uiState.value.activeChatId)
            assertFalse(targets().any { it.label == TELEGRAM_SAVED_LABEL })
            val staleNewChat = targets().single { it.label == TELEGRAM_NEW_CHAT_LABEL }
            bottom = 0f
            assertEquals(false, actions.perform(caller, frame(), staleNewChat.id, ScreenInput.Press))
            assertFalse(store.uiState.value.newChatDialogOpen)
            assertFalse(targets().any { it.label == TELEGRAM_NEW_CHAT_LABEL })
            bottom = view.height.toFloat()
            val restored = targets().single { it.label == TELEGRAM_SAVED_LABEL }
            assertEquals(true, actions.perform(caller, frame(), restored.id, ScreenInput.Press))
            assertEquals("user:1001", store.uiState.value.loadedChatId)
            assertFalse(probe.calls.any { it.first.endsWith("/send") || it.first.endsWith("/read") })
        }
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun messageActivationOffersItsMenuWithoutCopyingOrReactingInReadOnlyChats() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val clipboard = requireNotNull(controller.get().getSystemService(ClipboardManager::class.java))
            clipboard.clearPrimaryClip()
            val actions = mutableListOf<String>()
            val message = TelegramMessage(
                1L, "chat", 1L, "Plans", out = false, reactions = listOf(TelegramReaction("👍", 2, false)),
            )
            val readOnly = message.copy(id = 2L, chat = "channel", text = "Update")
            view.setContent {
                Column {
                    for (row in listOf(message, readOnly)) {
                        TelegramMessageBubble(
                            row, mediaLoader = null, senderName = null, showGroupAvatarSlot = false,
                            showGroupAvatar = false, senderAvatar = null, replyTarget = null, replyFallbackTitle = "",
                            timeLabel = "12:30", receipt = TelegramReceiptState.NONE, groupedWithPrev = false,
                            groupedWithNext = false, canPost = row.chat == "chat",
                            onLongPress = { actions.add("menu " + row.id) },
                            onTapReaction = { actions.add("reaction " + row.id) },
                            onTapPhoto = { _, _ -> error("Unexpected photo preview") },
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
            val clickable = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            val rows = clickable.filter { it.config[SemanticsActions.OnClick].label == "Show message actions" }
            assertEquals(2, rows.size)
            for (body in listOf("Update", "Plans")) {
                val row = rows.single { it.shows(body) }
                assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
                assertTrue(row.config[SemanticsActions.OnLongClick].action!!.invoke())
            }
            assertNull(clipboard.primaryClip)
            assertEquals(listOf("menu 2", "menu 2", "menu 1", "menu 1"), actions)
            val reaction = clickable.single { it !in rows && it.shows("👍 2") }
            assertTrue(reaction.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("reaction 1", actions.last())
        }
    }
}
