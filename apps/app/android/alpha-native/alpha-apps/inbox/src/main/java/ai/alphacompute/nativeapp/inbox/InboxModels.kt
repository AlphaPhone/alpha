package ai.alphacompute.nativeapp.inbox

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class MailFolder(val label: String, val gmailQuery: String) {
    INBOX("Inbox", "in:inbox"),
    STARRED("Starred", "is:starred"),
    SENT("Sent", "in:sent"),
    ARCHIVE("Archive", "in:all -in:inbox -in:spam -in:trash -in:sent -in:drafts"),
    ALL("All Mail", "in:all"),
}

data class GoogleMailAccount(
    val connectionId: String,
    val email: String,
    val connected: Boolean,
    val capabilities: List<String>,
    val linkedAt: String? = null,
) {
    val canRead: Boolean
        get() = connected && (
            capabilities.contains("google.gmail.triage") ||
                capabilities.contains("google.gmail.mailbox") ||
                capabilities.contains("google.gmail.manage") ||
                capabilities.contains("google.gmail.drafts") ||
                capabilities.isEmpty()
            )

    val canModify: Boolean
        get() = connected && (
            capabilities.contains("google.gmail.manage") ||
                capabilities.contains("google.gmail.mailbox")
            )

    val canSend: Boolean
        get() = connected && capabilities.contains("google.gmail.send")
}

data class MailAttachment(
    val partId: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
)

data class MailSummary(
    val id: String,
    val threadId: String,
    val subject: String,
    val from: String,
    val to: List<String>,
    val cc: List<String> = emptyList(),
    val snippet: String,
    val receivedAt: String,
    val labels: List<String>,
    val isUnread: Boolean,
    val isStarred: Boolean,
    val hasAttachments: Boolean = false,
    val historyId: String? = null,
)

data class MailFullMessage(
    val summary: MailSummary,
    val bodyText: String,
    val bodyHtml: String? = null,
    val attachments: List<MailAttachment> = emptyList(),
)

enum class ComposeMode(val wire: String, val title: String) {
    COMPOSE("compose", "New message"),
    REPLY("reply", "Reply"),
    REPLY_ALL("reply-all", "Reply all"),
}

data class ComposeDraft(
    val mode: ComposeMode = ComposeMode.COMPOSE,
    val toText: String = "",
    val ccText: String = "",
    val bccText: String = "",
    val subject: String = "",
    val bodyText: String = "",
    val replyMessageId: String? = null,
    val replySenderDisplay: String? = null,
)

enum class InboxConnectionStatus {
    LOADING,
    CONNECTED,
    UNLINKED,
    OFFLINE_CACHE,
    REAUTH_REQUIRED,
}

data class InboxUiState(
    val connectionStatus: InboxConnectionStatus = InboxConnectionStatus.LOADING,
    val accounts: List<GoogleMailAccount> = emptyList(),
    val activeAccountId: String? = null,
    val folder: MailFolder = MailFolder.INBOX,
    val unreadOnly: Boolean = false,
    val searchQuery: String = "",
    val messages: List<MailSummary> = emptyList(),
    val nextPageToken: String? = null,
    val selectedMessageId: String? = null,
    val threadMessages: List<MailFullMessage> = emptyList(),
    val isLoadingList: Boolean = false,
    val isLoadingThread: Boolean = false,
    val isOperating: Boolean = false,
    val composeDraft: ComposeDraft? = null,
    val isSending: Boolean = false,
    val statusNotice: String? = null,
    val pendingAuthUrl: String? = null,
    val lastSyncedAtMs: Long? = null,
) {
    val activeAccount: GoogleMailAccount?
        get() = accounts.firstOrNull { it.connectionId == activeAccountId } ?: accounts.firstOrNull()

    val unreadCount: Int
        get() = messages.count { it.isUnread }

    val visibleMessages: List<MailSummary>
        get() {
            val query = searchQuery.trim().lowercase(Locale.ROOT)
            return messages.filter { msg ->
                if (unreadOnly && !msg.isUnread) return@filter false
                if (query.isEmpty()) return@filter true
                msg.subject.lowercase(Locale.ROOT).contains(query) ||
                    msg.from.lowercase(Locale.ROOT).contains(query) ||
                    msg.snippet.lowercase(Locale.ROOT).contains(query)
            }
        }
}

