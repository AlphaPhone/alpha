package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import java.net.URI
import java.util.Locale

enum class TelegramAuthStage(val wireName: String) {
    SIGNED_OUT("SignedOut"),
    SESSION_EXPIRED("SessionExpired"),
    PHONE_ENTRY("PhoneEntry"),
    CODE_PENDING("CodePending"),
    TWO_FACTOR_REQUIRED("TwoFactorRequired"),
    QR_PENDING("QrPending"),
    AUTHENTICATED("Authenticated"),
    UNKNOWN("Unknown");

    val isSignedIn: Boolean
        get() = this == AUTHENTICATED

    companion object {
        fun fromWire(raw: String?): TelegramAuthStage =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

enum class TelegramChatFilter(val wireValue: String, val label: String) {
    ALL("all", "All"),
    UNREAD("unread", "Unread"),
    ARCHIVED("archived", "Archived"),
}

data class TelegramCountry(
    val code: String,
    val dial: String,
    val name: String,
)

object TelegramPhoneNormalizer {
    val defaultCountry = TelegramCountry("US", "+1", "United States / Canada")

    val countries: List<TelegramCountry> = listOf(
        defaultCountry,
        TelegramCountry("GB", "+44", "United Kingdom"),
        TelegramCountry("DE", "+49", "Germany"),
        TelegramCountry("FR", "+33", "France"),
        TelegramCountry("ES", "+34", "Spain"),
        TelegramCountry("IT", "+39", "Italy"),
        TelegramCountry("NL", "+31", "Netherlands"),
        TelegramCountry("CH", "+41", "Switzerland"),
        TelegramCountry("SE", "+46", "Sweden"),
        TelegramCountry("PL", "+48", "Poland"),
        TelegramCountry("AU", "+61", "Australia"),
        TelegramCountry("JP", "+81", "Japan"),
        TelegramCountry("KR", "+82", "South Korea"),
        TelegramCountry("SG", "+65", "Singapore"),
        TelegramCountry("IN", "+91", "India"),
        TelegramCountry("BR", "+55", "Brazil"),
        TelegramCountry("MX", "+52", "Mexico"),
        TelegramCountry("AE", "+971", "United Arab Emirates"),
        TelegramCountry("IL", "+972", "Israel"),
        TelegramCountry("TR", "+90", "Turkey"),
        TelegramCountry("UA", "+380", "Ukraine"),
    )

    private val countriesByPrefix = countries.sortedByDescending { it.dial.length }

    fun normalize(dialCode: String, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("+")) {
            val digits = trimmed.substring(1).filter(Char::isDigit)
            return if (digits.length < 4) null else "+$digits"
        }
        val digits = trimmed.filter(Char::isDigit)
        val national = if (dialCode == "+39") digits else digits.trimStart('0')
        return if (national.length < 4) null else "$dialCode$national"
    }

    fun matchCountry(raw: String): TelegramCountry? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("+")) return null
        val compact = "+" + trimmed.substring(1).filter(Char::isDigit)
        if (compact.length <= 1) return null
        return countriesByPrefix.firstOrNull { compact.startsWith(it.dial) }
    }

    fun stripCountryPrefix(raw: String, dialCode: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(dialCode)) return raw
        return trimmed.removePrefix(dialCode).trimStart { it.isWhitespace() || it == '(' || it == ')' || it == '-' }
    }
}

