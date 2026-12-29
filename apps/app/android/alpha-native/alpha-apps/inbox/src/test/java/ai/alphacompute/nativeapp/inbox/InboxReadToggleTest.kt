package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import android.graphics.Insets
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class InboxReadToggleTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private val account = GoogleMailAccount("a", "", true, listOf("google.gmail.triage", "google.gmail.manage"))

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun aLongReplyRemainsEditableAfterAskAlphaFillsTheVisibleMessageField() = runBlocking {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val cache = InMemoryInboxCachePersistence().apply { saveAccounts(listOf(account.copy(email = "me@example.org"))) }
            val store = InboxStore(InboxCloudClient(AndroidPlatformCloudProbe(controller.get()) { false }), cache)
            val reply = ComposeDraft(mode = ComposeMode.REPLY, toText = "friend@example.org", subject = "Re: Notes", replyMessageId = "first")
            assertTrue(store.openCompose(reply))
            val placements = ScreenPlacements(InboxGroup.MAIN) {}
            view.setContent {
                val state = store.uiState.collectAsState().value
                CompositionLocalProvider(LocalInboxPlacements provides placements) {
                    InboxComposeView(
                        draft = requireNotNull(state.composeDraft), pendingReplacement = null, unconfirmedSend = null,
                        canReplace = true, fromEmail = state.composeAccount?.email, senderChoices = emptyList(),
                        isSending = false, canSend = false, snackbarHostState = remember { SnackbarHostState() },
                        onSelectSender = {}, onUpdateDraft = store::updateComposeDraft, onSend = { error("Unexpected send") },
                        onClose = {}, onDiscard = null, onConfirmReplaceDraft = {}, onDismissPendingDraft = {},
                    )
                }
            }
            val visit = InboxVisit()
            fun drawn(): InboxScreenFrame {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 360, 800)
                val root = view.getChildAt(0) as ViewRootForTest
                root.measureAndLayoutForTest()
                val state = store.uiState.value
                val message = root.semanticsOwner.rootSemanticsNode.walk().single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(INBOX_BODY)
                }
                assertEquals(requireNotNull(state.composeDraft).bodyText, message.config[SemanticsProperties.EditableText].text)
                return InboxScreenFrame(state, placements.visible(InboxGroup.MAIN), visit = visit)
            }
            val assistant = Any()
            val actions = ScreenActions<Any, InboxScreenFrame> { frame ->
                store.inboxScreenSurface(frame, this) { expected, matches ->
                    val current = drawn()
                    true.takeIf { current.state === expected && matches(current) }
                }
            }
            fun keyboard(bottom: Int) {
                view.getChildAt(0).dispatchApplyWindowInsets(
                    WindowInsets.Builder()
                        .setVisible(WindowInsets.Type.ime(), true)
                        .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, bottom))
                        .build(),
                )
            }
            drawn()
            view.dispatchWindowFocusChanged(true)
            keyboard(128)
            assertTrue(INBOX_BODY in drawn().visible)
            view.dispatchWindowFocusChanged(false)
            drawn()
            keyboard(500)
            for (message in listOf("A private line\n".repeat(50), "Shorter reply")) {
                val before = drawn()
                val target = requireNotNull(actions.offer(assistant, before)).targets.single { it.label == INBOX_BODY }
                assertEquals(true, actions.perform(assistant, before, target.id, ScreenInput.Fill(message)))
                assertEquals(reply.copy(bodyText = message), store.uiState.value.composeDraft)
                assertEquals(mapOf("mode" to "reply"), InboxContextBuilder.fromState(store.uiState.value).metadata)
                assertEquals(false, actions.perform(assistant, before, target.id, ScreenInput.Fill("stale")))
            }
            view.dispatchWindowFocusChanged(true)
            assertFalse(INBOX_BODY in drawn().visible)
            keyboard(128)
            assertTrue(INBOX_BODY in drawn().visible)
        }
    }

    private fun reader(unread: Boolean): InboxUiState {
        val selected = MailSummary(
            id = "selected", threadId = "thread", subject = "", from = "", to = emptyList(),
            snippet = "", receivedAt = "", labels = emptyList(), isUnread = unread, isStarred = false,
        )
        val later = selected.copy(id = "later", isUnread = !unread)
        return InboxUiState(
            activeAccountId = account.connectionId, accounts = listOf(account),
            connectionStatus = InboxConnectionStatus.CONNECTED,
            selectedMessageId = selected.id,
            threadMessages = listOf(MailFullMessage(selected, "First"), MailFullMessage(later, "Second")),
        )
    }

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    @Test
    fun accessibleActionFollowsTheSelectedMessageRatherThanTheLastInTheThread() {
        for ((unread, label) in listOf(true to "Mark read", false to "Mark unread")) {
            val state = reader(unread)
            assertEquals("selected", state.readTarget?.id)
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
                var taps = 0
                val view = ComposeView(controller.get())
                controller.get().setContentView(view)
                view.setContent { InboxReadToggle(state) { taps++ } }
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 320, 64)
                val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
                val button = nodes.single { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
                assertEquals(listOf(label), button.config[SemanticsProperties.ContentDescription])
                assertFalse(button.config.contains(SemanticsProperties.Disabled))
                assertTrue(button.boundsInRoot.width >= 48f && button.boundsInRoot.height >= 48f)
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(1, taps)
            }
        }
    }

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    @Test
    fun noReadTargetForPreviewsMissingOrAmbiguousMessagesOrInsufficientAccess() {
        val state = reader(true)
        val selected = state.threadMessages.first()
        assertNull(state.copy(isLoadingThread = true).readTarget)
        assertNull(state.copy(threadMessages = listOf(selected.copy(previewOnly = true))).readTarget)
        assertNull(state.copy(threadMessages = listOf(selected, selected)).readTarget)
        assertNull(state.copy(selectedMessageId = "missing").readTarget)
        assertNull(state.copy(connectionStatus = InboxConnectionStatus.OFFLINE_CACHE).readTarget)
        assertNull(state.copy(accounts = listOf(account.copy(capabilities = listOf("google.gmail.triage")))).readTarget)
    }
}
