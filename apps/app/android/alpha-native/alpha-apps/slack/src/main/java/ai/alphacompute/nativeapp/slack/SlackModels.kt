package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import java.net.URI
import java.util.Locale

enum class SlackSection(val wireValue: String, val label: String) {
    ALL("all", "All"),
    UNREAD("unread", "Unread"),
    MENTIONS("mentions", "Mentions"),
    CHANNELS("channels", "Channels"),
    DIRECT("direct", "Direct"),
}

data class SlackAccount(
    val accountId: String,
    val teamId: String,
    val teamName: String,
    val userId: String,
    val userName: String,
)

data class SlackOAuthStart(
    val authorizeUrl: String,
    val state: String,
    val expiresAt: Long,
)

data class SlackConversation(
    val id: String,
    val kind: String,
    val name: String,
    val title: String,
    val topic: String? = null,
    val peer: String? = null,
    val peerImage: String? = null,
    val latestTs: String = "",
    val lastRead: String = "",
    val unread: Int = 0,
    val mentions: Int = 0,
    val threadReplies: Int = 0,
    val muted: Boolean = false,
) {
    val isChannel: Boolean
        get() = kind == "channel" || kind == "private"

    val isPrivateChannel: Boolean
        get() = kind == "private"

    val displayTitle: String
        get() = SlackTextFormatter.formatTitle(this)
}

data class SlackReaction(
    val name: String,
    val count: Int,
    val mine: Boolean,
)

data class SlackFile(
    val id: String,
    val name: String,
    val title: String? = null,
    val mimeType: String? = null,
    val size: Int = 0,
) {
    val displayName: String
        get() = title?.takeIf { it.isNotBlank() } ?: name.ifBlank { "File" }
}

data class SlackPendingUpload(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
) {
    val sizeBytes: Int
        get() = bytes.size

    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SlackPendingUpload) return false
        return fileName == other.fileName && mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

data class SlackUploadedFile(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val size: Int,
    val channelId: String,
    val threadTs: String? = null,
)

object SlackUploadPolicy {
    const val MAX_UPLOAD_BYTES = 4 * 1024 * 1024

    private val mimePattern = Regex("^[a-z0-9][a-z0-9!#\$&^_.+-]{0,63}/[a-z0-9][a-z0-9!#\$&^_.+-]{0,63}\$")

    private val extensionMime = mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "csv" to "text/csv",
        "json" to "application/json",
        "zip" to "application/zip",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "ogg" to "audio/ogg",
        "webm" to "audio/webm",
    )

    fun sanitizeFileName(raw: String?, fallback: String = "file"): String {
        val base = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
        if (base.isEmpty() || base == "." || base == "..") return fallback
        val clean = buildString {
            for (ch in base) {
                if (length >= 255) break
                if (ch.code > 0x1F && ch.code != 0x7F) append(ch)
            }
        }
        return if (clean.isEmpty() || clean == "." || clean == "..") fallback else clean
    }

    fun resolveMimeType(rawType: String?, fileName: String): String {
        val base = rawType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (base == "image/jpg") return "image/jpeg"
        if (mimePattern.matches(base) && base != "application/octet-stream") return base
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isNotEmpty()) {
            extensionMime[ext]?.let { return it }
        }
        return if (mimePattern.matches(base)) base else "application/octet-stream"
    }

    fun formatSize(bytes: Int): String {
        if (bytes <= 0) return ""
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    fun validate(bytes: ByteArray, rawFileName: String?, rawMimeType: String?): Pair<SlackPendingUpload?, String?> {
        if (bytes.isEmpty()) return null to "That file is empty."
        if (bytes.size > MAX_UPLOAD_BYTES) return null to "Attachments must be 4 MB or smaller."
        val safeName = sanitizeFileName(rawFileName, fallback = "file")
        val mime = resolveMimeType(rawMimeType, safeName)
        val resolvedName = if (rawFileName.isNullOrBlank() && mime.startsWith("image/")) "photo.jpg" else safeName
        return SlackPendingUpload(
            fileName = resolvedName,
            mimeType = mime,
            bytes = bytes,
        ) to null
    }
}

