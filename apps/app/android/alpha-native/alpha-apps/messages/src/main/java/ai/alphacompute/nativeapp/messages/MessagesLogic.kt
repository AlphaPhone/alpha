package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import ai.alphacompute.notifications.NotificationPrivacyFilter
import ai.alphacompute.notifications.NotificationPrivacyFilter.Sensitivity
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
    PROVIDER_UNAVAILABLE,
    PERMISSION_REQUIRED,
}

data class MessageBubble(
    val id: String,
    val fromMe: Boolean,
    val body: String,
    val timeLabel: String,
    val dateGroup: String = "Today",
    val deliveryLabel: String? = null,
    val timestampEpochMs: Long = 0L,
    val media: MessageMedia? = null,
    val unread: Boolean = false,
    val notice: MessageNotice? = null,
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

    internal val privateContent: Boolean by lazy { MessagesOrganizer.hasPrivateContent(this, includeFinancial = true) }

    internal val canLoadHistory: Boolean by lazy {
        canOpenReadConversation() && messages.none { it.unread }
    }
}

data class NewChatDraft(
    val recipient: String = "",
    val phoneNumber: String = "",
    val message: String = "",
    val visit: NewChatVisit = NewChatVisit(),
    internal val revision: Long = 0,
) {
    internal fun value(field: NewChatField): String = when (field) {
        NewChatField.RECIPIENT -> recipient
        NewChatField.PHONE_NUMBER -> phoneNumber
        NewChatField.MESSAGE -> message
    }

    internal fun edit(field: NewChatField, value: String): NewChatDraft {
        if (this.value(field) == value) return this
        return when (field) {
            NewChatField.RECIPIENT -> copy(recipient = value, revision = revision + 1)
            NewChatField.PHONE_NUMBER -> copy(phoneNumber = value, revision = revision + 1)
            NewChatField.MESSAGE -> copy(message = value, revision = revision + 1)
        }
    }
}

class NewChatVisit internal constructor()

enum class NewChatField { RECIPIENT, PHONE_NUMBER, MESSAGE }

class MessageAttachmentVisit internal constructor(val threadId: String)

class ReadConversationVisit internal constructor(
    val thread: MessageThread,
    val query: String,
) {
    internal fun accepts(current: MessageThread) =
        thread == current || current.includesEarlierHistoryOf(thread)
}

// spec/app/messages/index.md, "A message notification opens its exact conversation once access is available"
data class MessageNoticeAnchor(val target: MessageNotice, val shown: Boolean = false) {
    val pending get() = target.takeUnless { shown }
}

data class MessagesUiState(
    val threads: List<MessageThread> = emptyList(),
    val dataSource: MessagesDataSource = MessagesDataSource.PERMISSION_REQUIRED,
    val permissions: SmsPermissionsSnapshot = SmsPermissionsSnapshot(),
    val activeThreadId: String? = null,
    val searchQuery: String = "",
    val composerText: String = "",
    val newChatDraft: NewChatDraft? = null,
    val attachmentVisit: MessageAttachmentVisit? = null,
    val lastSendError: String? = null,
    val isDraftingReply: Boolean = false,
    internal val draftRevision: Long = 0L,
    internal val draftOwner: String? = null,
    internal val conversationVisit: Long = 0L,
    val replyDraftStatus: String? = null,
    val readConversationVisit: ReadConversationVisit? = null,
    val moreThreads: Boolean = false,
    val earlierMessages: Boolean = false,
    val unreadTotal: Int? = null,
    val noticeAnchor: MessageNoticeAnchor? = null,
    val noticeMissing: Boolean = false,
    internal val pageRevision: Long = 0L,
) {
    internal val handlesBack: Boolean
        get() = attachmentVisit == null && newChatDraft == null && (activeThreadId != null || searchQuery.isNotEmpty())

    val activeThread: MessageThread?
        get() = activeThreadId?.let { id -> threads.firstOrNull { it.id == id } }
}

data class ParsedSmsIntent(
    val recipients: List<String> = emptyList(),
    val body: String = "",
) {
    val primaryRecipient: String?
        get() = recipients.firstOrNull()
}

object SmsIntentParser {
    private val supportedSchemes = setOf("sms", "smsto", "mms", "mmsto")

    fun parse(
        action: String?,
        dataUri: String?,
        smsBodyExtra: String?,
        extraText: String?,
    ): ParsedSmsIntent? {
        if (action != "android.intent.action.SENDTO" &&
            action != "android.intent.action.VIEW" &&
            action != "android.intent.action.SEND" &&
            action != "android.intent.action.RESPOND_VIA_MESSAGE"
        ) {
            return null
        }

        val rawUri = dataUri?.trim().orEmpty()
        var recipients = emptyList<String>()
        var queryBody = ""

        val schemeSep = rawUri.indexOf(':')
        if (schemeSep > 0) {
            val scheme = rawUri.substring(0, schemeSep).lowercase(Locale.ROOT)
            if (scheme in supportedSchemes) {
                val ssp = rawUri.substring(schemeSep + 1).substringBefore('#')
                val rawRecipients = ssp.substringBefore('?')
                val rawQuery = ssp.substringAfter('?', "")
                recipients = rawRecipients
                    .split(';', ',')
                    .map { decodePercent(it.trim(), plusAsSpace = false).trim() }
                    .filter { it.isNotEmpty() }
                if (rawQuery.isNotEmpty()) {
                    queryBody = extractQueryParam(rawQuery, "body").orEmpty()
                }
            }
        }

        val resolvedBody = queryBody
            .ifBlank { smsBodyExtra?.trim().orEmpty() }
            .ifBlank { extraText?.trim().orEmpty() }

        if (recipients.isEmpty() && resolvedBody.isEmpty()) return null
        return ParsedSmsIntent(recipients = recipients, body = resolvedBody)
    }

