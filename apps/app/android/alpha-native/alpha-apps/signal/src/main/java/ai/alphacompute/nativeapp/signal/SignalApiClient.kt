package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.AgentHttpResult
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonString
import ai.alphacompute.nativeapp.chatkit.JsonWriter
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.chatkit.ReplyDraftTurn
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import java.util.Base64

sealed interface SignalApiResult<out T> {
    data class Ok<T>(val value: T) : SignalApiResult<T>
    data object NotOffered : SignalApiResult<Nothing>
    data class Error(val message: String, val code: String = "") : SignalApiResult<Nothing>
    data class Unreachable(val message: String) : SignalApiResult<Nothing>
}

data class SignalChatsResponse(
    val chats: List<SignalChat>,
    val totalUnread: Int,
)

class SignalApiClient(
    private val agent: ResidentAgentClient,
) {
    suspend fun getStatus(): SignalApiResult<SignalStatus> =
        when (val res = agent.get("$ROOT/status")) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal status response.")
                SignalApiResult.Ok(parseStatus(json))
            }
            is AgentHttpResult.HttpError -> {
                if (res.status == 404) SignalApiResult.NotOffered
                else SignalApiResult.Error(res.message, res.code)
            }
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }

    suspend fun startQrLink(deviceName: String = DEFAULT_DEVICE_NAME): SignalApiResult<SignalLinkStart> {
        val cleanName = deviceName.trim().ifEmpty { DEFAULT_DEVICE_NAME }
        val body = JsonWriter.obj {
            put("deviceName", cleanName)
        }
        val primary = agent.post("$ROOT/sign-in/qr", body, timeoutMs = LINK_START_TIMEOUT_MS)
        val res = if (primary is AgentHttpResult.HttpError && primary.status == 404) {
            agent.post("$ROOT/link/start", body, timeoutMs = LINK_START_TIMEOUT_MS)
        } else {
            primary
        }
        return when (res) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal QR provisioning response.")
                val uri = json.nonBlankStringOrNull("provisioningUri")
                    ?: return SignalApiResult.Error("Signal provisioning URI missing from response.")
                val uuid = json.nonBlankStringOrNull("provisioningUuid") ?: ""
                val resolvedName = json.nonBlankStringOrNull("deviceName") ?: cleanName
                val expiresAt = json.longOrNull("expiresAt") ?: 0L
                SignalApiResult.Ok(SignalLinkStart(uuid, uri, resolvedName, expiresAt))
            }
            is AgentHttpResult.HttpError -> {
                if (res.status == 404) SignalApiResult.NotOffered
                else SignalApiResult.Error(res.message, res.code)
            }
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun signOut(wipe: Boolean = true): SignalApiResult<Boolean> {
        val body = JsonWriter.obj { put("wipe", wipe) }
        return when (val res = agent.post("$ROOT/sign-out", body)) {
            is AgentHttpResult.Success -> {
                SignalApiResult.Ok(res.json?.boolOrNull("wiped") ?: wipe)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun listChats(
        query: String = "",
        unreadOnly: Boolean = false,
        limit: Int = 50,
    ): SignalApiResult<SignalChatsResponse> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/chats",
            listOf(
                "query" to query.trim().takeIf { it.isNotEmpty() },
                "filter" to if (unreadOnly) "unread" else null,
                "limit" to limit.toString(),
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal chats response.")
                val chats = json.arrayOrNull("chats")?.objects()?.mapNotNull(::parseChat).orEmpty()
                val totalUnread = json.intOrNull("totalUnread") ?: chats.sumOf { it.unreadCount }
                SignalApiResult.Ok(SignalChatsResponse(chats, totalUnread))
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getHistory(chatId: String, limit: Int = 50): SignalApiResult<List<SignalMessage>> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/history",
            listOf("chat" to chatId, "limit" to limit.toString()),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal history response.")
                val messages = json.arrayOrNull("messages")
                    ?.objects()
                    ?.mapNotNull(::parseMessage)
                    .orEmpty()
                    .sortedWith(compareBy<SignalMessage> { it.timestamp }.thenBy { it.id })
                SignalApiResult.Ok(messages)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun searchMessages(
        query: String,
        chatId: String? = null,
        limit: Int = 25,
    ): SignalApiResult<List<SignalSearchResult>> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/search",
            listOf(
                "query" to query.trim(),
                "chat" to chatId?.trim()?.takeIf { it.isNotEmpty() },
                "limit" to limit.toString(),
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal search response.")
                val results = json.arrayOrNull("results")?.objects()?.mapNotNull(::parseSearchResult).orEmpty()
                SignalApiResult.Ok(results)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun sendMessage(chatId: String, text: String): SignalApiResult<SignalMessage> {
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("text", text)
        }
        return when (val res = agent.post("$ROOT/send", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal send response.")
                val message = json.objectOrNull("message")?.let(::parseMessage)
                    ?: return SignalApiResult.Error("Signal send response missing message receipt.")
                SignalApiResult.Ok(message)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun sendMediaMessage(
        chatId: String,
        text: String,
        attachments: List<PendingSignalAttachment>,
    ): SignalApiResult<SignalMessage> {
        val attachmentIds = mutableListOf<String>()
        for (item in attachments) {
            when (val uploaded = uploadAttachment(item)) {
                is SignalApiResult.Ok -> attachmentIds.add(uploaded.value)
                is SignalApiResult.Error -> return uploaded
                is SignalApiResult.Unreachable -> return uploaded
                SignalApiResult.NotOffered -> return SignalApiResult.NotOffered
            }
        }
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("text", text)
            putArray("attachmentIds") { attachmentIds.forEach { add(JsonString(it)) } }
        }
        return when (val res = agent.post("$ROOT/send", body, timeoutMs = MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal media send response.")
                val message = json.objectOrNull("message")?.let(::parseMessage)
                    ?: return SignalApiResult.Error("Signal media send response missing message receipt.")
                SignalApiResult.Ok(message)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    private suspend fun uploadAttachment(item: PendingSignalAttachment): SignalApiResult<String> {
        val body = JsonWriter.obj {
            put("mime", item.contentType)
            put("base64", Base64.getEncoder().encodeToString(item.bytes))
            put("fileName", item.fileName)
        }
        return when (val res = agent.post("$ROOT/attachments", body, timeoutMs = MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> res.json?.nonBlankStringOrNull("id")?.let { SignalApiResult.Ok(it) }
                ?: SignalApiResult.Error("Signal attachment upload response missing its id.")
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getAttachment(attachmentId: String): SignalApiResult<SignalAttachmentPayload> {
        val path = "$ROOT/attachments/${UrlQueryCodec.encodeComponent(attachmentId.trim())}"
        return when (val res = agent.get(path, timeoutMs = MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal attachment response.")
                val id = json.nonBlankStringOrNull("id")
                    ?: return SignalApiResult.Error("Signal attachment response missing its id.")
                val dataBase64 = json.nonBlankStringOrNull("base64")
                    ?: return SignalApiResult.Error("Signal attachment response missing attachment bytes.")
                val bytes = runCatching { Base64.getDecoder().decode(dataBase64) }.getOrNull()
                    ?: return SignalApiResult.Error("Signal attachment response contained invalid Base64.")
                val attachment = SignalAttachment(
                    id = id,
                    contentType = json.nonBlankStringOrNull("mime") ?: "application/octet-stream",
                    fileName = json.nonBlankStringOrNull("fileName"),
                    sizeBytes = bytes.size,
                    cached = true,
                )
                SignalApiResult.Ok(SignalAttachmentPayload(attachment, bytes))
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun setFrontChat(chatId: String): SignalApiResult<Unit> {
        val body = JsonWriter.obj { put("chat", chatId) }
        return when (val res = agent.post("$ROOT/front", body)) {
            is AgentHttpResult.Success -> SignalApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getPendingProposal(): SignalApiResult<SignalSendProposal?> =
        when (val res = agent.get("$ROOT/proposals")) {
            is AgentHttpResult.Success -> {
                val pending = res.json?.objectOrNull("pending")?.let(::parseProposal)
                SignalApiResult.Ok(pending)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }

    suspend fun approveProposal(id: Long, revision: Int): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            put("id", id)
            put("revision", revision)
        }
        return when (val res = agent.post("$ROOT/proposals/approve", body)) {
            is AgentHttpResult.Success -> SignalApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun declineProposal(id: Long): SignalApiResult<Unit> {
        val body = JsonWriter.obj { put("id", id) }
        return when (val res = agent.post("$ROOT/proposals/decline", body)) {
            is AgentHttpResult.Success -> SignalApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun requestReplyDraft(
        chat: SignalChat,
        messages: List<SignalMessage>,
    ): ReplyDraftResult {
        val turns = messages.map { msg ->
            ReplyDraftTurn(
                direction = if (msg.isOutbound) "out" else "in",
                dateEpochMs = msg.timestamp,
                body = msg.text,
            )
        }
        return agent.requestReplyDraft(
            participant = chat.title,
            messages = turns,
            truncated = messages.size > 20,
        )
    }

    companion object {
        const val ROOT = "/api/signal/account"
        const val DEFAULT_DEVICE_NAME = "Alpha Phone"
        const val LINK_START_TIMEOUT_MS = 20_000L
        const val MEDIA_TIMEOUT_MS = 30_000L

        internal fun parseStatus(json: JsonObject): SignalStatus {
            val state = SignalConnectionState.fromWire(json.stringOrNull("state"))
            return SignalStatus(
                state = state,
                connected = json.boolOrNull("connected") ?: (state == SignalConnectionState.CONNECTED),
                linking = json.boolOrNull("linking") ?: (state == SignalConnectionState.LINKING),
                aci = json.nonBlankStringOrNull("aci"),
                pni = json.nonBlankStringOrNull("pni"),
                number = json.nonBlankStringOrNull("number"),
                deviceId = json.intOrNull("deviceId"),
                deviceName = json.nonBlankStringOrNull("deviceName"),
                provisioningUri = json.nonBlankStringOrNull("provisioningUri"),
                chatCount = (json.intOrNull("chatCount") ?: 0).coerceAtLeast(0),
                unreadCount = (json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
                websocketConnected = json.boolOrNull("websocketConnected") ?: false,
                lastSyncAt = json.longOrNull("lastSyncAt"),
                error = json.nonBlankStringOrNull("error"),
                backend = json.nonBlankStringOrNull("backend"),
            )
        }

        internal fun parseChat(json: JsonObject): SignalChat? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val title = json.nonBlankStringOrNull("title") ?: id
            return SignalChat(
                id = id,
                type = json.nonBlankStringOrNull("type") ?: "direct",
                title = title,
                number = json.nonBlankStringOrNull("number"),
                aci = json.nonBlankStringOrNull("aci"),
                lastMessage = json.nonBlankStringOrNull("lastMessage"),
                lastMessageAt = json.longOrNull("lastMessageAt"),
                unreadCount = (json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
            )
        }

        internal fun parseAttachment(json: JsonObject): SignalAttachment? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val contentType = json.nonBlankStringOrNull("contentType") ?: "application/octet-stream"
            return SignalAttachment(
                id = id,
                contentType = contentType,
                fileName = json.nonBlankStringOrNull("fileName"),
                sizeBytes = (json.intOrNull("size") ?: 0).coerceAtLeast(0),
                width = (json.intOrNull("width") ?: 0).coerceAtLeast(0),
                height = (json.intOrNull("height") ?: 0).coerceAtLeast(0),
                caption = json.nonBlankStringOrNull("caption"),
                cdnNumber = (json.intOrNull("cdnNumber") ?: 0).coerceAtLeast(0),
                cached = json.boolOrNull("cached") ?: false,
            )
        }

        internal fun parseMessage(json: JsonObject): SignalMessage? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val chatId = json.nonBlankStringOrNull("chatId") ?: return null
            val senderId = json.stringOrNull("senderId").orEmpty()
            val text = json.stringOrNull("text").orEmpty()
            val attachments = json.arrayOrNull("attachments")?.objects()?.mapNotNull(::parseAttachment).orEmpty()
            return SignalMessage(
                id = id,
                chatId = chatId,
                senderId = senderId,
                senderName = json.nonBlankStringOrNull("senderName") ?: senderId.ifBlank { "Contact" },
                direction = json.nonBlankStringOrNull("direction") ?: "inbound",
                text = text,
                timestamp = json.longOrNull("timestamp") ?: 0L,
                read = json.boolOrNull("read") ?: false,
                attachments = attachments,
            )
        }

        internal fun parseSearchResult(json: JsonObject): SignalSearchResult? {
            val chatId = json.nonBlankStringOrNull("chatId") ?: return null
            val messageId = json.nonBlankStringOrNull("messageId") ?: return null
            val senderId = json.stringOrNull("senderId").orEmpty()
            return SignalSearchResult(
                chatId = chatId,
                chatTitle = json.nonBlankStringOrNull("chatTitle") ?: chatId,
                messageId = messageId,
                senderId = senderId,
                senderName = json.nonBlankStringOrNull("senderName") ?: senderId.ifBlank { "Contact" },
                text = json.stringOrNull("text").orEmpty(),
                timestamp = json.longOrNull("timestamp") ?: 0L,
            )
        }

        internal fun parseProposal(json: JsonObject): SignalSendProposal? {
            val id = json.longOrNull("id") ?: return null
            val revision = json.intOrNull("revision") ?: return null
            val chatId = json.nonBlankStringOrNull("chatId") ?: return null
            val text = json.nonBlankStringOrNull("text") ?: return null
            return SignalSendProposal(
                id = id,
                revision = revision,
                chatId = chatId,
                chatTitle = json.nonBlankStringOrNull("chatTitle") ?: chatId,
                text = text,
                createdAt = json.longOrNull("createdAt") ?: 0L,
            )
        }
    }
}
