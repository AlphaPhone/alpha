package ai.alphacompute.nativeapp.chatkit

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes foreground notice updates while replacing queued visits with the latest visible one. */
class ConversationPresence<T : Any>(
    initiallyResumed: Boolean = true,
    private val report: suspend (T?) -> Unit,
) {
    private val sending = Mutex()
    private var selected: T? = null
    private var change = 0L
    private var lastReport: Long? = null
    var isResumed: Boolean = initiallyResumed
        private set

    suspend fun select(chat: T?) {
        if (selected == chat) return
        selected = chat
        if (isResumed) publish()
    }

    suspend fun clear() = select(null)

    suspend fun setResumed(resumed: Boolean) {
        if (isResumed == resumed) return
        isResumed = resumed
        if (selected != null) publish()
    }

    suspend fun renew(force: Boolean = false) {
        if (!force) {
            if (!isResumed || selected == null || sending.isLocked) return
            val previous = lastReport
            if (previous != null && System.nanoTime() - previous < 60_000_000_000L) return
        }
        publish()
    }

    private suspend fun publish() {
        val revision = ++change
        sending.withLock {
            if (revision != change) return
            val visible = selected.takeIf { isResumed }
            report(visible)
            lastReport = if (visible == null) null else System.nanoTime()
        }
    }
}
