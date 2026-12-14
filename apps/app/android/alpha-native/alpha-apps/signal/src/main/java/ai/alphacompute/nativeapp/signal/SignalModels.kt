package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import java.net.URI
import java.util.Locale

enum class SignalConnectionState(val wireValue: String) {
    DISCONNECTED("disconnected"),
    LINKING("linking"),
    CONNECTED("connected"),
    ERROR("error");

    companion object {
        fun fromWire(raw: String?): SignalConnectionState =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: DISCONNECTED
    }
}

enum class SignalAuthStage(val wireValue: String) {
    SIGNED_OUT("SignedOut"),
    MODE_CHOICE("ModeChoice"),
    REGISTER_PHONE("RegisterPhone"),
    REGISTER_CAPTCHA("RegisterCaptcha"),
    REGISTER_VERIFY("RegisterVerify"),
    REGISTER_PROFILE_PIN("RegisterProfilePin"),
    LINK_SECONDARY_QR("LinkSecondaryQr"),
    LINK_SECONDARY_NAMING("LinkSecondaryNaming"),
    MIGRATE_CHOOSE("MigrateChoose"),
    MIGRATE_SVR_PIN("MigrateSvrPin"),
    MIGRATE_DEVICE_TRANSFER("MigrateDeviceTransfer"),
    MIGRATE_BACKUP_IMPORT("MigrateBackupImport"),
    AUTHENTICATED("Authenticated"),
    SESSION_EXPIRED("SessionExpired");

