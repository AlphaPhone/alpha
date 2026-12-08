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
        get() = type.equals("group", ignoreCase = true)
}

data class SignalMessage(
    val id: String,
    val chatId: String,
    val senderId: String,
    val senderName: String,
    val direction: String,
    val text: String,
    val timestamp: Long,
    val read: Boolean,
) {
    val isOutbound: Boolean
        get() = direction.equals("outbound", ignoreCase = true)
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
)

data class ParsedSignalIntent(
    val chatQuery: String? = null,
    val draftText: String = "",
)

object SignalIntentParser {
    fun parse(action: String?, dataUri: String?): ParsedSignalIntent? {
        if (action != "android.intent.action.VIEW") return null
        val raw = dataUri?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!"sgnl".equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val query = UrlQueryCodec.parseQueryParams(uri.rawQuery)
        if (host == "linkdevice") return null
        val target = query["p"] ?: query["phone"] ?: query["u"] ?: query["chat"] ?: query["id"]
        val text = query["text"]?.trim().orEmpty()
        return if (target.isNullOrBlank() && text.isEmpty()) {
            null
        } else {
            ParsedSignalIntent(chatQuery = target?.trim()?.takeIf { it.isNotEmpty() }, draftText = text)
        }
    }
}
