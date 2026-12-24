package ai.alphacompute.nativeapp.inbox

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class MailFolder(val label: String, val gmailQuery: String) {
    INBOX("Inbox", "in:inbox"),
    STARRED("Starred", "is:starred"),
    DRAFTS("Drafts", "in:drafts"),
    SENT("Sent", "in:sent"),
    ARCHIVE("Archive", "in:all -in:inbox -in:spam -in:trash -in:sent -in:drafts"),
    TRASH("Trash", "in:trash"),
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
        get() = connected && connectionId.isNotBlank() && "google.gmail.triage" in capabilities

    val canModify: Boolean
        get() = canRead && (
            capabilities.contains("google.gmail.manage") ||
                capabilities.contains("google.gmail.mailbox")
            )

    val canSend: Boolean
        get() = canRead && capabilities.contains("google.gmail.send")
}

data class MailAttachment(
    val partId: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
)

data class DownloadedAttachment(
    val partId: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dataBase64: String,
)

data class GmailDraftDetail(
    val draftId: String,
    val messageId: String?,
    val providerDigest: String?,
    val mode: ComposeMode,
    val to: List<String>,
    val cc: List<String>,
    val bcc: List<String>,
    val subject: String,
    val bodyText: String,
    val replyMessageId: String?,
    val threaded: Boolean,
)

data class MailRemoteImage(
    val url: String,
    val altText: String = "",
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
    val draftId: String? = null,
    val replyAddress: String? = MailTextUtils.extractEmailAddress(from),
) {
    val shownSubject: String get() = subject.ifBlank { "(No subject)" }
}

data class MailFullMessage(
    val summary: MailSummary,
    val bodyText: String,
    val bodyHtml: String? = null,
    val attachments: List<MailAttachment> = emptyList(),
    internal val previewOnly: Boolean = false,
)

enum class ComposeMode(val wire: String, val title: String) {
    COMPOSE("compose", "New message"),
    REPLY("reply", "Reply"),
    REPLY_ALL("reply-all", "Reply all"),
    FORWARD("forward", "Forward");

    /** Gmail keeps a reply in its thread only under the original's subject, so the cloud refuses any other. */
    val keepsSubject: Boolean get() = this == REPLY || this == REPLY_ALL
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
    val draftId: String? = null,
    val expectedDigest: String? = null,
    val forwardAttachments: ForwardAttachments? = null,
) {
    val hasUnsavedContent: Boolean
        get() = toText.isNotBlank() ||
            ccText.isNotBlank() ||
            bccText.isNotBlank() ||
            subject.isNotBlank() ||
            bodyText.isNotBlank() ||
            mode != ComposeMode.COMPOSE || draftId != null || replyMessageId != null || forwardAttachments != null
}

data class ForwardAttachments(
    val messageId: String,
    val historyId: String,
    val attachments: List<MailAttachment>,
)