    companion object {
        fun fromWire(raw: String?): SignalAuthStage? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class SignalOnboardingChoice {
    HUB,
    REGISTER,
    LINK,
    MIGRATE,
}

enum class SignalChatFilter(val label: String, val wireValue: String) {
    ALL("All", "all"),
    UNREAD("Unread", "unread"),
    GROUPS("Groups", "groups"),
    REQUESTS("Requests", "requests"),
    ARCHIVED("Archived", "archived"),
    NOTE_TO_SELF("Note to Self", "note-to-self");

    val unreadOnly: Boolean
        get() = this == UNREAD

    companion object {
        fun railFilters(requestCount: Int): List<SignalChatFilter> = buildList {
            add(ALL)
            add(UNREAD)
            add(GROUPS)
            if (requestCount > 0) {
                add(REQUESTS)
            }
        }
    }
}

data class SignalStatus(
    val state: SignalConnectionState,
    val connected: Boolean,
    val linking: Boolean,
    val aci: String? = null,
    val pni: String? = null,
    val number: String? = null,
    val deviceId: Int? = null,
    val deviceName: String? = null,
    val provisioningUri: String? = null,
    val chatCount: Int = 0,
    val unreadCount: Int = 0,
    val websocketConnected: Boolean = false,
    val lastSyncAt: Long? = null,
    val error: String? = null,
    val backend: String? = null,
    val authStage: String? = null,
    val accountMode: String? = null,
    val transferMethod: String? = null,
    val transferSasCode: String? = null,
    val transferTicket: Long? = null,
    val transferUri: String? = null,
    val resendAt: Long = 0L,
    val pinTriesLeft: Int = 0,
    val regLock: Boolean = false,
    val configured: Boolean = true,
    val qrExpiresAt: Long = 0L,
    val serverNowMs: Long = 0L,
    val troubleCode: String? = null,
    val credentialRevision: Long? = null,
) {
    val parsedStage: SignalAuthStage?
        get() = SignalAuthStage.fromWire(authStage)

    val isLinked: Boolean
        get() = connected && state == SignalConnectionState.CONNECTED

    val isLinking: Boolean
        get() = linking || state == SignalConnectionState.LINKING

    val isAwaitingLinkConfirm: Boolean
        get() = parsedStage == SignalAuthStage.LINK_SECONDARY_NAMING
}

data class SignalLinkStart(
    val provisioningUuid: String,
    val provisioningUri: String,
    val deviceName: String,
    val expiresAt: Long,
)

internal fun signalTitle(id: String, title: String?): String {
    val text = title?.trim().orEmpty()
    if (id.startsWith("group:") || id.startsWith("grp:")) {
        if (text.isEmpty() || text == id || text == id.substringAfter(':')) return "Signal Group"
    }
    return text.ifEmpty { id }
}

/** UI-only thumbnail. Never include the encoded value in chat diagnostics. */
class SignalThumbnail private constructor(internal val encoded: String) {
    override fun toString() = "[local picture]"
    override fun equals(other: Any?) = other is SignalThumbnail && encoded == other.encoded
    override fun hashCode() = encoded.hashCode()

    companion object {
        internal fun fromList(value: String?): SignalThumbnail? =
            value?.takeIf { it.length in 8..4096 && it.startsWith("/9j/") }?.let(::SignalThumbnail)
    }
}

data class SignalChat(
    val id: String,
    val type: String,
    val title: String,
    val number: String? = null,
    val aci: String? = null,
    val lastMessage: String? = null,
    val lastMessageAt: Long? = null,
    val unreadCount: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val archived: Boolean = false,
    val blocked: Boolean = false,
    val requestState: String = "Accepted",
    val safetyState: String = "Unverified",
    val disappearingSeconds: Int = 0,
    val isMember: Boolean = true,
    val isAdmin: Boolean = false,
    val adminOnly: Boolean = false,
    val memberCount: Int = 0,
    val members: List<String> = emptyList(),
    val typing: Boolean = false,
    val listedMessageId: Long? = null,
    val thumbnail: SignalThumbnail? = null,
    internal val nativeUniqueDirectName: Boolean = false,
) {
    val accepted: Boolean get() = !blocked && requestState == "Accepted"

    val isGroup: Boolean
        get() = type.equals("group", ignoreCase = true) || type.equals("GroupV2", ignoreCase = true)

    val isNoteToSelf: Boolean
        get() = type.equals("note-to-self", ignoreCase = true) || type.equals("NoteToSelf", ignoreCase = true)

    val isPendingRequest: Boolean
        get() = requestState.equals("PendingRequest", ignoreCase = true) || requestState.equals("pending", ignoreCase = true)

    val canWrite: Boolean
        get() = accepted && !isSafetyChanged && isMember && (!adminOnly || isAdmin)

    val isSafetyChanged: Boolean
        get() = safetyState.equals("Changed", ignoreCase = true)

    val isSafetyVerified: Boolean
        get() = safetyState.equals("Verified", ignoreCase = true)
}

data class SignalAttachment(
    val id: String,
    val contentType: String,
    val fileName: String? = null,
    val sizeBytes: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val caption: String? = null,
    val cdnNumber: Int = 0,
    val cached: Boolean = false,
    val voiceNote: Boolean = false,
) {
    val isVoiceMessage: Boolean
        get() = voiceNote && contentType.startsWith("audio/", ignoreCase = true)

    val isImage: Boolean
        get() = contentType.startsWith("image/", ignoreCase = true)

    val displayName: String
        get() = fileName?.takeIf { it.isNotBlank() } ?: when {
            isVoiceMessage && contentType == "audio/ogg" -> "voice-note.ogg"
            isVoiceMessage && contentType == "audio/aac" -> "voice-note.aac"
            isVoiceMessage -> "Voice message"
            isImage -> "Photo"
            else -> "Attachment"
        }
}

data class PendingSignalAttachment(
    val localId: String,
    val contentType: String,
    val fileName: String,
    val bytes: ByteArray,
    val width: Int = 0,
    val height: Int = 0,
    val voiceNote: Boolean = false,
) {
    val sizeBytes: Int
        get() = bytes.size

    val isImage: Boolean
        get() = contentType.startsWith("image/", ignoreCase = true)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PendingSignalAttachment) return false
        return localId == other.localId &&
            contentType == other.contentType &&
            fileName == other.fileName &&
            width == other.width &&
            height == other.height &&
            voiceNote == other.voiceNote &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = localId.hashCode()
        result = 31 * result + contentType.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + voiceNote.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

data class SignalAttachmentPayload(
    val attachment: SignalAttachment,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SignalAttachmentPayload) return false
        return attachment == other.attachment && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * attachment.hashCode() + bytes.contentHashCode()
}

data class SignalReaction(
    val emoji: String,
    val count: Int,
    val chosen: Boolean = false,
)

data class SignalQuote(
    val id: String,
    val author: String,
    val text: String,
)

data class SignalMessage(
    val id: String,
    val chatId: String,
    val senderId: String,
    val senderName: String,
    val direction: String,
    val text: String,
    val timestamp: Long,
    val read: Boolean,
    val attachments: List<SignalAttachment> = emptyList(),
    val replyTo: String? = null,
    val quote: SignalQuote? = null,
    val editCount: Int = 0,
    val editedAt: Long = 0L,
    val edited: Boolean = editCount > 0 || editedAt > 0L,
    val reactions: List<SignalReaction> = emptyList(),
    val expiresInSeconds: Int = 0,
    val receiptStatus: String = if (direction.equals("outbound", ignoreCase = true)) {
        if (read) "read" else "sent"
    } else {
        "received"
    },
    val deletedForMe: Boolean = false,
    val deletedForEveryone: Boolean = false,
) {
    val isOutbound: Boolean
        get() = direction.equals("outbound", ignoreCase = true)

    val numericId: Long?
        get() = id.trim().toLongOrNull()?.takeIf { it > 0L }

    val isEdited: Boolean
        get() = edited || editCount > 0 || editedAt > 0L

    val quoteText: String?
        get() = quote?.text

    val quoteAuthor: String?
        get() = quote?.author

    val isDeleted: Boolean
        get() = deletedForEveryone || deletedForMe

    val receiptIndicator: String?
        get() {
            if (!isOutbound) return null
            return when (receiptStatus.lowercase(Locale.ROOT)) {
                "failed" -> "Failed"
                "read" -> "✓✓ Read"
                "delivered" -> "✓✓"
                "sending" -> "…"
                else -> if (read) "✓✓ Read" else "✓"
            }
        }

    val previewLabel: String
        get() {
            if (isDeleted) {
                return if (isOutbound) "You deleted this message." else "This message was deleted."
            }
            if (text.isNotBlank()) return text
            val first = attachments.firstOrNull() ?: return ""
            return when {
                first.isVoiceMessage -> "[Voice message]"
                first.isImage -> if (attachments.size > 1) "[Photos]" else "[Photo]"
                !first.fileName.isNullOrBlank() -> "[File: ${first.fileName}]"
                else -> "[File]"
            }
        }
}

fun formatSignalAttachmentSize(sizeBytes: Int): String {
    if (sizeBytes <= 0) return ""
    val kb = 1024.0
    val mb = 1024.0 * 1024.0
    return when {
        sizeBytes < 1024 -> "$sizeBytes B"
        sizeBytes < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", sizeBytes / kb)
        else -> String.format(Locale.US, "%.1f MB", sizeBytes / mb)
    }
}

fun formatDisappearingDuration(seconds: Int): String = when {
    seconds <= 0 -> "Off"
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m"
    seconds < 86400 -> "${seconds / 3600}h"
    seconds < 604800 -> "${seconds / 86400}d"
    else -> "${seconds / 604800}w"
}

data class SignalSearchResult(
    val chatId: String,
    val chatTitle: String,
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val text: String,
    val timestamp: Long,
)

data class SignalSafetyNumber(
    val chatId: String,
    val digits: String,
    val state: String,
    val fingerprint: String,
    val verifiedAt: Long = 0L,
) {
    val digitGroups: List<String>
        get() {
            val clean = digits.filter(Char::isDigit)
            return if (clean.isEmpty()) emptyList() else clean.chunked(5)
        }
}

data class SignalLinkedDevice(
    val id: Int,
    val name: String,
    val lastSeen: Long = 0L,
    val isCurrent: Boolean = false,
    val isPrimary: Boolean = id == 1,
)

data class SignalAgentPolicy(
    val mode: String = "ProposalOnly",
    val autoChats: List<String> = emptyList(),
    val allowAutoReact: Boolean = false,
    val undoWindowMs: Int = 5_000,
)

data class SignalSendProposal(
    val id: Long,
    val revision: Int,
    val chatId: String,
    val chatTitle: String,
    val text: String,
    val createdAt: Long,
    val opKind: String = "SendText",
    val targetMsg: Long = 0L,
) {
    val canEditDraft: Boolean
        get() = opKind == "SendText" || opKind == "SendMessage"

    val approveLabel: String
        get() = when (opKind) {
            "SendText", "SendMessage", "ReplyText", "ReplyMessage" -> "Approve & Send"
            else -> "Approve"
        }

    val displayActionHeading: String
        get() = when (opKind) {
            "SendText", "SendMessage" -> "Suggested message"
            "ReplyText", "ReplyMessage" -> "Suggested reply"
            "ForwardMsg" -> "Forward message"
            "React", "ReactMessage" -> "Suggested reaction"
            "EditMsg", "EditMessage" -> "Suggested edit"
            "DeleteMsg", "DeleteMessage" -> "Delete message"
            "SetTimer" -> "Disappearing messages"
            "ManageChat" -> "Chat update"
            "ManageGroup" -> "Group update"
            "VerifySafety", "VerifySafetyNumber" -> "Verify safety number"
            "ManageDevices" -> "Manage devices"
            "LinkCompanion" -> "Link device"
            "UnlinkDevice" -> "Unlink device"
            "ChangePolicy" -> "Ask Alpha settings"
            else -> "Suggested action"
        }
}

data class ParsedSignalIntent(
    val chatQuery: String? = null,
    val draftText: String = "",
)

object SignalIntentParser {
    fun isPairingLink(action: String?, raw: String?): Boolean {
        if (action != "android.intent.action.VIEW") return false
        val uri = runCatching { URI(raw?.trim().orEmpty()) }.getOrNull() ?: return false
        return "sgnl".equals(uri.scheme, ignoreCase = true) && "linkdevice".equals(uri.host, ignoreCase = true)
    }

    fun parse(action: String?, dataUri: String?): ParsedSignalIntent? {
        if (action != "android.intent.action.VIEW") return null
        val raw = dataUri?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!"sgnl".equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (host == "linkdevice") return null
        val query = UrlQueryCodec.parseQueryParams(uri.rawQuery)
        val target = query["p"] ?: query["phone"] ?: query["u"] ?: query["chat"] ?: query["id"]
        val text = query["text"]?.trim().orEmpty()
        return if (target.isNullOrBlank() && text.isEmpty()) {
            null
        } else {
            ParsedSignalIntent(chatQuery = target?.trim()?.takeIf { it.isNotEmpty() }, draftText = text)
        }
    }
}
