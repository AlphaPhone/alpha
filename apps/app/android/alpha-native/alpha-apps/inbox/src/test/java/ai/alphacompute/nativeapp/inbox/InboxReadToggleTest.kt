package ai.alphacompute.nativeapp.inbox

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
class InboxReadToggleTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private val account = GoogleMailAccount("a", "", true, listOf("google.gmail.triage", "google.gmail.manage"))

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
