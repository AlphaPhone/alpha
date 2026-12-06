package ai.alphacompute.nativeapp.messages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MessageTransportKind(val label: String, val composerLabel: String) {
    RCS("RCS", "RCS message"),
    SMS("SMS", "Text message"),
}

enum class MessagesDataSource {
    SYSTEM_TELEPHONY,
    LOCAL_PREVIEW,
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

data class NewChatDraft(
    val recipient: String = "",
    val phoneNumber: String = "",
    val message: String = "",
)

enum class NewChatField { RECIPIENT, PHONE_NUMBER, MESSAGE }

class MessageAttachmentVisit internal constructor(val threadId: String)

data class MessagesUiState(
    val threads: List<MessageThread> = defaultMessageThreads(),
    val dataSource: MessagesDataSource = MessagesDataSource.LOCAL_PREVIEW,
    val permissions: SmsPermissionsSnapshot = SmsPermissionsSnapshot(),
    val activeThreadId: String? = null,
    val searchQuery: String = "",
    val composerText: String = "",
    val newChatDraft: NewChatDraft? = null,
    val attachmentVisit: MessageAttachmentVisit? = null,
    val digestDismissed: Boolean = false,
) {
    val activeThread: MessageThread?
        get() = activeThreadId?.let { id -> threads.firstOrNull { it.id == id } }
}

/**
 * Pure-Kotlin sorting, search, and fail-closed OTP-redacting grouped notification summary formatter.
 */
object MessagesOrganizer {
    private val otpCodeRegex = Regex("\\b\\d{4,8}\\b")
    private val otpKeywords = listOf(
        "code",
        "verification",
        "verify",
        "otp",
        "passcode",
        "2fa",
        "one-time",
        "one time",
        "security pin",
        "login pin",
        "sign-in",
        "auth",
    )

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

    /**
     * Fail-closed 2FA / OTP detector applied before any unread notification summary formatting.
     */
    fun looksLikeSensitiveOtp(thread: MessageThread): Boolean {
        if (thread.isVerificationOtp) return true
        val digitsOnlySender = thread.phoneNumber.filter(Char::isDigit)
        val isShortCodeSender = digitsOnlySender.length in 3..6
        return thread.messages.takeLast(3).any { msg ->
            if (msg.fromMe) return@any false
            val lower = msg.body.lowercase()
            val hasCodeDigits = otpCodeRegex.containsMatchIn(lower)
            val hasKeyword = otpKeywords.any { lower.contains(it) }
            hasCodeDigits && (hasKeyword || isShortCodeSender)
        }
    }

    fun redactSensitiveTokens(text: String): String {
        return otpCodeRegex.replace(text, "••••••")
    }

