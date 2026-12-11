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

enum class SignalChatFilter(val label: String, val unreadOnly: Boolean) {
    ALL("All", false),
    UNREAD("Unread", true),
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
    val configured: Boolean = true,
    val qrExpiresAt: Long = 0L,
    val serverNowMs: Long = 0L,
    val troubleCode: String? = null,
) {
    val isLinked: Boolean
        get() = connected && state == SignalConnectionState.CONNECTED

    val isLinking: Boolean
        get() = linking || state == SignalConnectionState.LINKING
}

data class SignalLinkStart(
    val provisioningUuid: String,
    val provisioningUri: String,
    val deviceName: String,
    val expiresAt: Long,
)

data class SignalChat(
    val id: String,
    val type: String,
    val title: String,
    val number: String? = null,
    val aci: String? = null,
    val lastMessage: String? = null,
    val lastMessageAt: Long? = null,
    val unreadCount: Int = 0,
) {
    val isGroup: Boolean
        get() = type.equals("group", ignoreCase = true) || type.equals("GroupV2", ignoreCase = true)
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
) {
    val isImage: Boolean
        get() = contentType.startsWith("image/", ignoreCase = true)

    val displayName: String
        get() = fileName?.takeIf { it.isNotBlank() } ?: if (isImage) "Photo" else "Attachment"
}

data class PendingSignalAttachment(
    val localId: String,
    val contentType: String,
    val fileName: String,
    val bytes: ByteArray,
    val width: Int = 0,
    val height: Int = 0,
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
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = localId.hashCode()
        result = 31 * result + contentType.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + width
        result = 31 * result + height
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
    val reactions: List<SignalReaction> = emptyList(),
    val edited: Boolean = false,
    val deletedForEveryone: Boolean = false,
) {
    val isOutbound: Boolean
        get() = direction.equals("outbound", ignoreCase = true)

    val numericId: Long?
        get() = id.trim().toLongOrNull()?.takeIf { it > 0L }

    val previewLabel: String
        get() {
            if (deletedForEveryone) return "Message deleted"
            if (text.isNotBlank()) return text
            val first = attachments.firstOrNull() ?: return ""
            return when {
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

data class SignalSearchResult(
    val chatId: String,
    val chatTitle: String,
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val text: String,
    val timestamp: Long,
)

data class SignalSendProposal(
    val id: Long,
    val revision: Int,
    val chatId: String,
    val chatTitle: String,
    val text: String,
    val createdAt: Long,
    val opKind: String = "SendMessage",
) {
    val displayActionHeading: String
        get() = when (opKind) {
            "SendText", "SendMessage" -> "Agent Signal send waiting for approval"
            "SetTimer" -> "Agent Signal disappearing timer waiting for approval"
            "ChangePolicy" -> "Agent Signal policy change waiting for approval"
            "ReplyText", "ReplyMessage" -> "Agent Signal reply waiting for approval"
            "React", "ReactMessage" -> "Agent Signal reaction waiting for approval"
            "EditMsg", "EditMessage" -> "Agent Signal edit waiting for approval"
            "DeleteMsg", "DeleteMessage" -> "Agent Signal delete waiting for approval"
            "ManageChat" -> "Agent Signal chat update waiting for approval"
            "ManageGroup" -> "Agent Signal group update waiting for approval"
            "VerifySafety", "VerifySafetyNumber" -> "Agent Signal safety verification waiting for approval"
            "LinkCompanion", "UnlinkDevice", "ManageDevices" -> "Agent Signal device change waiting for approval"
            else -> "Agent Signal proposal waiting for approval"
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
