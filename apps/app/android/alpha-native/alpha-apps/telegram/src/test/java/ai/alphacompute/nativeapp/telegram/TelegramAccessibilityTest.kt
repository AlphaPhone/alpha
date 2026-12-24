package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import android.content.ClipboardManager
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun aNewMessageScrollsIntoViewWhenItPushesTheOldestOffTheHistoryPage() {
        fun page(ids: LongRange) = ids.map { TelegramMessage(it, "user:2", 1_700_000_000L + it, "Message $it", out = false) }
        val state = mutableStateOf(
            TelegramUiState(
                status = TelegramAccountStatus(
                    configured = true, stage = TelegramAuthStage.AUTHENTICATED, user = TelegramUser(7L, "Nubs"),
                ),
                chats = listOf(TelegramChat("user:2", "Alex Rivera")), activeChatId = "user:2",
                loadedChatId = "user:2", messages = page(1L..60L),
            ),
        )
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val clock = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + clock
            val recomposer = Recomposer(context)
            val view = ComposeView(controller.get())
            view.setParentCompositionContext(recomposer)
            controller.get().setContentView(view)
            view.setContent {
                TelegramScreen(
                    uiState = state.value, chatVisit = 1L, messageFields = ScreenPlacements(1L) {},
                    onRetryStatus = {}, onSelectCountry = {}, onPhoneChange = {}, onSubmitPhone = {}, onCodeChange = {},
                    onSubmitCode = {}, onResendCode = {}, onPasswordChange = {}, onSubmitPassword = {}, onStartQr = {},
                    onBackToPhone = {}, onFilterChange = {}, onSearchChange = {}, savedRows = ScreenPlacements("") {},
                    onSearchPlaced = { _, _ -> }, onRunSearch = {}, onOpenChat = {}, onCloseChat = {},
                    onComposerChange = {}, onSendMessage = {}, onRequestAiDraft = {}, onPhotoViewerChange = {},
                    onToggleMute = {}, onInChatSearchToggle = {}, onInChatSearchQueryChange = {},
                    onInChatSearchPlaced = { _, _ -> }, onRunInChatSearch = {}, onNewChatDialogChange = {},
                    onChatsMenuChange = {}, onNewChatUsernameChange = {}, onResolveNewChat = {}, onApproveProposal = {},
                    onDeclineProposal = {}, onSignOutConfirmChange = {}, onSignOut = {}, onDismissBanner = {},
                )
            }
            val main = shadowOf(Looper.getMainLooper())
            var time = 0L
            fun settle(): List<SemanticsNode> {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 320, 640)
                val root = view.getChildAt(0) as ViewRootForTest
                repeat(120) {
                    Snapshot.sendApplyNotifications()
                    main.idle()
                    time += 16_666_667L
                    clock.sendFrame(time)
                    main.idle()
                    root.measureAndLayoutForTest()
                }
                return root.semanticsOwner.rootSemanticsNode.walk()
            }
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            try {
                assertTrue(settle().any { it.shows("Message 60") })
                state.value = state.value.copy(messages = page(2L..61L))
                val newest = settle().single { it.shows("Message 61") }
                assertEquals(newest.size.height.toFloat(), newest.boundsInRoot.height)
            } finally {
                view.disposeComposition()
                recomposer.cancel()
                runner.cancel()
            }
        }
    }
}
