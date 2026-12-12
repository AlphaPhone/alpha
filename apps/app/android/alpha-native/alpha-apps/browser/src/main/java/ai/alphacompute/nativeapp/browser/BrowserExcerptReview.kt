package ai.alphacompute.nativeapp.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BrowserReviewWords(
    val question: String,
    val excerpt: String,
    val truncated: Boolean,
) {
    fun draft(): String? {
        if (question.isBlank() || excerpt.isBlank() || question.length > 1000 ||
            excerpt.length > BrowserPageTextSanitizer.MAX_REVIEW_CHARS
        ) return null
        val draft = question + "\n\n" + excerpt
        return draft.takeUnless(BrowserPageTextSanitizer::sensitiveDraft)
    }
}

internal class BrowserExcerptReview(private val read: suspend (BrowserTab) -> ExtractedPagePayload?) {
    data class State(val visit: Any, val words: BrowserReviewWords? = null)

    private val current = MutableStateFlow<State?>(null)
    val state = current.asStateFlow()
    private var choice: CompletableDeferred<String>? = null

    private suspend fun checked(page: BrowserTab): SanitizedPageText? {
        val content = BrowserReadDeadline().read { read(page) } ?: return null
        if (content.sensitiveWithheld) return null
        return BrowserPageTextSanitizer.sanitize(
            content.text, content.truncated, BrowserPageTextSanitizer.MAX_REVIEW_CHARS,
        ).takeUnless { it.sensitiveWithheld }
    }

    suspend fun review(page: BrowserTab): String? {
        if (current.value != null || !page.canAskAlpha) return null
        val visit = Any()
        val selected = CompletableDeferred<String>()
        current.value = State(visit)
        choice = selected
        return try {
            val content = checked(page) ?: return null
            current.value = State(visit, BrowserReviewWords("", content.text, content.truncated))
            val draft = selected.await()
            draft.takeIf { checked(page) == content }
        } finally {
            selected.cancel()
            choice = null
            current.value = null
        }
    }

    fun edit(visit: Any, question: String? = null, excerpt: String? = null) {
        val editing = current.value?.takeIf { it.visit === visit } ?: return
        val words = editing.words ?: return
        if (question != null && question.length > 1000 ||
            excerpt != null && excerpt.length > BrowserPageTextSanitizer.MAX_REVIEW_CHARS
        ) return
        current.value = editing.copy(words = words.copy(
            question = question ?: words.question, excerpt = excerpt ?: words.excerpt,
        ))
    }

    fun confirm(shown: State): Boolean {
        if (current.value !== shown) return false
        val draft = shown.words?.draft() ?: return false
        current.value = State(shown.visit)
        return choice?.complete(draft) == true
    }
}

@Composable
internal fun BrowserReviewDialog(
    review: BrowserExcerptReview,
    state: BrowserExcerptReview.State,
    dismiss: () -> Unit,
) {
    val words = state.words
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = dismiss,
        title = { Text("Ask Alpha about this page") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (words == null) {
                    Text("Checking the page…")
                } else {
                    Text("The website supplied this unverified text. Only your question and edited excerpt go into the draft.")
                    if (words.truncated) Text("The excerpt is shortened.")
                    OutlinedTextField(
                        value = words.question,
                        onValueChange = { review.edit(state.visit, question = it) },
                        label = { Text("Question") },
                        maxLines = 3,
                    )
                    OutlinedTextField(
                        value = words.excerpt,
                        onValueChange = { review.edit(state.visit, excerpt = it) },
                        label = { Text("Excerpt") },
                        minLines = 3, maxLines = 8,
                    )
                    if (words.question.isNotBlank() && words.excerpt.isNotBlank() && words.draft() == null) {
                        Text("Remove sensitive information before continuing.")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = words?.draft() != null, onClick = { review.confirm(state) }) { Text("Add to chat") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