data class TelegramUser(
    val id: Long,
    val firstName: String,
    val lastName: String? = null,
    val username: String? = null,
    val phone: String? = null,
    val photoVersion: String? = null,
) {
    val displayName: String
        get() = listOfNotNull(firstName.takeIf { it.isNotBlank() }, lastName?.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifBlank { username?.let { "@$it" } ?: "Telegram User" }

    val peerKey: String
        get() = "user:$id"
}

data class TelegramCodeHint(
    val delivery: String,
    val length: Int,
    val phone: String,
)

data class TelegramAccountStatus(
    val configured: Boolean,
    val stage: TelegramAuthStage,
    val trouble: String = "Fine",
    val work: String = "Idle",
    val user: TelegramUser? = null,
    val codeHint: TelegramCodeHint? = null,
    val passwordHint: String? = null,
    val qrUrl: String? = null,
    val qrExpiresAt: Long = 0L,
    val serverNowMs: Long = 0L,
    val floodUntil: Long = 0L,
    val resendAt: Long = 0L,
) {
    val isSignedIn: Boolean
        get() = stage.isSignedIn

    val isQrExpired: Boolean
        get() = stage == TelegramAuthStage.QR_PENDING &&
            qrExpiresAt > 0L &&
            serverNowMs > 0L &&
            qrExpiresAt <= serverNowMs

    val floodWaitSeconds: Long
        get() = if (floodUntil > serverNowMs && serverNowMs > 0L) {
            ((floodUntil - serverNowMs + 999L) / 1_000L).coerceAtLeast(1L)
        } else {
            0L
        }

    fun troubleMessage(): String? = when (trouble) {
        "", "Fine" -> null
        "WrongCode" -> "That verification code did not match. Check the code and try again."
        "ExpiredCode" -> "That code expired. Request a new code to continue."
        "WrongPassword" -> "Two-step password did not match. Try again."
        "FloodWait" -> "Telegram temporarily rate-limited sign-in. Wait a moment and retry."
        "InvalidPhone" -> "Enter a valid phone number including country code."
        "Unreachable" -> "Could not reach Telegram. Check your connection and try again."
        "BotRefused" -> "Bot accounts cannot sign in here."
        "SessionRevoked" -> "Telegram ended this sign-in session. Sign in again."
        else -> trouble
    }
}

enum class TelegramMediaKind(val wireValue: String, val label: String) {
    PHOTO("photo", "Photo"),
    FILE("file", "File"),
    VOICE("voice", "Voice note"),
}

data class TelegramPendingMedia(
    val kind: TelegramMediaKind,
    val mime: String,
    val fileName: String,
    val bytes: ByteArray,
    val durationSec: Int? = null,
) {
    val sizeBytes: Int
        get() = bytes.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TelegramPendingMedia) return false
        return kind == other.kind &&
            mime == other.mime &&
            fileName == other.fileName &&
            durationSec == other.durationSec &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + mime.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + (durationSec ?: 0)
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

object TelegramMediaPolicy {
    const val MAX_MEDIA_BYTES = 4 * 1024 * 1024

    private val photoMimes = setOf("image/jpeg", "image/png", "image/webp")
    private val voiceMimes = setOf("audio/ogg", "audio/opus", "audio/mpeg", "audio/mp4", "audio/webm")
    private val allAllowedMimes = photoMimes + voiceMimes + setOf(
        "image/gif",
        "application/pdf",
        "text/plain",
        "text/csv",
        "application/json",
    )

    private val extToMime = mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "json" to "application/json",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/opus",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "mp4" to "audio/mp4",
        "webm" to "audio/webm",
    )

    fun normalizeMime(rawMime: String?, fileName: String?): String? {
        val base = rawMime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (base == "image/jpg") return "image/jpeg"
        if (base in allAllowedMimes) return base
        val ext = fileName.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty()) return null
        return extToMime[ext]
    }

    fun cleanFileName(raw: String?, kind: TelegramMediaKind): String {
        val fallback = when (kind) {
            TelegramMediaKind.PHOTO -> "photo.jpg"
            TelegramMediaKind.VOICE -> "voice.ogg"
            TelegramMediaKind.FILE -> "file"
        }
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

    fun formatSize(bytes: Int): String {
        if (bytes <= 0) return ""
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    fun validate(
        bytes: ByteArray,
        rawFileName: String?,
        rawMime: String?,
        requestedKind: TelegramMediaKind,
        durationSec: Int? = null,
    ): Pair<TelegramPendingMedia?, String?> {
        if (bytes.isEmpty()) return null to "That file is empty."
        if (bytes.size > MAX_MEDIA_BYTES) return null to "Attachments must be 4 MB or smaller."
        val mime = normalizeMime(rawMime, rawFileName)
            ?: return null to when (requestedKind) {
                TelegramMediaKind.PHOTO -> "Choose a JPEG, PNG, or WebP photo."
                TelegramMediaKind.VOICE -> "Choose an OGG, MP3, M4A, or WebM audio file."
                TelegramMediaKind.FILE -> "Unsupported file type. Supported: PDF, text, CSV, JSON, images, and audio."
            }
        if (requestedKind == TelegramMediaKind.PHOTO && mime !in photoMimes) {
            return null to "Photos must be JPEG, PNG, or WebP."
        }
        if (requestedKind == TelegramMediaKind.VOICE && mime !in voiceMimes) {
            return null to "Voice notes must be OGG, Opus, MP3, M4A, or WebM audio."
        }
        val cleanName = cleanFileName(rawFileName, requestedKind)
        return TelegramPendingMedia(
            kind = requestedKind,
            mime = mime,
            fileName = cleanName,
            bytes = bytes,
            durationSec = durationSec?.coerceIn(0, 86_400),
        ) to null
    }

    fun validateProfilePhoto(
        bytes: ByteArray,
        rawFileName: String?,
        rawMime: String?,
    ): Pair<TelegramProfilePhotoUpload?, String?> {
        if (bytes.isEmpty()) return null to "That image file is empty."
        if (bytes.size > MAX_MEDIA_BYTES) return null to "Profile photos must be 4 MB or smaller."
        val mime = normalizeMime(rawMime, rawFileName)
        if (mime == null || mime !in photoMimes) {
            return null to "Choose a JPEG, PNG, or WebP image."
        }
        return TelegramProfilePhotoUpload(mime = mime, bytes = bytes) to null
    }
}

data class TelegramProfilePhotoUpload(
    val mime: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TelegramProfilePhotoUpload) return false
        return mime == other.mime && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * mime.hashCode() + bytes.contentHashCode()
}