data class SlackMessage(
    val ts: String,
    val user: String,
    val userName: String,
    val userImage: String? = null,
    val text: String,
    val threadTs: String? = null,
    val replyCount: Int = 0,
    val latestReply: String? = null,
    val reactions: List<SlackReaction> = emptyList(),
    val files: List<SlackFile> = emptyList(),
    val edited: Boolean = false,
    val own: Boolean = false,
) {
    val epochMs: Long
        get() = SlackTextFormatter.tsToEpochMs(ts)

    val threadRootTs: String
        get() = threadTs ?: ts
}

data class SlackUser(
    val id: String,
    val name: String,
    val realName: String,
    val image: String? = null,
) {
    val displayName: String
        get() = SlackTextFormatter.memberLabel(id, realName) ?: SlackTextFormatter.memberLabel(id, name) ?: id
}

data class SlackSearchMatch(
    val channel: String,
    val channelName: String,
    val ts: String,
    val user: String,
    val userName: String,
    val text: String,
) {
    val epochMs: Long
        get() = SlackTextFormatter.tsToEpochMs(ts)
}

data class SlackDraft(
    val id: String,
    val accountId: String,
    val teamName: String,
    val channel: String,
    val destination: String,
    val text: String,
    val revision: Int,
    val phase: String,
) {
    val isOpen: Boolean
        get() = phase == "open"
}

object SlackTextFormatter {
    private val tokenRegex = Regex("<([^<>]+)>")
    private val memberToken = Regex("<@([UW][A-Z0-9]{1,31})(?:\\|([^<>]*))?>")
    private val standardMemberIdRegex = Regex("^[UW][A-Z0-9]{7,}$")
    private val lookupableMemberIdRegex = Regex("^[UW][A-Z0-9]{2,}$")
    private val directChannelIdRegex = Regex("^D[A-Z0-9]{6,}$")
    private val knownSystemUsers = mapOf(
        "USLACK" to "Slack",
        "USLACKBOT" to "Slackbot",
    )
    private val reactionGlyphs = mapOf(
        "+1" to "\uD83D\uDC4D",
        "thumbsup" to "\uD83D\uDC4D",
        "-1" to "\uD83D\uDC4E",
        "thumbsdown" to "\uD83D\uDC4E",
        "heart" to "\u2764\uFE0F",
        "fire" to "\uD83D\uDD25",
        "eyes" to "\uD83D\uDC40",
        "joy" to "\uD83D\uDE02",
        "tada" to "\uD83C\uDF89",
        "rocket" to "\uD83D\uDE80",
        "white_check_mark" to "\u2705",
        "check" to "\u2714\uFE0F",
        "sparkles" to "\u2728",
        "clap" to "\uD83D\uDC4F",
        "pray" to "\uD83D\uDE4F",
        "100" to "\uD83D\uDCAF",
        "thinking_face" to "\uD83E\uDD14",
        "wave" to "\uD83D\uDC4B",
        "warning" to "\u26A0\uFE0F",
        "bulb" to "\uD83D\uDCA1",
    )

    fun tsToEpochMs(ts: String): Long {
        val seconds = ts.trim().substringBefore('.').toLongOrNull() ?: return 0L
        return seconds * 1_000L
    }

    fun knownSystemUserName(id: String?): String? {
        val clean = id?.trim() ?: return null
        if (clean.isEmpty()) return null
        return knownSystemUsers[clean]
    }

    fun isRawSlackMemberId(value: String): Boolean {
        val clean = value.trim()
        if (clean in knownSystemUsers) return true
        return standardMemberIdRegex.matches(clean) && clean.any { it.isDigit() }
    }

