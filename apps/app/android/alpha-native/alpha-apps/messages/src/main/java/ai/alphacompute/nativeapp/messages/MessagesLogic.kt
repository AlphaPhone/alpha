package ai.alphacompute.nativeapp.messages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MessageTransportKind(val label: String) {
    RCS("RCS"),
    SMS("SMS"),
}

data class MessageBubble(
    val id: String,
    val fromMe: Boolean,
    val body: String,
    val timeLabel: String,
    val dateGroup: String = "Today",
    val deliveryLabel: String? = null,
)

data class MessageThread(
    val id: String,
    val senderName: String,
    val phoneNumber: String,
    val transport: MessageTransportKind,
    val lastUpdatedEpochSec: Long,
    val timeLabel: String,
    val unreadCount: Int,
    val isPinned: Boolean = false,
    val isVerificationOtp: Boolean = false,
    val notificationDigestHint: String? = null,
    val messages: List<MessageBubble>,
) {
    val latestBody: String
        get() = messages.lastOrNull()?.body.orEmpty()
}

data class MessagesUiState(
    val threads: List<MessageThread> = defaultMessageThreads(),
    val activeThreadId: String? = null,
    val searchQuery: String = "",
    val composerText: String = "",
    val showNewChatDialog: Boolean = false,
    val showAttachSheet: Boolean = false,
    val digestDismissed: Boolean = false,
) {
    val activeThread: MessageThread?
        get() = activeThreadId?.let { id -> threads.firstOrNull { it.id == id } }
}

/**
 * Pure-Kotlin sorting, search, and privacy-safe grouped notification summary formatter.
 */
object MessagesOrganizer {
    private val otpCodeRegex = Regex("\\b\\d{4,8}\\b")

    /**
     * Sorts threads matching stock Android Messages:
     * 1. Pinned threads first
     * 2. Most recent message timestamp descending
     * 3. Unread threads favored on equal timestamps
     */
    fun sortThreads(threads: List<MessageThread>): List<MessageThread> {
        return threads.sortedWith(
            compareByDescending<MessageThread> { it.isPinned }
                .thenByDescending { it.lastUpdatedEpochSec }
                .thenByDescending { it.unreadCount > 0 }
                .thenBy { it.senderName.lowercase() },
        )
    }

    fun filterThreads(threads: List<MessageThread>, query: String): List<MessageThread> {
        val sorted = sortThreads(threads)
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return sorted
        return sorted.filter { thread ->
            thread.senderName.lowercase().contains(trimmed) ||
                thread.phoneNumber.lowercase().contains(trimmed) ||
                thread.messages.any { it.body.lowercase().contains(trimmed) }
        }
    }

    fun totalUnreadCount(threads: List<MessageThread>): Int =
        threads.sumOf { it.unreadCount.coerceAtLeast(0) }

    fun looksLikeSensitiveOtp(thread: MessageThread): Boolean {
        if (thread.isVerificationOtp) return true
        val latest = thread.latestBody.lowercase()
        val hasCodeKeyword = latest.contains("code") ||
            latest.contains("verification") ||
            latest.contains("otp") ||
            latest.contains("passcode") ||
            latest.contains("2fa")
        return hasCodeKeyword && otpCodeRegex.containsMatchIn(latest)
    }

    /**
     * Builds a concise Android 16 grouped notification summary subtitle for unread threads
     * while strictly excluding 2FA/OTP verification codes from summary text.
     */
    fun buildGroupedNotificationSummary(threads: List<MessageThread>): String? {
        val unreadThreads = sortThreads(threads).filter { it.unreadCount > 0 }
        if (unreadThreads.isEmpty()) return null

        val totalUnread = totalUnreadCount(unreadThreads)
        val safeFragments = unreadThreads
            .filterNot { looksLikeSensitiveOtp(it) }
            .take(2)
            .map { thread ->
                val firstName = thread.senderName.substringBefore(" ")
                val snippet = thread.notificationDigestHint ?: thread.latestBody.take(36)
                "$firstName: $snippet"
            }

        val redactedOtpCount = unreadThreads.count { looksLikeSensitiveOtp(it) }
        val prefix = "$totalUnread unread"
        val details = buildList {
            addAll(safeFragments)
            if (redactedOtpCount > 0) {
                add("1 verification code redacted")
            }
        }
        return if (details.isEmpty()) prefix else "$prefix · ${details.joinToString(" · ")}"
    }
}

