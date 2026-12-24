// spec/app/inbox/message.md, "Story: Ask Alpha about a message"
package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.ReviewedEmail
import ai.alphacompute.nativeapp.common.ipc.ReviewedEmailTurn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch

internal class InboxEmailReview private constructor(
    val accountId: String,
    val messageId: String,
    val threadId: String,
    private val revision: String,
    val email: ReviewedEmail,
) {
    fun matches(state: InboxUiState): Boolean =
        state.activeAccount?.connectionId == accountId && state.selectedMessageId == messageId &&
            state.connectionStatus == InboxConnectionStatus.CONNECTED && state.composeDraft == null &&
            !state.isLoadingThread && !state.isOperating && matches(state.threadMessages)

    fun matches(messages: List<MailFullMessage>): Boolean {
        val message = messages.singleOrNull { it.summary.id == messageId } ?: return false
        return message.summary.threadId == threadId && message.summary.historyId == revision &&
            message.summary.draftId == null && message.summary.from == email.from && message.summary.to == email.to &&
            message.summary.shownSubject == email.subject && message.bodyText == email.bodyText
    }

    companion object {
        fun from(state: InboxUiState, selected: MailSummary): InboxEmailReview? {
            val account = state.activeAccount ?: return null
            val message = state.threadMessages.singleOrNull { it.summary == selected } ?: return null
            val revision = selected.historyId?.takeIf { it.isNotBlank() } ?: return null
            val email = ReviewedEmail.create(selected.from, selected.to, selected.shownSubject, message.bodyText) ?: return null
            return InboxEmailReview(account.connectionId, selected.id, selected.threadId, revision, email)
                .takeIf { it.matches(state) }
        }
    }
}

@Composable
internal fun InboxReviewDialog(
    review: InboxEmailReview,
    onDismiss: () -> Unit,
    onSend: suspend (ReviewedEmailTurn) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var question by remember(review) { mutableStateOf("") }
    var checking by remember(review) { mutableStateOf(false) }
    var failed by remember(review) { mutableStateOf(false) }
    val email = review.email
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = onDismiss,
        title = { Text("Ask Alpha about this email") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Only the fields below and your question go to Alpha. Attachments stay in Inbox.")
                Text("From " + email.from)
                Text("To " + email.to.joinToString(", "))
                Text(email.subject, style = MaterialTheme.typography.titleSmall)
                Text(email.bodyText)
                OutlinedTextField(
                    value = question,
                    onValueChange = { if (it.length <= 4096) question = it },
                    label = { Text("Your question") },
                    enabled = !checking && !failed,
                )
                if (failed) Text("Couldn’t confirm this email or reach Alpha. Reopen the message and try again.")
            }
        },
        confirmButton = {
            TextButton(
                enabled = !checking && !failed && question.isNotBlank(),
                onClick = {
                    val turn = ReviewedEmailTurn.create(question, email) ?: return@TextButton
                    if (checking || failed) return@TextButton
                    checking = true
                    scope.launch {
                        if (onSend(turn)) onDismiss() else {
                            checking = false
                            failed = true
                            question = ""
                        }
                    }
                },
            ) { Text(if (checking) "Checking email…" else "Send to Alpha") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