    fun isLookupableSlackMemberId(value: String): Boolean =
        lookupableMemberIdRegex.matches(value.trim())

    fun unresolvedPeerId(conversation: SlackConversation): String? {
        if (conversation.kind != "direct") return null
        val rawTitle = conversation.title.trim()
        val isSelfSuffix = rawTitle.endsWith(" (you)")
        val strippedTitle = if (isSelfSuffix) rawTitle.removeSuffix(" (you)").trim() else rawTitle
        val candidatePeer = conversation.peer?.trim()?.takeIf { it.isNotEmpty() }
            ?: strippedTitle.takeIf { isRawSlackMemberId(it) }
            ?: conversation.name.trim().takeIf { isRawSlackMemberId(it) }
            ?: return null
        if (!isLookupableSlackMemberId(candidatePeer)) return null
        val titleIsUnresolved = rawTitle.isEmpty() ||
            rawTitle == conversation.id ||
            directChannelIdRegex.matches(rawTitle) ||
            rawTitle == candidatePeer ||
            strippedTitle == candidatePeer ||
            isRawSlackMemberId(rawTitle) ||
            isRawSlackMemberId(strippedTitle)
        return if (titleIsUnresolved) candidatePeer else null
    }

    fun resolvedDirectTitleOrNull(
        conversation: SlackConversation,
        directory: Map<String, SlackUser>,
        activeAccount: SlackAccount? = null,
    ): String? {
        val peerId = unresolvedPeerId(conversation) ?: return null
        val rawTitle = conversation.title.trim()
        val isSelf = rawTitle.endsWith(" (you)") ||
            (activeAccount != null && peerId == activeAccount.userId)
        val directoryName = directory[peerId]
            ?.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != peerId && !isRawSlackMemberId(it) }
        if (directoryName != null) {
            return if (isSelf) "$directoryName (you)" else directoryName
        }
        if (isSelf) {
            val selfName = activeAccount?.userName?.trim()?.takeIf { it.isNotEmpty() && !isRawSlackMemberId(it) }
            if (selfName != null) {
                return "$selfName (you)"
            }
        }
        return null
    }

    fun formatTitle(
        conversation: SlackConversation,
        directory: Map<String, SlackUser> = emptyMap(),
        activeAccount: SlackAccount? = null,
    ): String {
        if (conversation.kind == "channel" || conversation.kind == "private") {
            return "#${conversation.name.trimStart('#')}"
        }
        if (conversation.kind == "group" && conversation.title.startsWith("mpdm-")) {
            return formatMpdmSlug(conversation.title)
        }
        if (conversation.kind == "direct") {
            return formatDirectTitle(conversation, directory, activeAccount)
        }
        return conversation.title.ifBlank { conversation.name.ifBlank { conversation.id } }
    }

    fun formatSearchChannelTitle(
        match: SlackSearchMatch,
        conversations: List<SlackConversation> = emptyList(),
        directory: Map<String, SlackUser> = emptyMap(),
        activeAccount: SlackAccount? = null,
    ): String {
        val existing = conversations.firstOrNull { it.id == match.channel }
        if (existing != null) {
            return formatTitle(existing, directory, activeAccount)
        }
        val cleaned = match.channelName.trimStart('#').trim()
        if (cleaned.startsWith("mpdm-")) {
            return formatMpdmSlug(cleaned)
        }
        if (match.channel.startsWith("D")) {
            return formatDirectTitle(
                SlackConversation(
                    id = match.channel,
                    kind = "direct",
                    name = cleaned.ifBlank { match.channel },
                    title = cleaned.ifBlank { match.channel },
                ),
                directory = directory,
                activeAccount = activeAccount,
            )
        }
        return "#${cleaned.ifBlank { match.channel }}"
    }

    private fun formatMpdmSlug(value: String): String =
        value
            .removePrefix("mpdm-")
            .replace(Regex("-\\d+$"), "")
            .split("--")
            .joinToString(", ")

    private fun formatDirectTitle(
        conversation: SlackConversation,
        directory: Map<String, SlackUser>,
        activeAccount: SlackAccount?,
    ): String {
        val rawTitle = conversation.title.trim()
        val isSelfSuffix = rawTitle.endsWith(" (you)")
        val strippedTitle = if (isSelfSuffix) rawTitle.removeSuffix(" (you)").trim() else rawTitle
        val candidatePeer = conversation.peer?.trim()?.takeIf { it.isNotEmpty() }
            ?: strippedTitle.takeIf { isRawSlackMemberId(it) }
            ?: conversation.name.trim().takeIf { isRawSlackMemberId(it) }
        val isSelf = isSelfSuffix || (activeAccount != null && candidatePeer != null && candidatePeer == activeAccount.userId)
        val titleIsUnresolved = rawTitle.isEmpty() ||
            rawTitle == conversation.id ||
            directChannelIdRegex.matches(rawTitle) ||
            (candidatePeer != null && (rawTitle == candidatePeer || strippedTitle == candidatePeer)) ||
            isRawSlackMemberId(rawTitle) ||
            isRawSlackMemberId(strippedTitle)
        if (!titleIsUnresolved) {
            return rawTitle
        }

        val directoryName = candidatePeer?.let { directory[it] }
            ?.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != candidatePeer && !isRawSlackMemberId(it) }
        if (directoryName != null) {
            return if (isSelf) "$directoryName (you)" else directoryName
        }

        if (isSelf) {
            val selfName = activeAccount?.userName?.trim()?.takeIf { it.isNotEmpty() && !isRawSlackMemberId(it) }
            if (selfName != null) {
                return "$selfName (you)"
            }
        }

        val systemName = knownSystemUserName(candidatePeer)
            ?: knownSystemUserName(strippedTitle)
            ?: knownSystemUserName(conversation.name)
        if (systemName != null) {
            return systemName
        }

        val cleanName = conversation.name.trim().takeIf {
            it.isNotEmpty() &&
                it != conversation.id &&
                it != candidatePeer &&
                !directChannelIdRegex.matches(it) &&
                !isRawSlackMemberId(it)
        }
        if (cleanName != null) {
            return if (isSelf) "$cleanName (you)" else cleanName
        }

        if (rawTitle.isNotEmpty() && !directChannelIdRegex.matches(rawTitle) && !isRawSlackMemberId(rawTitle) && rawTitle != candidatePeer) {
            return rawTitle
        }
        return "Direct message"
    }

    internal fun memberTokens(raw: String): Sequence<MatchResult> = memberToken.findAll(raw)

    internal fun memberLabel(id: String, value: String?): String? =
        value?.trim()?.trimStart('@')?.takeUnless { it.isBlank() || it == id || isRawSlackMemberId(it) }

    internal fun namedMember(id: String, directory: Map<String, SlackUser>): SlackUser? =
        directory[id]?.takeIf { it.id == id && memberLabel(id, it.displayName) != null }

    internal fun senderName(id: String, label: String, directory: Map<String, SlackUser>): String =
        namedMember(id, directory)?.displayName ?: memberLabel(id, label) ?: knownSystemUserName(id) ?: "Member"

    internal fun mentionName(
        id: String,
        label: String?,
        directory: Map<String, SlackUser>,
        unknown: Set<String>,
    ): String {
        val name = namedMember(id, directory)?.displayName ?: memberLabel(id, label) ?: knownSystemUserName(id)
            ?: if (id in unknown) "Unknown member" else "Looking up…"
        return "@${name.trimStart('@')}"
    }

    fun formatMessageText(
        raw: String,
        directory: Map<String, SlackUser> = emptyMap(),
        unknown: Set<String> = emptySet(),
    ): String {
        if (raw.isEmpty()) return ""
        val unwrapped = tokenRegex.replace(raw) { match ->
            val token = match.groupValues[1]
            val pipe = token.indexOf('|')
            val target = if (pipe >= 0) token.substring(0, pipe) else token
            val label = if (pipe >= 0) token.substring(pipe + 1) else null
            when {
                target.startsWith("#") -> {
                    val name = label?.takeIf { it.isNotBlank() } ?: target.drop(1)
                    "#${name.trimStart('#')}"
                }
                target.startsWith("@") -> mentionName(target.drop(1), label, directory, unknown)
                target.startsWith("!") -> {
                    val directive = target.drop(1)
                    when {
                        directive in setOf("here", "channel", "everyone") -> "@$directive"
                        !label.isNullOrBlank() -> label
                        else -> "@$directive"
                    }
                }
                target.startsWith("mailto:") -> {
                    val addr = target.removePrefix("mailto:")
                    if (label.isNullOrBlank() || label.equals(addr, ignoreCase = true)) addr else "$label ($addr)"
                }
                target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true) -> {
                    if (label.isNullOrBlank() || label.equals(target, ignoreCase = true)) target else "$label ($target)"
                }
                !label.isNullOrBlank() -> label
                else -> token
            }
        }
        return unwrapped
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    fun reactionDisplay(name: String): String {
        val base = name.substringBefore("::skin-tone-")
        return reactionGlyphs[base] ?: ":$base:"
    }

    fun workspaceMonogram(teamName: String): String {
        val words = teamName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return "SL"
        if (words.size == 1) {
            return words.first().take(2).uppercase(Locale.ROOT)
        }
        return "${words[0].first().uppercaseChar()}${words[1].first().uppercaseChar()}"
    }
}