data class TelegramMessageMedia(
    val kind: String,
    val id: String,
    val mime: String,
    val size: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val name: String? = null,
) {
    val isInlineImage: Boolean
        get() = (kind.equals("photo", ignoreCase = true) || mime.startsWith("image/", ignoreCase = true)) &&
            id.isNotBlank() &&
            (size == null || size <= TelegramMediaPolicy.MAX_MEDIA_BYTES)

    val displayLabel: String
        get() = when {
            kind.equals("photo", ignoreCase = true) -> "Photo"
            mime.startsWith("audio/", ignoreCase = true) -> name?.takeIf { it.isNotBlank() } ?: "Voice note"
            else -> name?.takeIf { it.isNotBlank() } ?: "File"
        }
}

data class TelegramProfileMember(
    val id: String,
    val name: String,
    val username: String? = null,
    val photoVersion: String? = null,
    val role: String = "member",
) {
    val roleBadge: String?
        get() = when (role.lowercase(Locale.ROOT)) {
            "creator" -> "Owner"
            "admin" -> "Admin"
            "restricted" -> "Restricted"
            else -> null
        }
}

data class TelegramPeerProfile(
    val chat: String,
    val kind: String,
    val title: String,
    val firstName: String? = null,
    val lastName: String? = null,
    val username: String? = null,
    val phone: String? = null,
    val about: String? = null,
    val photoVersion: String? = null,
    val commonChatsCount: Int? = null,
    val memberCount: Int? = null,
    val members: List<TelegramProfileMember> = emptyList(),
    val nextMembersOffset: Int? = null,
    val canViewMembers: Boolean = true,
) {
    val memberCountLabel: String?
        get() {
            val count = memberCount ?: return null
            return if (kind.equals("BroadcastChannel", ignoreCase = true)) {
                if (count == 1) "1 subscriber" else "$count subscribers"
            } else {
                if (count == 1) "1 member" else "$count members"
            }
        }
}

data class TelegramMeProfile(
    val user: TelegramUser,
    val about: String? = null,
)

data class TelegramProfileEdits(
    val firstName: String? = null,
    val lastName: String? = null,
    val about: String? = null,
)

data class TelegramPinResult(
    val chat: String,
    val messageId: Long,
    val pinned: Boolean,
)

data class TelegramReaction(
    val emoji: String,
    val count: Int,
    val chosen: Boolean,
)

data class TelegramMessage(
    val id: Long,
    val chat: String,
    val dateSec: Long,
    val text: String,
    val out: Boolean,
    val from: String? = null,
    val fromName: String? = null,
    val fromPhotoVersion: String? = null,
    val replyTo: Long? = null,
    val editDateSec: Long? = null,
    val reactions: List<TelegramReaction> = emptyList(),
    val media: TelegramMessageMedia? = null,
    val read: Boolean? = null,
) {
    val epochMs: Long
        get() = dateSec * 1_000L

    val previewText: String
        get() = text.ifBlank { media?.let { "[${it.displayLabel}]" }.orEmpty() }
}

