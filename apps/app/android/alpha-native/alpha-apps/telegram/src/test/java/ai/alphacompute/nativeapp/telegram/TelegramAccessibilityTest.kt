package ai.alphacompute.nativeapp.telegram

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
import org.junit.Assert.assertEquals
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