/** Restores original Slack tokens outside the edited span. Typing a matching name cannot create a mention. */
internal class SlackMentionEdit(
    private val raw: String,
    directory: Map<String, SlackUser>,
    unknown: Set<String>,
) {
    private val originals = mutableListOf<Pair<IntRange, String>>()
    val text = buildString {
        var pos = 0
        for (token in SlackTextFormatter.memberTokens(raw)) {
            append(raw, pos, token.range.first)
            val start = length
            append(SlackTextFormatter.mentionName(token.groupValues[1], token.groupValues[2], directory, unknown))
            originals += (start until length) to token.value
            pos = token.range.last + 1
        }
        append(raw, pos, raw.length)
    }

    fun edited(next: String): String {
        if (text == next) return raw
        val prefix = text.commonPrefixWith(next).length
        val suffix = minOf(text.commonSuffixWith(next).length, minOf(text.length, next.length) - prefix)
        val result = StringBuilder(next)
        for ((range, token) in originals.asReversed()) {
            val shift = when {
                range.last < prefix -> 0
                range.first >= text.length - suffix -> next.length - text.length
                else -> continue
            }
            result.replace(range.first + shift, range.last + 1 + shift, token)
        }
        return result.toString()
    }
}

data class SlackChannelGroups(
    val channels: List<SlackConversation>,
    val directMessages: List<SlackConversation>,
) {
    val totalCount: Int
        get() = channels.size + directMessages.size

    val channelsUnread: Int
        get() = channels.sumOf { it.unread }

    val directMessagesUnread: Int
        get() = directMessages.sumOf { it.unread }
}