object MailTextUtils {
    private val emailRegex = Regex("""^[^\s@<>,;"]+@[^\s@<>,;"]+\.[^\s@<>,;"]+$""")
    private val angleEmailRegex = Regex("""<([^<>\s]+@[^<>\s]+)>""")
    private val timeFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dateFormat = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val fullDateFormat = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.US)

    fun buildSearchQuery(folder: MailFolder, searchQuery: String, unreadOnly: Boolean): String {
        val parts = mutableListOf(folder.gmailQuery)
        if (unreadOnly) parts += "is:unread"
        val cleaned = searchQuery.trim()
        if (cleaned.isNotEmpty()) parts += cleaned
        return parts.joinToString(" ")
    }

    fun senderDisplayName(rawFrom: String): String {
        val cleaned = rawFrom.trim()
        if (cleaned.isEmpty()) return "Unknown"
        val angleIndex = cleaned.indexOf('<')
        if (angleIndex > 0) {
            val name = cleaned.substring(0, angleIndex).trim().trim('"')
            if (name.isNotEmpty()) return name
        }
        return extractEmailAddress(cleaned) ?: cleaned
    }

    fun extractEmailAddress(raw: String): String? {
        val trimmed = raw.trim()
        val match = angleEmailRegex.find(trimmed)
        if (match != null) return match.groupValues[1].trim()
        return trimmed.takeIf { emailRegex.matches(it) }
    }

    fun parseAddressList(raw: String): List<String> = raw
        .split(',', ';', '\n')
        .mapNotNull { token -> extractEmailAddress(token) ?: token.trim().takeIf { emailRegex.matches(it) } }
        .distinct()

    fun isValidEmail(raw: String): Boolean = emailRegex.matches(raw.trim())

    fun formatListTimestamp(iso: String, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val instant = runCatching { Instant.parse(iso.trim()) }.getOrNull() ?: return iso.take(10)
        val msgZdt = instant.atZone(zone)
        val nowZdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        return if (msgZdt.toLocalDate() == nowZdt.toLocalDate()) {
            msgZdt.format(timeFormat)
        } else {
            msgZdt.format(dateFormat)
        }
    }

    fun formatFullTimestamp(iso: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val instant = runCatching { Instant.parse(iso.trim()) }.getOrNull() ?: return iso
        return instant.atZone(zone).format(fullDateFormat)
    }

    fun formatReadableBody(bodyText: String, bodyHtml: String?): String {
        val trimmed = bodyText.trim()
        if (trimmed.isNotEmpty()) return trimmed
        val html = bodyHtml?.trim().orEmpty()
        if (html.isEmpty()) return ""
        return stripHtmlToPlainText(html)
    }

    fun stripHtmlToPlainText(html: String): String {
        val noScripts = html
            .replace(Regex("""(?is)<(script|style)[^>]*>.*?</\1>"""), " ")
            .replace(Regex("""(?i)<br\s*/?>"""), "\n")
            .replace(Regex("""(?i)</(p|div|li|tr|h[1-6])>"""), "\n")
            .replace(Regex("""<[^>]+>"""), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        return noScripts.lines()
            .map { it.trim().replace(Regex("""\s+"""), " ") }
            .joinToString("\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1_048_576L -> "%.1f MB".format(Locale.US, bytes / 1_048_576.0)
        bytes >= 1_024L -> "${bytes / 1_024L} KB"
        else -> "$bytes B"
    }
}

object MailtoIntentParser {
    fun parse(rawUri: String?): ComposeDraft? {
        val trimmed = rawUri?.trim().orEmpty()
        if (!trimmed.startsWith("mailto:", ignoreCase = true)) return null
        val remainder = trimmed.substring("mailto:".length)
        val qIdx = remainder.indexOf('?')
        val rawRecipients = if (qIdx >= 0) remainder.substring(0, qIdx) else remainder
        val rawQuery = if (qIdx >= 0 && qIdx + 1 < remainder.length) remainder.substring(qIdx + 1) else ""
        val decodedTo = decodeComponent(rawRecipients).trim()
        val params = LinkedHashMap<String, String>()
        if (rawQuery.isNotEmpty()) {
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val k = decodeComponent(if (eq >= 0) pair.substring(0, eq) else pair).trim().lowercase(Locale.ROOT)
                val v = if (eq >= 0) decodeComponent(pair.substring(eq + 1)) else ""
                if (k.isNotEmpty()) params[k] = v
            }
        }
        val toList = buildList {
            if (decodedTo.isNotEmpty()) add(decodedTo)
            params["to"]?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }.joinToString(", ")
        return ComposeDraft(
            mode = ComposeMode.COMPOSE,
            toText = toList,
            ccText = params["cc"].orEmpty(),
            bccText = params["bcc"].orEmpty(),
            subject = params["subject"].orEmpty(),
            bodyText = params["body"].orEmpty(),
        )
    }

    private fun decodeComponent(raw: String): String =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(raw)
}