    /**
     * Builds a concise Android 16 grouped notification summary subtitle for unread threads
     * while strictly redacting 2FA/OTP verification codes fail-closed.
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
                val rawSnippet = thread.notificationDigestHint ?: thread.latestBody.take(36)
                "$firstName: ${redactSensitiveTokens(rawSnippet)}"
            }

        val redactedOtpCount = unreadThreads.count { looksLikeSensitiveOtp(it) }
        val prefix = "$totalUnread unread"
        val details = buildList {
            addAll(safeFragments)
            if (redactedOtpCount == 1) {
                add("1 verification code redacted")
            } else if (redactedOtpCount > 1) {
                add("$redactedOtpCount verification codes redacted")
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
                body = "Nice - zero GMS background wakeups showing up cleanly.",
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
    private val smsProvider: SmsSystemProvider = NoOpSmsSystemProvider(),
    initialThreads: List<MessageThread> = defaultMessageThreads(),
) {
    private val _uiState = MutableStateFlow(MessagesUiState(threads = initialThreads))
    val uiState: StateFlow<MessagesUiState> = _uiState.asStateFlow()

    private var messageCounter = 100
    private var epochClock = 1_764_710_000L

    /**
     * Reads real Android `Telephony.Sms` threads when `READ_SMS` is granted and device SMS exist;
     * keeps clean local preview state only when ungranted or empty.
     */
    fun refreshFromSystemTelephony() {
        val perms = smsProvider.permissionsSnapshot()
        val sysThreads = if (perms.readSms) smsProvider.readSystemThreads() else null
        val useSystem = !sysThreads.isNullOrEmpty()
        _uiState.update { state ->
            state.copy(
                permissions = perms,
                threads = if (useSystem) sysThreads!! else state.threads,
                dataSource = if (useSystem) MessagesDataSource.SYSTEM_TELEPHONY else MessagesDataSource.LOCAL_PREVIEW,
            )
        }
    }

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
                attachmentVisit = null,
            )
        }
    }

    fun closeThread() {
        _uiState.update { it.copy(activeThreadId = null, composerText = "", attachmentVisit = null) }
    }

    fun updateComposer(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun dismissDigest() {
        _uiState.update { it.copy(digestDismissed = true) }
    }

    fun setNewChatDialogOpen(open: Boolean) {
        _uiState.update { state ->
            state.copy(
                newChatDraft = if (open) state.newChatDraft ?: NewChatDraft() else null,
                attachmentVisit = state.attachmentVisit.takeUnless { open },
            )
        }
    }

    fun updateNewChatDraft(field: NewChatField, value: String) {
        _uiState.update { state ->
            val draft = state.newChatDraft ?: return@update state
            state.copy(newChatDraft = when (field) {
                NewChatField.RECIPIENT -> draft.copy(recipient = value)
                NewChatField.PHONE_NUMBER -> draft.copy(phoneNumber = value)
                NewChatField.MESSAGE -> draft.copy(message = value)
            })
        }
    }

    fun setAttachSheetOpen(open: Boolean) {
        _uiState.update { state ->
            val visit = if (open) state.attachmentVisit ?: state.activeThread?.let { MessageAttachmentVisit(it.id) } else null
            state.copy(attachmentVisit = visit)
        }
    }

    /**
     * Sends a message strictly when triggered by an explicit user tap (`userInitiatedTap = true`).
     * Non-user-initiated calls are rejected fail-closed and NEVER call `SmsManager`.
     */
    fun sendMessage(
        explicitBody: String? = null,
        userInitiatedTap: Boolean = true,
    ): SmsDispatchOutcome {
        if (!userInitiatedTap) return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
        val thread = _uiState.value.activeThread ?: return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
        val body = (explicitBody ?: _uiState.value.composerText).trim()
        if (body.isEmpty()) return SmsDispatchOutcome.BLOCKED_SAFETY_GATE

        val outcome = smsProvider.sendUserInitiatedSms(
            destinationAddress = thread.phoneNumber,
            body = body,
            userInitiatedTap = true,
        )
        if (outcome == SmsDispatchOutcome.BLOCKED_SAFETY_GATE) {
            return outcome
        }

        epochClock += 60L
        val delivery = when {
            outcome == SmsDispatchOutcome.SENT_VIA_CARRIER -> "Sent · SMS"
            thread.transport == MessageTransportKind.RCS -> "Delivered · RCS"
            else -> "Saved locally"
        }
        val bubble = MessageBubble(
            id = "out-${++messageCounter}",
            fromMe = true,
            body = body,
            timeLabel = "Just now",
            dateGroup = "Today",
            deliveryLabel = delivery,
        )

        _uiState.update { state ->
            val updated = state.threads.map { candidate ->
                if (candidate.id == thread.id) {
                    candidate.copy(
                        lastUpdatedEpochSec = epochClock,
                        timeLabel = "Now",
                        unreadCount = 0,
                        messages = candidate.messages + bubble,
                    )
                } else {
                    candidate
                }
            }
            state.copy(
                threads = updated,
                composerText = if (explicitBody == null) "" else state.composerText,
                attachmentVisit = null,
            )
        }
        return outcome
    }

    /**
     * Opens or creates a conversation. Only dispatches `initialMessage` when `userInitiatedSend`
     * is explicitly true (e.g., tapping Start inside the New Conversation dialog); intent launches
     * (`ACTION_SENDTO`) only pre-fill the composer and NEVER auto-send.
     */
    fun startOrOpenChat(
        recipientName: String,
        phoneNumber: String,
        initialMessage: String = "",
        userInitiatedSend: Boolean = false,
    ) {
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
                if (userInitiatedSend) {
                    sendMessage(explicitBody = initialMessage, userInitiatedTap = true)
                } else {
                    updateComposer(initialMessage.trim())
                }
            }
            setNewChatDialogOpen(false)
            return
        }

        epochClock += 60L
        val newId = "msg-${++messageCounter}"
        val created = MessageThread(
            id = newId,
            senderName = cleanName,
            phoneNumber = cleanPhone,
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = epochClock,
            timeLabel = "Now",
            unreadCount = 0,
            messages = emptyList(),
        )

        _uiState.update { state ->
            state.copy(
                threads = listOf(created) + state.threads,
                activeThreadId = newId,
                newChatDraft = null,
                attachmentVisit = null,
                composerText = if (userInitiatedSend) "" else initialMessage.trim(),
            )
        }

        if (userInitiatedSend && initialMessage.isNotBlank()) {
            sendMessage(explicitBody = initialMessage, userInitiatedTap = true)
        }
    }
}