data class SlackThreadPresentation(
    val parent: SlackMessage?,
    val replies: List<SlackMessage>,
) {
    val replyCount: Int
        get() = replies.size
}

object SlackChannelGrouping {
    fun partition(
        conversations: List<SlackConversation>,
        section: SlackSection,
        searchQuery: String = "",
        directory: Map<String, SlackUser> = emptyMap(),
        activeAccount: SlackAccount? = null,
    ): SlackChannelGroups {
        val needle = searchQuery.trim().lowercase(Locale.ROOT)
        val filtered = if (needle.isEmpty()) {
            conversations
        } else {
            conversations.filter { conv ->
                SlackTextFormatter.formatTitle(conv, directory, activeAccount).lowercase(Locale.ROOT).contains(needle) ||
                    conv.name.lowercase(Locale.ROOT).contains(needle) ||
                    conv.title.lowercase(Locale.ROOT).contains(needle) ||
                    conv.topic?.lowercase(Locale.ROOT)?.contains(needle) == true
            }
        }
        val channels = when (section) {
            SlackSection.DIRECT -> emptyList()
            else -> filtered.filter { it.isChannel }
        }
        val directMessages = when (section) {
            SlackSection.CHANNELS -> emptyList()
            else -> filtered.filterNot { it.isChannel }
        }
        return SlackChannelGroups(
            channels = channels,
            directMessages = directMessages,
        )
    }