fun defaultMessageThreads(): List<MessageThread> = listOf(
    MessageThread(
        id = "msg-maya",
        senderName = "Maya Lin",
        phoneNumber = "(415) 555-0142",
        transport = MessageTransportKind.RCS,
        lastUpdatedEpochSec = 1_764_708_840L,
        timeLabel = "2:14 PM",
        unreadCount = 2,
        isPinned = true,
        notificationDigestHint = "confirmed 4:30 PM sync",
        messages = listOf(
            MessageBubble(
                id = "m-1",
                fromMe = false,
                body = "Hey, still good for the 3:00 design sync?",
                timeLabel = "1:55 PM",
            ),
            MessageBubble(
                id = "m-2",
                fromMe = true,
                body = "Moved our design sync to 4:30 PM today.",
                timeLabel = "2:12 PM",
                deliveryLabel = "Read",
            ),
            MessageBubble(
                id = "m-3",
                fromMe = false,
                body = "4:30 works even better for me.",
                timeLabel = "2:13 PM",
            ),
            MessageBubble(
                id = "m-4",
                fromMe = false,
                body = "I will bring the updated Material 3 type scale sheets.",
                timeLabel = "2:14 PM",
            ),
        ),
    ),
    MessageThread(
        id = "msg-sam",
        senderName = "Sam Patel",
        phoneNumber = "(415) 555-0188",
        transport = MessageTransportKind.RCS,
        lastUpdatedEpochSec = 1_764_707_100L,
        timeLabel = "1:45 PM",
        unreadCount = 1,
        notificationDigestHint = "shared south gate access",
        messages = listOf(
            MessageBubble(
                id = "s-1",
                fromMe = true,
                body = "Heading over to the lab around 5 to grab the test device.",
                timeLabel = "1:30 PM",
                deliveryLabel = "Read",
            ),
            MessageBubble(
                id = "s-2",
                fromMe = false,
                body = "South lobby door is unlocked until 6. Ask front desk for bench 4.",
                timeLabel = "1:45 PM",
            ),
        ),
    ),
    MessageThread(
        id = "msg-elena",
        senderName = "Elena Rostova",
        phoneNumber = "(650) 555-0131",
        transport = MessageTransportKind.RCS,
        lastUpdatedEpochSec = 1_764_701_200L,
        timeLabel = "12:06 PM",
        unreadCount = 0,
        messages = listOf(
            MessageBubble(
                id = "e-1",
                fromMe = false,
                body = "Battery telemetry on the Android 16 build stayed under 1.2%/hr idle.",
                timeLabel = "12:02 PM",
            ),
            MessageBubble(
                id = "e-2",
                fromMe = true,
                body = "Nice — zero GMS background wakeups showing up cleanly.",
                timeLabel = "12:06 PM",
                deliveryLabel = "Delivered · RCS",
            ),
        ),
    ),
    MessageThread(
        id = "msg-david",
        senderName = "David Chen",
        phoneNumber = "(415) 555-0167",
        transport = MessageTransportKind.SMS,
        lastUpdatedEpochSec = 1_764_640_000L,
        timeLabel = "Yesterday",
        unreadCount = 0,
        messages = listOf(
            MessageBubble(
                id = "d-1",
                fromMe = false,
                body = "Are we still doing ramen in Japantown on Saturday?",
                timeLabel = "Yesterday, 7:15 PM",
                dateGroup = "Yesterday",
            ),
            MessageBubble(
                id = "d-2",
                fromMe = true,
                body = "Yes, 7:00 PM works. I will grab a spot on the waitlist.",
                timeLabel = "Yesterday, 7:18 PM",
                dateGroup = "Yesterday",
                deliveryLabel = "Delivered · SMS",
            ),
        ),
    ),
    MessageThread(
        id = "msg-bank",
        senderName = "Mercury Security",
        phoneNumber = "22000",
        transport = MessageTransportKind.SMS,
        lastUpdatedEpochSec = 1_764_630_000L,
        timeLabel = "Yesterday",
        unreadCount = 0,
        isVerificationOtp = true,
        messages = listOf(
            MessageBubble(
                id = "b-1",
                fromMe = false,
                body = "Your verification code is 491820. Do not share this code with anyone.",
                timeLabel = "Yesterday, 4:25 PM",
                dateGroup = "Yesterday",
            ),
        ),
    ),
    MessageThread(
        id = "msg-noah",
        senderName = "Noah Alvarez",
        phoneNumber = "(415) 555-0175",
        transport = MessageTransportKind.RCS,
        lastUpdatedEpochSec = 1_764_550_000L,
        timeLabel = "Mon",
        unreadCount = 0,
        messages = listOf(
            MessageBubble(
                id = "n-1",
                fromMe = false,
                body = "Uploaded the dry vocal stems to the shared folder.",
                timeLabel = "Mon, 5:40 PM",
                dateGroup = "Monday",
            ),
        ),
    ),
)