data class TelegramChat(
    val chat: String,
    val title: String,
    val kind: String = "DirectMessage",
    val username: String? = null,
    val photoVersion: String? = null,
    val unread: Int = 0,
    val mentions: Int = 0,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val muteUntil: Long = 0L,
    val canPost: Boolean = true,
    val lastMessage: TelegramMessage? = null,
    val readOutboxMaxId: Long = 0L,
) {
    val isMuted: Boolean
        get() = muteUntil * 1_000L > System.currentTimeMillis()

    val isBroadcastChannel: Boolean
        get() = kind.equals("BroadcastChannel", ignoreCase = true)

    val isGroupChat: Boolean
        get() = kind.equals("GroupChat", ignoreCase = true) || kind.equals("Supergroup", ignoreCase = true)
}

enum class TelegramReceiptState {
    NONE,
    SENT,
    READ,
}

object TelegramReceiptResolver {
    fun resolveForMessage(
        message: TelegramMessage,
        chat: TelegramChat? = null,
        conversationMessages: List<TelegramMessage> = emptyList(),
    ): TelegramReceiptState {
        if (!message.out) return TelegramReceiptState.NONE
        if (message.read == true) return TelegramReceiptState.READ
        if (message.read == false) return TelegramReceiptState.SENT
        if (chat != null && chat.readOutboxMaxId > 0L) {
            return if (message.id <= chat.readOutboxMaxId) {
                TelegramReceiptState.READ
            } else {
                TelegramReceiptState.SENT
            }
        }
        val peerRepliedAfter = conversationMessages.any { !it.out && it.id > message.id }
        return if (peerRepliedAfter) TelegramReceiptState.READ else TelegramReceiptState.SENT
    }

    fun resolveForChatList(chat: TelegramChat): TelegramReceiptState {
        val last = chat.lastMessage ?: return TelegramReceiptState.NONE
        return resolveForMessage(message = last, chat = chat)
    }

    fun findReplyTarget(messages: List<TelegramMessage>, replyToId: Long?): TelegramMessage? {
        if (replyToId == null || replyToId <= 0L) return null
        return messages.firstOrNull { it.id == replyToId }
    }

    fun unreadChatCount(chats: List<TelegramChat>): Int =
        chats.count { it.unread > 0 }
}

data class TelegramProposal(
    val id: Long,
    val chat: String,
    val title: String,
    val text: String,
    val revision: Int,
)

data class TelegramSearchResults(
    val query: String,
    val chats: List<TelegramChat>,
    val messages: List<TelegramMessage>,
)

data class ParsedTelegramIntent(
    val username: String? = null,
    val chatId: String? = null,
    val phone: String? = null,
    val draftText: String = "",
)

object TelegramIntentParser {
    fun parse(action: String?, dataUri: String?): ParsedTelegramIntent? {
        if (action != "android.intent.action.VIEW" && action != "android.intent.action.SENDTO") {
            return null
        }
        val raw = dataUri?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!"tg".equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val query = UrlQueryCodec.parseQueryParams(uri.rawQuery)
        return when (host) {
            "resolve" -> {
                val domain = query["domain"]?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
                val phone = query["phone"]?.trim()?.takeIf { it.isNotEmpty() }
                val text = query["text"]?.trim().orEmpty()
                if (domain == null && phone == null && text.isEmpty()) null
                else ParsedTelegramIntent(username = domain, phone = phone, draftText = text)
            }
            "msg", "msg_url", "share" -> {
                val to = query["to"]?.trim()?.takeIf { it.isNotEmpty() }
                val urlPart = query["url"]?.trim().orEmpty()
                val textPart = query["text"]?.trim().orEmpty()
                val combined = listOf(textPart, urlPart).filter { it.isNotEmpty() }.joinToString(" ")
                if (to == null && combined.isEmpty()) null
                else ParsedTelegramIntent(
                    username = to?.takeIf { !it.all { ch -> ch.isDigit() || ch == '+' } }?.removePrefix("@"),
                    phone = to?.takeIf { it.all { ch -> ch.isDigit() || ch == '+' } },
                    draftText = combined,
                )
            }
            "user", "openmessage" -> {
                val userId = (query["id"] ?: query["user_id"])?.trim()?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }
                    ?: return null
                ParsedTelegramIntent(
                    chatId = "user:$userId",
                    draftText = query["text"]?.trim().orEmpty(),
                )
            }
            else -> null
        }
    }
}