    private fun extractQueryParam(rawQuery: String, key: String): String? {
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val name = decodePercent(pair.substringBefore('='), plusAsSpace = true)
            if (name.equals(key, ignoreCase = true)) {
                val rawVal = pair.substringAfter('=', "")
                return decodePercent(rawVal, plusAsSpace = true).trim()
            }
        }
        return null
    }

    private fun decodePercent(raw: String, plusAsSpace: Boolean): String {
        val normalized = if (plusAsSpace) raw.replace('+', ' ') else raw
        if (!normalized.contains('%')) return normalized
        val out = ByteArrayOutputStream(normalized.length)
        var i = 0
        while (i < normalized.length) {
            val ch = normalized[i]
            if (ch == '%' && i + 2 < normalized.length) {
                val hi = normalized[i + 1].digitToIntOrNull(16)
                val lo = normalized[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val next = normalized.offsetByCodePoints(i, 1)
            out.write(normalized.substring(i, next).toByteArray(Charsets.UTF_8))
            i = next
        }
        return out.toString(Charsets.UTF_8.name())
    }
}

/**
 * Pure-Kotlin sorting, search, and fail-closed OTP-redacting grouped notification summary formatter.
 */
object MessagesOrganizer {
    private val otpCodeRegex = Regex("""(?<!\p{Nd})\p{Nd}(?:[\p{Cf}\p{Zs}\p{Pd}]?\p{Nd}){3,7}(?!\p{Nd})""")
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
    fun looksLikeSensitiveOtp(thread: MessageThread): Boolean = hasPrivateContent(thread, includeFinancial = false)

    internal fun hasPrivateContent(thread: MessageThread, includeFinancial: Boolean): Boolean {
        if (thread.isVerificationOtp || containsPrivateText(thread.senderName, includeFinancial = includeFinancial) ||
            thread.notificationDigestHint?.let {
                containsPrivateText(it, includeFinancial = includeFinancial, heading = thread.senderName)
            } == true
        ) return true
        val shortCode = thread.phoneNumber.count(Char::isDigit) in 3..6
        return hasPrivateMessages(thread.messages, thread.senderName, shortCode, includeFinancial) { it.body }
    }

    internal inline fun <T> hasPrivateMessages(
        messages: List<T>,
        sender: String?,
        shortCode: Boolean,
        includeFinancial: Boolean = true,
        bodyOf: (T) -> String,
    ): Boolean {
        var previous: String? = null
        for (message in messages) {
            val body = bodyOf(message)
            if (containsPrivateText(body, shortCode, includeFinancial, sender) ||
                (previous != null && containsPrivateText(body, shortCode, includeFinancial, previous))
            ) return true
            if (body.isNotBlank()) previous = body
        }
        return false
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    internal fun containsPrivateText(
        text: String,
        shortCode: Boolean = false,
        includeFinancial: Boolean = true,
        heading: String? = null,
    ): Boolean =
        when (NotificationPrivacyFilter.classifyText(if (heading.isNullOrBlank()) text else "$heading\n$text")) {
            Sensitivity.FINANCIAL -> includeFinancial
            Sensitivity.CLEAR -> otpCodeRegex.containsMatchIn(text) &&
                (shortCode || otpKeywords.any { text.contains(it, ignoreCase = true) })
            else -> true
        }

    fun redactSensitiveTokens(text: String): String =
        if (NotificationPrivacyFilter.isSensitiveText(text)) "Private message" else otpCodeRegex.replace(text, "••••••")

    /**
     * Builds a concise Android 16 grouped notification summary subtitle for unread threads
     * while strictly redacting 2FA/OTP verification codes fail-closed.
     */
    fun buildGroupedNotificationSummary(threads: List<MessageThread>, unreadTotal: Int? = null): String? {
        val unreadThreads = sortThreads(threads).filter { it.unreadCount > 0 }
        val totalUnread = unreadTotal ?: totalUnreadCount(unreadThreads)
        if (totalUnread == 0) return null
        val (sensitiveThreads, ordinaryThreads) = unreadThreads.partition(::looksLikeSensitiveOtp)
        val safeFragments = ordinaryThreads
            .take(2)
            .map { thread ->
                if (thread.privateContent) return@map "Private message"
                val firstName = redactSensitiveTokens(thread.senderName).substringBefore(" ")
                val rawSnippet = thread.notificationDigestHint ?: thread.latestBody
                "$firstName: ${redactSensitiveTokens(rawSnippet).take(36)}"
            }

        val redactedOtpCount = sensitiveThreads.size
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

/** Formatting can identify an existing recipient. Country-code aliases only navigate, never redirect a draft or send. */
private fun List<MessageThread>.forAddress(address: String, navigationOnly: Boolean = false): MessageThread? {
    val exact = singleOrNull { SmsSendGate.sameRecipient(address, it.phoneNumber) }
    if (exact != null || !navigationOnly || address.any { it == ',' || it == ';' }) return exact
    val key = MessagesNotificationContract.canonicalAddressKey(address)
    return if (key.isEmpty()) null else singleOrNull { MessagesNotificationContract.canonicalAddressKey(it.phoneNumber) == key }
}

// spec/app/messages/index.md, "Two numbers are one recipient when all their digits agree, or their last ten where at most one names its country"
private fun sameNumber(first: String, second: String): Boolean {
    if (MessagesNotificationContract.canonicalAddressKey(first) == MessagesNotificationContract.canonicalAddressKey(second)) return true
    val a = SmsSendGate.destination(first) ?: return false
    val b = SmsSendGate.destination(second) ?: return false
    return !(a.startsWith('+') && b.startsWith('+')) && minOf(a.count(Char::isDigit), b.count(Char::isDigit)) >= 10 &&
        a.takeLast(10) == b.takeLast(10)
}

/** The provider names a thread by its newest row, so one conversation can come back with its numbers written another way. */
private fun MessageThread.continues(before: MessageThread): Boolean {
    if (id != before.id) return false
    val people = conversationRecipients(phoneNumber)
    val previous = conversationRecipients(before.phoneNumber)
    return people.size == previous.size && people.all { person -> previous.any { sameNumber(person, it) } }
}

class MessagesStore(
    private val smsProvider: SmsSystemProvider = NoOpSmsSystemProvider(),
    initialThreads: List<MessageThread> = emptyList(),
    private val replyDraftClient: MessagesReplyDraftClient = NoOpMessagesReplyDraftClient,
    private val notificationController: MessagesNotificationController = NoOpMessagesNotificationController,
) {
    private val _uiState = MutableStateFlow(MessagesUiState(threads = initialThreads))
    val uiState: StateFlow<MessagesUiState> = _uiState.asStateFlow()

    private var messageCounter = 100
    private var providerRevision = 0L
    private var pageLimit = MESSAGE_PAGE_SIZE
    private var epochClock = System.currentTimeMillis() / 1_000L

    /**
     * Reads real Android `Telephony.Sms` threads whenever `READ_SMS` is granted (including empty
     * results on a fresh device) and reports `PERMISSION_REQUIRED` when ungranted.
     */
    fun refreshFromSystemTelephony() {
        providerRevision++
        val perms = smsProvider.permissionsSnapshot()
        val page = if (perms.readSms) smsProvider.readPage(pageLimit, _uiState.value.activeThreadId, null) else null
        applySnapshot(perms, page)
    }

    internal fun suspendSystemRows() {
        providerRevision++
        _uiState.update { state ->
            val open = state.activeThread?.let { thread ->
                thread.copy(
                    senderName = if (thread.id.startsWith("msg-")) thread.senderName else "",
                    messages = emptyList(), unreadCount = 0, timeLabel = "",
                    lastUpdatedEpochSec = 0L, isVerificationOtp = false, notificationDigestHint = null,
                )
            }
            state.copy(
                threads = listOfNotNull(open),
                readConversationVisit = state.readConversationVisit?.let { visit ->
                    open?.let { ReadConversationVisit(it, visit.query) }
                },
                isDraftingReply = false, replyDraftStatus = null, draftRevision = state.draftRevision + 1,
            )
        }
    }

    internal fun discardRevokedRows() {
        val current = smsProvider.permissionsSnapshot()
        val previous = _uiState.value.permissions
        if ((previous.readSms && !current.readSms) || (previous.readContacts && !current.readContacts)) {
            providerRevision++
            applySnapshot(current.copy(readSms = false), null)
        }
    }

    internal fun canReadPage(state: MessagesUiState): Boolean =
        state.dataSource == MessagesDataSource.SYSTEM_TELEPHONY && state.permissions.readSms &&
            smsProvider.permissionsSnapshot() == state.permissions

    internal fun canLoadEarlier(state: MessagesUiState, pane: EarlierPage): Boolean {
        if (state.newChatDraft != null || state.attachmentVisit != null || !canReadPage(state) ||
            pageLimit >= Int.MAX_VALUE - MESSAGE_PAGE_SIZE) return false
        return when (pane) {
            EarlierPage.CONVERSATIONS -> state.activeThreadId == null && state.moreThreads
            EarlierPage.MESSAGES -> state.earlierMessages && state.noticeAnchor?.pending == null && state.activeThread?.let {
                it.canLoadHistory && state.readConversationVisit?.accepts(it) != false
            } == true
        }
    }

    // spec/app/messages/index.md, "A conversation can show a failed message, messages Alpha cannot show, earlier messages, and new ones being read"
    internal suspend fun loadEarlier(
        before: MessagesUiState,
        requested: EarlierPage? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        current: () -> Boolean,
    ): MessagesUiState? {
        if (_uiState.value !== before || !current() || pageLimit >= Int.MAX_VALUE - MESSAGE_PAGE_SIZE) return null
        if (requested != null && !canLoadEarlier(before, requested)) return null
        val limit = pageLimit + MESSAGE_PAGE_SIZE
        val loaded = readPage(dispatcher, limit, null) { page ->
            if (_uiState.value !== before || !current()) return@readPage false
            if (requested == null) return@readPage true
            if (page == null || !canReadPage(before)) return@readPage false
            when (requested) {
                EarlierPage.CONVERSATIONS -> page.includesEarlierConversations(before.threads)
                EarlierPage.MESSAGES -> before.activeThread?.let { thread ->
                    page.threads.singleOrNull { it.id == thread.id }?.includesEarlierHistoryOf(thread)
                } == true
            }
        }
        if (!loaded || _uiState.value.dataSource != MessagesDataSource.SYSTEM_TELEPHONY) return null
        pageLimit = limit
        return _uiState.value
    }

    internal fun confirmsPage(state: MessagesUiState): Boolean =
        providerRevision == state.pageRevision && canReadPage(state)

    internal suspend fun refreshOffMainThread(
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        target: MessageNotice? = null,
    ): Boolean = readPage(dispatcher, pageLimit, target) { true }

    private suspend fun readPage(
        dispatcher: CoroutineDispatcher,
        limit: Int,
        target: MessageNotice?,
        accepts: (MessagePage?) -> Boolean,
    ): Boolean {
        val revision = ++providerRevision
        val before = _uiState.value
        val perms = smsProvider.permissionsSnapshot()
        val page = if (perms.readSms) withContext(dispatcher) {
            smsProvider.readPage(limit, before.activeThreadId, target ?: before.noticeAnchor?.target)
        } else null
        if (perms != smsProvider.permissionsSnapshot() || revision != providerRevision ||
            before.conversationVisit != _uiState.value.conversationVisit || !accepts(page)
        ) {
            discardRevokedRows()
            return false
        }
        applySnapshot(perms, page)
        return true
    }

    private fun applySnapshot(perms: SmsPermissionsSnapshot, page: MessagePage?) {
        if (perms.readSms && page == null) {
            _uiState.update { it.copy(permissions = perms, dataSource = MessagesDataSource.PROVIDER_UNAVAILABLE) }
            return
        }
        _uiState.update { state ->
            if (page == null) {
                val systemOpen = state.activeThreadId?.startsWith("sys-thread-") == true
                val safe = if (systemOpen) state.enterThread(null) else state
                safe.copy(
                    permissions = perms,
                    threads = state.threads.filterNot { it.id.startsWith("sys-thread-") },
                    dataSource = MessagesDataSource.PERMISSION_REQUIRED,
                    moreThreads = false, earlierMessages = false, unreadTotal = null,
                )
            } else {
                val previous = state.activeThread
                val sysThreads = page.threads.map {
                    if (previous != null && it.continues(previous)) it.copy(phoneNumber = previous.phoneNumber) else it
                }
                val activeLocal = previous?.takeIf { it.id.startsWith("msg-") }
                val matchedSys = activeLocal?.let { local ->
                    sysThreads.forAddress(local.phoneNumber)
                }
                val mergedThreads = if (activeLocal != null && matchedSys == null) {
                    listOf(activeLocal) + sysThreads
                } else {
                    sysThreads
                }
                val nextActiveId = when {
                    matchedSys != null -> matchedSys.id
                    previous != null && mergedThreads.any { it.continues(previous) } -> previous.id
                    else -> null
                }
                val before = if (state.activeThreadId != null && nextActiveId == null) state.enterThread(null) else state
                before.copy(
                    permissions = perms,
                    threads = mergedThreads,
                    activeThreadId = nextActiveId,
                    dataSource = MessagesDataSource.SYSTEM_TELEPHONY,
                    pageRevision = providerRevision,
                    moreThreads = page.more, earlierMessages = page.earlier, unreadTotal = page.unreadTotal,
                    noticeMissing = false,
                    readConversationVisit = state.readConversationVisit?.takeIf { it.thread.id == nextActiveId },
                )
            }
        }
    }

    fun updateSearch(query: String) {
        replaceSearch(query)
    }

    internal fun replaceSearchOnScreen(before: MessagesUiState, query: String): MessagesUiState? =
        replaceSearch(query, before)

    private fun replaceSearch(query: String, expected: MessagesUiState? = null): MessagesUiState? {
        while (true) {
            val before = _uiState.value
            if (expected != null && before !== expected) return null
            val after = if (before.searchQuery == query) before else before.copy(searchQuery = query)
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    fun openThread(threadId: String) {
        _uiState.update { state ->
            val thread = state.threads.firstOrNull { it.id == threadId } ?: return@update state
            val opened = if (state.activeThreadId == threadId && state.readConversationVisit == null) state else state.enterThread(threadId)
            if (threadId.startsWith("sys-thread-")) opened
            else opened.copy(threads = state.threads.map { if (it === thread) it.copy(unreadCount = 0) else it })
        }
    }

    internal fun openNotice(target: MessageNotice): Boolean {
        val before = _uiState.value
        if (!canReadConversationRows(before)) return false
        val thread = before.threads.singleOrNull { row -> row.messages.any { !it.fromMe && it.notice == target } }
        if (thread == null) {
            _uiState.compareAndSet(before, before.copy(noticeMissing = true))
            return false
        }
        val next = if (before.activeThreadId == thread.id) before else before.enterThread(thread.id)
        return _uiState.compareAndSet(before, next.copy(
            noticeAnchor = MessageNoticeAnchor(target), newChatDraft = null, attachmentVisit = null, readConversationVisit = null,
            noticeMissing = false, earlierMessages = before.earlierMessages,
        ))
    }

    // spec/app/messages/index.md, "A message notification opens its exact conversation once access is available"
    internal suspend fun acknowledgeShown(
        before: MessagesUiState, visible: Set<String>,
        dispatcher: CoroutineDispatcher = providerWrites,
        current: () -> Boolean = { true },
    ) {
        val thread = before.activeThread ?: return
        if (!thread.id.startsWith("sys-thread-") || !canReadConversationRows(before)) return
        fun stillHere(): Boolean {
            val live = _uiState.value
            return current() && live.conversationVisit == before.conversationVisit &&
                live.noticeAnchor == before.noticeAnchor && live.draftOwner == before.draftOwner && live.activeThread == thread &&
                live.readConversationVisit == null && live.attachmentVisit == null && live.newChatDraft == null &&
                canReadConversationRows(live)
        }
        val rows = thread.messages.filter {
            it.id in visible && !it.fromMe && it.notice != null && (it.unread || it.notice == before.noticeAnchor?.pending)
        }
        if (rows.isEmpty() || !stillHere()) return
        val cancelled = withContext(dispatcher) {
            rows.mapNotNull { message ->
                currentCoroutineContext().ensureActive()
                val notice = requireNotNull(message.notice)
                if (!stillHere() || message.unread && !smsProvider.markShownRead(thread.id, notice)) return@mapNotNull null
                notificationController.cancelShown(notice)
                message
            }
        }
        if (cancelled.isEmpty() || !stillHere()) return
        val acknowledged = cancelled.filter { it.unread }.mapTo(mutableSetOf()) { it.id }
        if (acknowledged.isNotEmpty()) providerRevision++
        val updated = thread.copy(
            unreadCount = (thread.unreadCount - acknowledged.size).coerceAtLeast(0),
            messages = thread.messages.map { if (it.id in acknowledged) it.copy(unread = false) else it },
        )
        _uiState.update { state ->
            state.copy(
                noticeAnchor = state.noticeAnchor?.let { anchor ->
                    if (cancelled.any { it.notice == anchor.pending }) anchor.copy(shown = true) else anchor
                },
                threads = state.threads.map { if (it == thread) updated else it },
                unreadTotal = state.unreadTotal?.let { (it - acknowledged.size).coerceAtLeast(0) },
            )
        }
    }

    internal fun canReadConversationRows(state: MessagesUiState): Boolean =
        state.dataSource == MessagesDataSource.SYSTEM_TELEPHONY &&
            state.permissions.readSms && smsProvider.permissionsSnapshot().readSms

    internal fun openReadConversation(
        before: MessagesUiState,
        thread: MessageThread,
        position: Int,
        mounted: () -> Boolean,
    ): ReadConversationVisit? {
        if (position !in screenRowPositions || _uiState.value !== before || before.activeThreadId != null || before.newChatDraft != null
            || before.attachmentVisit != null || !canReadConversationRows(before) || !thread.canOpenReadConversation()) return null
        val current = MessagesOrganizer.filterThreads(before.threads, before.searchQuery).getOrNull(position - 1) ?: return null
        if (current != thread || !mounted()) return null
        val visit = ReadConversationVisit(current, before.searchQuery)
        val opened = before.enterThread(current.id).copy(readConversationVisit = visit)
        return visit.takeIf { _uiState.compareAndSet(before, opened) }
    }

    internal fun back(before: MessagesUiState): Boolean {
        if (!before.handlesBack || _uiState.value !== before) return false
        val after = if (before.activeThreadId != null) before.enterThread(null) else before.copy(searchQuery = "")
        return _uiState.compareAndSet(before, after)
    }

    fun closeThread() {
        _uiState.update { it.enterThread(null) }
    }

    internal fun closeReadConversation(
        before: MessagesUiState,
        visit: ReadConversationVisit,
        mounted: () -> Boolean,
    ): MessagesUiState? {
        if (_uiState.value !== before || before.readConversationVisit !== visit
            || before.activeThreadId != visit.thread.id || before.attachmentVisit != null
            || before.newChatDraft != null || before.searchQuery != visit.query || !mounted()) return null
        val closed = before.enterThread(null)
        return closed.takeIf { _uiState.compareAndSet(before, closed) }
    }

    private fun MessagesUiState.enterThread(threadId: String?) = copy(
        activeThreadId = threadId,
        noticeAnchor = null,
        noticeMissing = false,
        earlierMessages = false,
        conversationVisit = conversationVisit + 1,
        draftRevision = draftRevision + 1,
        composerText = "",
        attachmentVisit = null,
        lastSendError = null,
        isDraftingReply = false,
        replyDraftStatus = null,
        readConversationVisit = null,
    )

    fun openNewChatWithDraft(recipient: String = "", phoneNumber: String = "", message: String = "") {
        _uiState.update { state ->
            state.copy(
                activeThreadId = null,
                readConversationVisit = null,
                newChatDraft = NewChatDraft(
                    recipient = recipient.trim(),
                    phoneNumber = phoneNumber.trim(),
                    message = message.trim(),
                ),
                lastSendError = null,
            )
        }
    }

    internal fun draftOwnerChanged(owner: String) {
        if (_uiState.value.draftOwner == owner) return
        providerRevision++
        _uiState.update { state ->
            state.enterThread(null).copy(
                draftOwner = owner, searchQuery = "", newChatDraft = null,
                threads = state.threads.filterNot { it.id.startsWith("msg-") },
            )
        }
    }

    internal fun currentDraft(before: MessagesUiState): Boolean {
        val current = _uiState.value
        val thread = current.activeThread ?: return false
        val target = before.activeThread ?: return false
        return current.draftOwner == before.draftOwner && current.conversationVisit == before.conversationVisit &&
            current.draftRevision == before.draftRevision && current.composerText == before.composerText &&
            (thread.phoneNumber == target.phoneNumber || SmsSendGate.sameRecipient(thread.phoneNumber, target.phoneNumber)) &&
            current.newChatDraft == null && current.attachmentVisit == null
    }

    internal fun submitted(before: MessagesUiState) {
        if (!currentDraft(before)) return
        providerRevision++
        _uiState.update {
            it.copy(
                composerText = "", isDraftingReply = false, draftRevision = it.draftRevision + 1,
                lastSendError = null, replyDraftStatus = null,
            )
        }
    }

    fun dismissSendError() {
        _uiState.update { it.copy(lastSendError = null) }
    }

    fun dismissReplyDraftStatus() {
        _uiState.update { it.copy(replyDraftStatus = null) }
    }

    fun updateComposer(text: String) {
        replaceComposer(text)
    }

    /** A new visit loads the text already typed as the saved draft, so the owner chooses which one to keep. */
    private fun offerDraft(text: String) {
        _uiState.update { state ->
            if (state.composerText.isBlank() || state.composerText == text) state
            else state.enterThread(state.activeThreadId).copy(earlierMessages = state.earlierMessages, composerText = text)
        }
        updateComposer(text)
    }

    internal fun replaceComposer(
        text: String,
        expected: MessagesUiState? = null,
        stillDrawn: () -> Boolean = { true },
    ): MessagesUiState? {
        while (true) {
            val before = _uiState.value
            if ((expected != null && before !== expected) || !stillDrawn()) return null
            val after = if (before.composerText == text && before.replyDraftStatus == null) {
                before
            } else {
                before.copy(composerText = text, replyDraftStatus = null, draftRevision = before.draftRevision + 1, isDraftingReply = false)
            }
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    suspend fun generateAiReplyDraft(): Boolean {
        val current = _uiState.value
        val thread = current.activeThread ?: return false
        if (current.isDraftingReply || current.composerText.isNotBlank() || !MessagesReplyDraftCodec.canDraftForThread(thread)) {
            return false
        }
        val revision = current.draftRevision + 1
        _uiState.update { it.copy(isDraftingReply = true, draftRevision = revision, replyDraftStatus = null) }
        val result = try {
            replyDraftClient.requestReplyDraft(thread)
        } catch (e: CancellationException) {
            _uiState.update { if (it.draftRevision == revision) it.copy(isDraftingReply = false) else it }
            throw e
        } catch (_: Exception) {
            MessagesReplyDraftOutcome.Error("Reply drafting unavailable.")
        }
        val state = _uiState.value
        if (revision != state.draftRevision) return false
        if (state.activeThread != thread || state.composerText.isNotBlank()) {
            _uiState.update { it.copy(isDraftingReply = false) }
            return false
        }
        _uiState.update {
            it.copy(
                isDraftingReply = false,
                composerText = (result as? MessagesReplyDraftOutcome.Drafted)?.draft.orEmpty(),
                replyDraftStatus = when (result) {
                    MessagesReplyDraftOutcome.Empty -> "No reply needed for this thread."
                    is MessagesReplyDraftOutcome.Error -> result.message
                    is MessagesReplyDraftOutcome.Drafted -> null
                },
            )
        }
        return result is MessagesReplyDraftOutcome.Drafted
    }

    fun setNewChatDialogOpen(open: Boolean) {
        changeNewChatDialog(open) { true }
    }

    internal fun dismissNewChat(owner: String, draft: NewChatDraft) {
        changeNewChatDialog(false) { it.draftOwner == owner && it.newChatDraft === draft }
    }

    internal fun changeNewChatDialog(open: Boolean, accepts: (MessagesUiState) -> Boolean): MessagesUiState? {
        while (true) {
            val state = _uiState.value
            if (!accepts(state)) return null
            val next = state.copy(
                newChatDraft = if (open) state.newChatDraft ?: NewChatDraft() else null,
                lastSendError = if (open || state.newChatDraft != null) null else state.lastSendError,
                attachmentVisit = state.attachmentVisit.takeUnless { open },
            )
            if (_uiState.compareAndSet(state, next)) return next
        }
    }

    fun updateNewChatDraft(field: NewChatField, value: String) {
        editNewChatDraft(field, value) { true }
    }

    internal fun editNewChatDraft(field: NewChatField, value: String, accepts: (MessagesUiState) -> Boolean): NewChatDraft? {
        while (true) {
            val state = _uiState.value
            val draft = state.newChatDraft ?: return null
            if (!accepts(state)) return null
            val next = draft.edit(field, value)
            if (_uiState.compareAndSet(state, state.copy(newChatDraft = next, lastSendError = null))) return next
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
        userInitiatedTap: Boolean = false,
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
        providerRevision++
        val delivery = when (outcome) {
            SmsDispatchOutcome.SUBMITTED_TO_CARRIER -> "Awaiting confirmation · SMS"
            SmsDispatchOutcome.SENT_VIA_CARRIER -> "Sent · SMS"
            else -> {
                val reason = when (outcome) {
                    SmsDispatchOutcome.BLOCKED_NO_PERMISSION -> "Allow SMS access to send this message."
                    SmsDispatchOutcome.UNKNOWN -> "Carrier confirmation unavailable. Check the conversation before sending again."
                    SmsDispatchOutcome.BLOCKED_SIM -> "Choose a SIM before sending."
                    SmsDispatchOutcome.BLOCKED_CALL -> "Finish the call before sending."
                    SmsDispatchOutcome.BLOCKED_SAFETY_GATE -> "Enter a valid phone number to send a text message."
                    else -> "Message could not be sent via carrier. Check signal or SIM and try again."
                }
                _uiState.update { state ->
                    state.copy(
                        composerText = if (explicitBody != null && state.composerText.isBlank()) body else state.composerText,
                        attachmentVisit = null,
                        lastSendError = reason,
                    )
                }
                return outcome
            }
        }
        epochClock += 60L
        val bubble = MessageBubble(
            id = "out-${++messageCounter}",
            fromMe = true,
            body = body,
            timeLabel = "Just now",
            dateGroup = "Today",
            deliveryLabel = delivery,
            timestampEpochMs = epochClock * 1_000L,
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
                lastSendError = null,
            )
        }
        return outcome
    }

    /**
     * Opens or creates a conversation. Only dispatches `initialMessage` when `userInitiatedSend`
     * is explicitly true (e.g., tapping Start inside the New Conversation dialog); intent launches
     * (`ACTION_SENDTO`) only pre-fill the composer and NEVER auto-send. A saved draft belongs to the
     * exact number it was written for, so `savedDraft` never opens a country-code alias instead.
     */
    fun startOrOpenChat(
        recipientName: String,
        phoneNumber: String,
        initialMessage: String = "",
        userInitiatedSend: Boolean = false,
        savedDraft: Boolean = false,
    ) {
        val rawName = recipientName.trim()
        val cleanPhone = phoneNumber.trim().ifEmpty { rawName }
        val threads = _uiState.value.threads
        val byName = phoneNumber.isBlank() && rawName.any(Char::isLetter)
        val existing = if (byName) {
            threads.singleOrNull { it.senderName.equals(rawName, ignoreCase = true) }
        } else {
            threads.forAddress(cleanPhone, navigationOnly = !savedDraft && !userInitiatedSend && initialMessage.isBlank())
        }
        if (userInitiatedSend && SmsSendGate.destination(cleanPhone) == null) {
            _uiState.update { state ->
                state.copy(
                    newChatDraft = state.newChatDraft ?: NewChatDraft(rawName, phoneNumber, initialMessage),
                    lastSendError = "Enter the recipient’s phone number to continue.",
                )
            }
            return
        }
        val resolvedName = if (rawName.isEmpty() || rawName == cleanPhone) {
            smsProvider.resolveContactName(cleanPhone)?.trim()?.takeIf { it.isNotEmpty() } ?: cleanPhone
        } else {
            rawName
        }
        val cleanName = resolvedName.ifEmpty { cleanPhone }
        if (cleanName.isEmpty()) return

        if (existing != null) {
            openThread(existing.id)
            setNewChatDialogOpen(false)
            if (initialMessage.isNotBlank()) {
                if (userInitiatedSend) {
                    sendMessage(explicitBody = initialMessage, userInitiatedTap = true)
                } else {
                    offerDraft(initialMessage.trim())
                }
            }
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
            val nextThreads = listOf(created) + state.threads
            state.copy(
                threads = nextThreads,
                activeThreadId = newId,
                noticeAnchor = null,
                noticeMissing = false,
                earlierMessages = false,
                conversationVisit = state.conversationVisit + 1,
                draftRevision = state.draftRevision + 1,
                isDraftingReply = false,
                replyDraftStatus = null,
                readConversationVisit = null,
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

internal fun MessageThread.canOpenReadConversation(): Boolean =
    id.startsWith("sys-thread-") && unreadCount == 0 && !this.privateContent

private fun MessagePage.includesEarlierConversations(before: List<MessageThread>): Boolean {
    val next = threads.associateBy { it.id }
    var expanded = next.size > before.size
    for (thread in before) {
        val current = next[thread.id] ?: return false
        if (!current.continues(thread) || current.transport != thread.transport ||
            current.messages.takeLast(thread.messages.size) != thread.messages) return false
        if (current.messages.size > thread.messages.size) expanded = true
    }
    return expanded
}

private fun MessageThread.includesEarlierHistoryOf(before: MessageThread): Boolean {
    if (!continues(before) || transport != before.transport ||
        messages.size <= before.messages.size || !canLoadHistory) return false
    return messages.takeLast(before.messages.size) == before.messages
}

object MessagesContextBuilder {
    private fun looksLikePhoneNumber(value: String): Boolean =
        value.count { it.isDigit() } >= 7

    fun fromState(state: MessagesUiState): ForegroundContextSnapshot {
        val thread = state.activeThread
        return if (thread != null) {
            val redacted = thread.privateContent
            if (state.readConversationVisit != null) {
                return ForegroundContextSnapshot(
                    view = "messages",
                    route = "/messages/thread",
                    screen = "thread",
                    summary = "Conversation",
                    sensitive = redacted,
                )
            }
            val safeSender = thread.senderName
                .trim()
                .takeIf { it.isNotEmpty() && !looksLikePhoneNumber(it) && it != thread.phoneNumber.trim() }
                ?: "Conversation"
            ForegroundContextSnapshot(
                view = "messages",
                route = if (redacted) "/messages/thread/redacted" else "/messages/thread/${thread.id}",
                screen = "thread",
                focusedEntityId = if (redacted) null else thread.id,
                summary = when {
                    !redacted -> safeSender
                    MessagesOrganizer.looksLikeSensitiveOtp(thread) -> "Verification thread (redacted)"
                    else -> "Private conversation"
                },
                sensitive = redacted,
                metadata = mapOf(
                    "transport" to thread.transport.label,
                    "messageCount" to thread.messages.size.toString(),
                    "redacted" to redacted.toString(),
                ),
            )
        } else {
            val unread = MessagesOrganizer.totalUnreadCount(state.threads)
            ForegroundContextSnapshot(
                view = "messages",
                route = "/messages",
                screen = "inbox",
                summary = "${state.threads.size} conversations, $unread unread",
                sensitive = false,
                metadata = mapOf(
                    "threadCount" to state.threads.size.toString(),
                    "unreadCount" to unread.toString(),
                ),
            )
        }
    }
}

object MessagesAgentOpenHandler {
    internal suspend fun apply(
        store: MessagesStore,
        verified: VerifiedAgentOpen,
        current: () -> Boolean,
        vacant: suspend (DraftIdentity) -> Boolean,
    ): Boolean {
        fun refuse(reason: String = AlphaAgentOpenContract.FAIL_ROUTE_REFUSED): Boolean {
            verified.reply(false, null, reason)
            return false
        }
        val before = store.uiState.value
        if (!current()) return refuse(AlphaAgentOpenContract.FAIL_NOT_READY)
        val target = verified.parseTarget() ?: return refuse()
        if (!AlphaAgentOpenRouter.hostMatchesView(target.host, "messages")) return refuse()
        val firstLower = target.firstSegment()?.lowercase(Locale.ROOT)
        val query = verified.uri.substringAfter('?', "").substringBefore('#')
        val pathLimit = if (firstLower == "thread") 2 else 1
        if ('#' in verified.uri || target.pathSegments.size > pathLimit ||
            query.split('&').count { it.isNotEmpty() } != target.queryParams.size
        ) return refuse()
        fun fields(vararg keys: String) = keys.flatMap { key ->
            listOfNotNull(target.queryParams[key], target.payloadString(key))
        }
        val ids = fields("threadId", "id") + listOfNotNull(target.secondSegment().takeIf { firstLower == "thread" })
        val threadId = ids.distinct().singleOrNull()
        if ((firstLower == "thread" || ids.isNotEmpty()) && threadId.isNullOrBlank()) return refuse()
        val thread = threadId?.let { id -> before.threads.singleOrNull { it.id == id } ?: return refuse("NotFound") }
        val numbers = fields("to", "phone", "phoneNumber")
        val phone = numbers.firstOrNull()
        if (phone != null && (SmsSendGate.destination(phone) == null ||
                numbers.any { !SmsSendGate.sameRecipient(phone, it) } ||
                thread != null && !SmsSendGate.sameRecipient(phone, thread.phoneNumber))
        ) return refuse()
        val bodies = fields("body", "draft", "text").distinct()
        if (bodies.size > 1) return refuse()
        val body = bodies.singleOrNull().orEmpty()
        if (before.newChatDraft != null || before.attachmentVisit != null) return refuse("DraftOccupied")
        if (body.isNotBlank()) {
            if (phone == null) return refuse()
            if (before.composerText.isNotEmpty() || before.isDraftingReply) return refuse("DraftOccupied")
            val owner = before.draftOwner ?: return refuse(AlphaAgentOpenContract.FAIL_NOT_READY)
            val available = try {
                vacant(DraftIdentity(owner, phone))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                return refuse(AlphaAgentOpenContract.FAIL_NOT_READY)
            }
            if (!current() || store.uiState.value !== before) return refuse(AlphaAgentOpenContract.FAIL_NOT_READY)
            if (!available) return refuse("DraftOccupied")
        }
        val existing = thread ?: phone?.let { before.threads.forAddress(it, navigationOnly = body.isBlank()) }
        if (existing?.id?.startsWith("sys-thread-") == true && !store.canReadPage(before)) {
            return refuse(AlphaAgentOpenContract.FAIL_NOT_READY)
        }
        if (thread != null) {
            store.openThread(thread.id)
            if (body.isNotBlank()) store.updateComposer(body)
            verified.reply(true, """{"view":"messages","threadId":"${BinderJsonCodec.escape(thread.id)}"}""", null)
            return true
        }
        if (phone != null) {
            val name = target.queryOrPayload("name", "recipient") ?: phone
            store.startOrOpenChat(name, phone, body, userInitiatedSend = false)
            verified.reply(true, """{"view":"messages","action":"compose"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q")
        if (!search.isNullOrBlank()) {
            store.closeThread()
            store.updateSearch(search)
        } else if (firstLower == "inbox") {
            store.closeThread()
        }
        verified.reply(true, """{"view":"messages"}""", null)
        return true
    }
}