class MessagesStore(
    initialThreads: List<MessageThread> = defaultMessageThreads(),
) {
    private val _uiState = MutableStateFlow(MessagesUiState(threads = initialThreads))
    val uiState: StateFlow<MessagesUiState> = _uiState.asStateFlow()

    private var messageCounter = 100
    private var epochClock = 1_764_710_000L

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun openThread(threadId: String) {
        _uiState.update { state ->
            val updated = state.threads.map { thread ->
                if (thread.id == threadId) thread.copy(unreadCount = 0) else thread
            }
            state.copy(
                threads = updated,
                activeThreadId = threadId,
                composerText = "",
            )
        }
    }

    fun closeThread() {
        _uiState.update { it.copy(activeThreadId = null, composerText = "", showAttachSheet = false) }
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun dismissDigest() {
        _uiState.update { it.copy(digestDismissed = true) }
    }

    fun setNewChatDialogOpen(open: Boolean) {
        _uiState.update { it.copy(showNewChatDialog = open) }
    }

    fun setAttachSheetOpen(open: Boolean) {
        _uiState.update { it.copy(showAttachSheet = open) }
    }

    fun sendMessage(explicitBody: String? = null) {
        val threadId = _uiState.value.activeThreadId ?: return
        val body = (explicitBody ?: _uiState.value.composerText).trim()
        if (body.isEmpty()) return

        epochClock += 60L
        val bubble = MessageBubble(
            id = "out-${++messageCounter}",
            fromMe = true,
            body = body,
            timeLabel = "Just now",
            dateGroup = "Today",
            deliveryLabel = "Delivered · RCS",
        )

        _uiState.update { state ->
            val updated = state.threads.map { thread ->
                if (thread.id == threadId) {
                    val delivery = if (thread.transport == MessageTransportKind.RCS) "Delivered · RCS" else "Sent · SMS"
                    thread.copy(
                        lastUpdatedEpochSec = epochClock,
                        timeLabel = "Now",
                        unreadCount = 0,
                        messages = thread.messages + bubble.copy(deliveryLabel = delivery),
                    )
                } else {
                    thread
                }
            }
            state.copy(
                threads = updated,
                composerText = if (explicitBody == null) "" else state.composerText,
                showAttachSheet = false,
            )
        }
    }

    fun startOrOpenChat(recipientName: String, phoneNumber: String, initialMessage: String = "") {
        val cleanName = recipientName.trim().ifEmpty { phoneNumber.trim() }
        val cleanPhone = phoneNumber.trim().ifEmpty { cleanName }
        if (cleanName.isEmpty()) return

        val existing = _uiState.value.threads.firstOrNull {
            it.senderName.equals(cleanName, ignoreCase = true) ||
                (cleanPhone.filter(Char::isDigit).length >= 7 &&
                    it.phoneNumber.filter(Char::isDigit).endsWith(cleanPhone.filter(Char::isDigit).takeLast(7)))
        }
        if (existing != null) {
            openThread(existing.id)
            if (initialMessage.isNotBlank()) {
                sendMessage(initialMessage)
            }
            _uiState.update { it.copy(showNewChatDialog = false) }
            return
        }

        epochClock += 60L
        val newId = "msg-${++messageCounter}"
        val initialMessages = if (initialMessage.isNotBlank()) {
            listOf(
                MessageBubble(
                    id = "init-${++messageCounter}",
                    fromMe = true,
                    body = initialMessage.trim(),
                    timeLabel = "Now",
                    dateGroup = "Today",
                    deliveryLabel = "Delivered · RCS",
                ),
            )
        } else {
            emptyList()
        }

        val created = MessageThread(
            id = newId,
            senderName = cleanName,
            phoneNumber = cleanPhone,
            transport = MessageTransportKind.RCS,
            lastUpdatedEpochSec = epochClock,
            timeLabel = "Now",
            unreadCount = 0,
            messages = initialMessages,
        )

        _uiState.update { state ->
            state.copy(
                threads = listOf(created) + state.threads,
                activeThreadId = newId,
                showNewChatDialog = false,
                composerText = "",
            )
        }
    }
}
