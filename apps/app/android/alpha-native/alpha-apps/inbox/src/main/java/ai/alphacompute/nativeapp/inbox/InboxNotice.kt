// spec/app/inbox/notices.md, "Story: Open my message from a notice"
package ai.alphacompute.nativeapp.inbox

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class InboxNotice(
    val token: String,
    val accountId: String,
    val messageId: String,
    val threadId: String,
    val question: Boolean,
) {
    fun matches(message: MailSummary): Boolean =
        message.id == messageId && message.threadId == threadId && message.draftId == null

    fun matches(review: InboxEmailReview): Boolean =
        question && accountId == review.accountId && messageId == review.messageId && threadId == review.threadId

    companion object {
        private val id = Regex("[A-Za-z0-9_-]{1,256}")
        private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun validReceipt(receipt: String?) = receipt != null && uuid.matches(receipt)

        fun parse(result: JSONObject?): InboxNotice? {
            if (result == null) return null
            fun key(name: String) = (result.opt(name) as? String)?.takeIf { id.matches(it) }
            return InboxNotice(
                key("token")?.takeIf(::validReceipt) ?: return null,
                key("grantId") ?: return null,
                key("messageId") ?: return null,
                key("threadId") ?: return null,
                result.opt("question") as? Boolean ?: return null,
            )
        }
    }
}

// spec/app/inbox/notices.md, "Story: Open my message from a notice"
internal class InboxNoticeOpening(
    private val scope: CoroutineScope,
    val receipt: String,
    val reader: Long,
    private val finished: (InboxNoticeOpening, Boolean) -> Unit,
) {
    private var closed = false
    private var work: Job? = null
    private val deadline = scope.launch {
        delay(30_000L)
        cancelOpening(unavailable = true)
    }

    fun start(open: suspend () -> Unit) {
        if (closed || work != null) return
        work = scope.launch {
            try {
                open()
            } finally {
                finish(false)
            }
        }
    }

    fun reject() = finish(true)

    fun cancelOpening(unavailable: Boolean = false) {
        finish(unavailable)
        work?.cancel()
    }

    private fun finish(unavailable: Boolean) {
        if (closed) return
        closed = true
        deadline.cancel()
        finished(this, unavailable)
    }
}