    fun buildThreadPresentation(
        activeThreadTs: String?,
        channelMessages: List<SlackMessage>,
        threadReplies: List<SlackMessage>,
    ): SlackThreadPresentation {
        if (activeThreadTs.isNullOrBlank()) {
            return SlackThreadPresentation(parent = null, replies = emptyList())
        }
        val parent = threadReplies.firstOrNull { it.ts == activeThreadTs }
            ?: channelMessages.firstOrNull { it.ts == activeThreadTs }
        val replies = threadReplies.filterNot { it.ts == activeThreadTs }
        return SlackThreadPresentation(parent = parent, replies = replies)
    }
}

sealed interface ParsedSlackIntent {
    data class OAuthCallback(
        val code: String?,
        val state: String?,
        val error: String?,
    ) : ParsedSlackIntent

    data class DeepLink(
        val teamId: String? = null,
        val channelId: String? = null,
        val userId: String? = null,
    ) : ParsedSlackIntent
}

object SlackOAuthValidator {
    private val stateRegex = Regex("^[A-Za-z0-9_-]{4,128}$")

    fun isValidAuthorizeUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!"slack.com".equals(uri.host, ignoreCase = true)) return false
        if (uri.rawPath != "/oauth/v2/authorize") return false
        val query = UrlQueryCodec.parseQueryParams(uri.rawQuery)
        val redirect = query["redirect_uri"].orEmpty()
        if (redirect != "alphaphone://slack/oauth/standalone" && redirect != "alphaphone://slack/oauth/callback") {
            return false
        }
        if (query["code_challenge_method"] != "S256") return false
        val state = query["state"].orEmpty()
        return stateRegex.matches(state)
    }
}

object SlackIntentParser {
    fun parse(action: String?, dataUri: String?): ParsedSlackIntent? {
        if (action != "android.intent.action.VIEW") return null
        val raw = dataUri?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val query = UrlQueryCodec.parseQueryParams(uri.rawQuery)
        if (scheme == "alphaphone" && host == "slack") {
            val path = uri.rawPath.orEmpty()
            if (path == "/oauth/standalone" || path == "/oauth/callback") {
                return ParsedSlackIntent.OAuthCallback(
                    code = query["code"]?.trim()?.takeIf { it.isNotEmpty() },
                    state = query["state"]?.trim()?.takeIf { it.isNotEmpty() },
                    error = query["error"]?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
            return null
        }
        if (scheme == "slack") {
            val team = query["team"]?.trim()?.takeIf { it.isNotEmpty() }
            val id = query["id"]?.trim()?.takeIf { it.isNotEmpty() }
            return when (host) {
                "channel" -> ParsedSlackIntent.DeepLink(teamId = team, channelId = id)
                "user" -> ParsedSlackIntent.DeepLink(teamId = team, userId = id)
                "open" -> ParsedSlackIntent.DeepLink(teamId = team)
                else -> if (team != null || id != null) ParsedSlackIntent.DeepLink(teamId = team, channelId = id) else null
            }
        }
        return null
    }
}
