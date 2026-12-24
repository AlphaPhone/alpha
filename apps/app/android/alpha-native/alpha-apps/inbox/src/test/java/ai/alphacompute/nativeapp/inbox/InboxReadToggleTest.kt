package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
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

    // spec/app/inbox/drafts.md, "Story: Write a message"
    @Test
    fun anEmailLinkFillsTheDraftFromItsAddressAndExtrasAndShowsEveryRecipient() {
        fun link(uri: String) = Intent(Intent.ACTION_SENDTO, Uri.parse(uri))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf("a@example.org", "b@example.org"))
            .putExtra(Intent.EXTRA_SUBJECT, "Note")
            .putExtra(Intent.EXTRA_TEXT, SpannableString("Shared text"))
        assertEquals(
            ComposeDraft(toText = "a@example.org, b@example.org", subject = "Note", bodyText = "Shared text"),
            link("mailto:").composeDraft(),
        )
        assertEquals(ComposeDraft(), Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).composeDraft())
        assertNull(Intent(Intent.ACTION_MAIN).composeDraft())

        var draft = requireNotNull(link("mailto:shop@example.org?subject=Order&bcc=hidden@example.org").composeDraft())
        assertEquals(
            ComposeDraft(toText = "shop@example.org", bccText = "hidden@example.org", subject = "Order", bodyText = "Shared text"),
            draft,
        )
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalInboxPlacements provides ScreenPlacements(InboxGroup.MAIN) {}) {
                    InboxComposeView(
                        draft = draft, pendingReplacement = null, unconfirmedSend = null, canReplace = true,
                        fromEmail = "me@example.org", senderChoices = emptyList(), isSending = false, canSend = true,
                        snackbarHostState = SnackbarHostState(), onSelectSender = {}, onUpdateDraft = { draft = it(draft) },
                        onSend = {}, onClose = {}, onDiscard = null, onConfirmReplaceDraft = {}, onDismissPendingDraft = {},
                    )
                }
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val hidden = nodes.single { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "hidden@example.org" }
            assertTrue(hidden.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("")))
            assertEquals("", draft.bccText)
        }
    }
}