data class PendingUndoAction(
    val id: Long,
    val accountId: String,
    val message: MailSummary,
    val sourceFolder: MailFolder,
    val originalIndex: Int,
    val undoKind: String,
    val notice: String,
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
    val searchOpen: Boolean = false,
    val menuOpen: Boolean = false,
    val messages: List<MailSummary> = emptyList(),
    /** The search Gmail answered with [messages], blank when they are the folder's own list. */
    val listedQuery: String = "",
    /** The folder still needs a first page: its read has not ended, or was cancelled before it did. */
    val listOwed: Boolean = false,
    val nextPageToken: String? = null,
    val selectedMessageId: String? = null,
    val threadMessages: List<MailFullMessage> = emptyList(),
    val isLoadingList: Boolean = false,
    val isLoadingThread: Boolean = false,
    val isOperating: Boolean = false,
    val composeDraft: ComposeDraft? = null,
    val pendingComposeDraft: ComposeDraft? = null,
    val isSending: Boolean = false,
    val statusNotice: String? = null,
    val pendingUndo: PendingUndoAction? = null,
    val downloadingAttachmentKey: String? = null,
    val pendingConnects: Int = 0,
    val pendingAuthUrl: String? = null,
    val lastSyncedAtMs: Long? = null,
    val loadRemoteImages: Boolean = false,
    val shownImageMessageIds: Set<String> = emptySet(),
    /** Proposed replacement stays with the same sender until explicitly accepted or dismissed. */
    val composeSender: GoogleMailAccount? = null,
    val unconfirmedSend: String? = null,
    val discarding: Boolean = false,
) {
    fun canLoadMessageImages(message: MailFullMessage): Boolean =
        message.bodyHtml != null && !isLoadingThread && (loadRemoteImages || message.summary.id in shownImageMessageIds)

    internal val hasPrivatePrompt: Boolean
        get() = discarding || pendingComposeDraft != null || pendingAuthUrl != null || pendingConnects != 0 || unconfirmedSend != null

    internal val awaitsListRead: Boolean
        get() = listOwed && !isLoadingList && !isOperating && selectedMessageId == null && composeDraft == null

    val showsSearch: Boolean get() = searchOpen || searchQuery.isNotBlank()
    val disconnected: Boolean get() = (connectionStatus == InboxConnectionStatus.UNLINKED ||
        connectionStatus == InboxConnectionStatus.REAUTH_REQUIRED) && messages.isEmpty()
    val activeSummary: MailSummary?
        get() = if (threadMessages.isEmpty()) messages.singleOrNull { it.id == selectedMessageId }
            else threadMessages.singleOrNull { it.summary.id == selectedMessageId }?.summary

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    internal val readTarget: MailSummary?
        get() {
            val id = selectedMessageId ?: return null
            if (isLoadingThread || composeDraft != null || hasPrivatePrompt ||
                connectionStatus != InboxConnectionStatus.CONNECTED || activeAccount?.canModify != true
            ) return null
            return threadMessages.singleOrNull { it.summary.id == id }
                ?.takeUnless { it.previewOnly || it.summary.draftId != null }?.summary
        }

    val activeAccount: GoogleMailAccount?
        get() = accounts.singleOrNull { it.connectionId == activeAccountId && it.canRead }

    val senderChoices: List<GoogleMailAccount>
        get() = if (composeSender == null) accounts else emptyList()

    val composeAccountId: String?
        get() = composeSender?.connectionId

    val composeAccount: GoogleMailAccount?
        get() = activeAccount?.takeIf { account ->
            account.connectionId == composeAccountId && account.email == composeSender?.email &&
                account.linkedAt == composeSender?.linkedAt
        }

    val unreadCount: Int
        get() = messages.count { it.isUnread }

    val visibleMessages: List<MailSummary>
        get() {
            val query = searchQuery.trim().lowercase(Locale.ROOT)
            val answered = searchQuery.trim() == listedQuery
            return messages.filter { msg ->
                if (unreadOnly && !msg.isUnread) return@filter false
                if (query.isEmpty() || answered) return@filter true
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

    private val addressEntryRegex = Regex("""(?:"[^"]*"|[^,;\n"]+|")+""")

    private fun addressEntries(raw: String): List<String> =
        addressEntryRegex.findAll(raw).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()

    fun parseAddressList(raw: String): List<String> = addressEntries(raw).mapNotNull(::extractEmailAddress).distinct()

    fun unusableAddresses(raw: String): List<String> = addressEntries(raw).filter { extractEmailAddress(it) == null }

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

    private val htmlEntityRegex = Regex("""&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([a-zA-Z]{2,10}));""")

    fun decodeHtmlEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        return htmlEntityRegex.replace(raw) { match ->
            val dec = match.groupValues[1]
            val hex = match.groupValues[2]
            val named = match.groupValues[3]
            when {
                dec.isNotEmpty() -> decodeCodePoint(dec.toIntOrNull(), match.value)
                hex.isNotEmpty() -> decodeCodePoint(hex.toIntOrNull(16), match.value)
                else -> when (named.lowercase(Locale.ROOT)) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    "ndash" -> "\u2013"
                    "mdash" -> "\u2014"
                    "hellip" -> "\u2026"
                    "lsquo" -> "\u2018"
                    "rsquo" -> "\u2019"
                    "ldquo" -> "\u201C"
                    "rdquo" -> "\u201D"
                    else -> match.value
                }
            }
        }
    }

    private fun decodeCodePoint(codePoint: Int?, fallback: String): String {
        if (codePoint == null || codePoint !in 0x09..0x10FFFF || codePoint in 0xD800..0xDFFF) {
            return fallback
        }
        if (codePoint == 0xA0) return " "
        if (codePoint < 0x20 && codePoint != 0x09 && codePoint != 0x0A) return fallback
        return runCatching { String(Character.toChars(codePoint)) }.getOrDefault(fallback)
    }

    fun stripHtmlToPlainText(html: String): String {
        val noScripts = decodeHtmlEntities(
            html
                .replace(Regex("""(?is)<(script|style)[^>]*>.*?</\1>"""), " ")
                .replace(Regex("""(?i)<br\s*/?>"""), "\n")
                .replace(Regex("""(?i)</(p|div|li|tr|h[1-6])>"""), "\n")
                .replace(Regex("""<[^>]+>"""), " "),
        )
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

    fun formatForwardedBody(message: MailSummary, bodyText: String): String {
        val headerLines = buildList {
            add("---------- Forwarded message ----------")
            add("From: ${decodeHtmlEntities(message.from)}")
            val formattedDate = formatFullTimestamp(message.receivedAt).trim()
            if (formattedDate.isNotEmpty()) add("Date: $formattedDate")
            add("Subject: ${decodeHtmlEntities(message.shownSubject)}")
            if (message.to.isNotEmpty()) add("To: ${message.to.joinToString(", ")}")
        }.joinToString("\n")
        val cleanedBody = bodyText.trim()
        return if (cleanedBody.isEmpty()) {
            "\n\n$headerLines"
        } else {
            "\n\n$headerLines\n\n$cleanedBody"
        }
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

object MailRemoteImageParser {
    const val MAX_IMAGES_PER_MESSAGE = 8

    private val imgTagRegex = Regex("""(?is)<img\b([^>]*)>""")
    private val attrRegex = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val hiddenStyleRegex = Regex("""(?i)\b(?:display\s*:\s*none|visibility\s*:\s*hidden)\b""")
    private val tinyDimStyleRegex = Regex("""(?i)\b(?:width|height)\s*:\s*(?:0|1)(?:\.0+)?\s*(?:px)?(?:\s*;|\s*$)""")
    private val ipv4Regex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    private val numericHostRegex = Regex("""^(?:\d+|0x[0-9a-f]+|0[0-7]+(?:\.0?[0-7]+)*)$""", RegexOption.IGNORE_CASE)

    fun extractRemoteImages(bodyHtml: String?): List<MailRemoteImage> {
        if (bodyHtml.isNullOrBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<MailRemoteImage>()
        for (match in imgTagRegex.findAll(bodyHtml)) {
            if (results.size >= MAX_IMAGES_PER_MESSAGE) break
            val attrs = parseAttributes(match.groupValues[1])
            val rawSrc = attrs["src"]?.let(::decodeHtmlEntities)?.trim().orEmpty()
            if (rawSrc.isEmpty()) continue
            if (isLikelyTrackingPixel(attrs)) continue
            if (!isSafeHttpsImageUrl(rawSrc)) continue
            if (!seen.add(rawSrc)) continue
            val alt = attrs["alt"]?.let(::decodeHtmlEntities)?.trim().orEmpty()
            results += MailRemoteImage(url = rawSrc, altText = alt)
        }
        return results
    }

    fun isSafeHttpsImageUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2_048) return false
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) return false
        val port = uri.port
        if (port != -1 && port != 443) return false
        val rawHost = uri.host?.trim().orEmpty()
        if (rawHost.isEmpty()) return false
        val host = rawHost.trimStart('[').trimEnd(']').trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty() || isBlockedHost(host)) return false
        return true
    }

    internal fun isBlockedHost(host: String): Boolean {
        if (host == "localhost" || host == "ip6-localhost" || host == "ip6-loopback") return true
        if (host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".home.arpa")) {
            return true
        }
        if (host.contains(':')) {
            return isBlockedIpv6Literal(host)
        }
        val ipv4Match = ipv4Regex.matchEntire(host)
        if (ipv4Match != null) {
            val octets = (1..4).map { idx -> ipv4Match.groupValues[idx].toIntOrNull() ?: return true }
            if (octets.any { it !in 0..255 }) return true
            val o0 = octets[0]
            val o1 = octets[1]
            return o0 == 0 ||
                o0 == 10 ||
                o0 == 127 ||
                (o0 == 100 && o1 in 64..127) ||
                (o0 == 169 && o1 == 254) ||
                (o0 == 172 && o1 in 16..31) ||
                (o0 == 192 && o1 == 168) ||
                o0 >= 224
        }
        if (numericHostRegex.matches(host)) return true
        if (!host.contains('.')) return true
        return false
    }

    private fun isBlockedIpv6Literal(host: String): Boolean {
        val compact = host.lowercase(Locale.ROOT)
        if (compact == "::" || compact == "::1" || compact.startsWith("0:0:0:0:0:0:0:")) return true
        if (compact.startsWith("fe8") || compact.startsWith("fe9") || compact.startsWith("fea") || compact.startsWith("feb")) return true
        if (compact.startsWith("fc") || compact.startsWith("fd") || compact.startsWith("ff")) return true
        if (compact.contains("::ffff:")) return true
        return false
    }

    private fun parseAttributes(rawAttrs: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (match in attrRegex.findAll(rawAttrs)) {
            val key = match.groupValues[1].lowercase(Locale.ROOT)
            val value = match.groupValues[2].ifEmpty {
                match.groupValues[3].ifEmpty { match.groupValues[4] }
            }
            map[key] = value
        }
        return map
    }

    private fun isLikelyTrackingPixel(attrs: Map<String, String>): Boolean {
        val width = parsePixelDimension(attrs["width"])
        val height = parsePixelDimension(attrs["height"])
        if ((width != null && width <= 1) || (height != null && height <= 1)) return true
        val style = attrs["style"].orEmpty()
        if (style.isNotEmpty() && (hiddenStyleRegex.containsMatchIn(style) || tinyDimStyleRegex.containsMatchIn(style))) {
            return true
        }
        return false
    }

    private fun parsePixelDimension(raw: String?): Int? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.removeSuffix("px")?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        return cleaned.toIntOrNull()
    }

    private fun decodeHtmlEntities(raw: String): String = MailTextUtils.decodeHtmlEntities(raw)
}
