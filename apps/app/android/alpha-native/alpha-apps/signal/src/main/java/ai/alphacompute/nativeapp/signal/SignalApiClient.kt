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
import java.util.UUID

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
                val uri = json.nonBlankStringOrNull("qrUri")
                    ?: json.nonBlankStringOrNull("provisioningUri")
                    ?: return SignalApiResult.Error("Signal provisioning URI missing from response.")
                val uuid = json.nonBlankStringOrNull("provisioningUuid")
                    ?: extractProvisioningUuid(uri)
                val profile = json.objectOrNull("profile")
                val auth = json.objectOrNull("auth")
                val resolvedName = profile?.nonBlankStringOrNull("deviceName")
                    ?: json.nonBlankStringOrNull("deviceName")
                    ?: cleanName
                val expiresAt = auth?.longOrNull("qrExpiresAt")?.takeIf { it > 0L }
                    ?: json.longOrNull("expiresAt")
                    ?: 0L
                SignalApiResult.Ok(SignalLinkStart(uuid, uri, resolvedName, expiresAt))
            }
            is AgentHttpResult.HttpError -> {
                if (res.status == 404) SignalApiResult.NotOffered
                else SignalApiResult.Error(res.message, res.code)
            }
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun confirmLink(deviceName: String = DEFAULT_DEVICE_NAME): SignalApiResult<SignalStatus> {
        val cleanName = deviceName.trim().ifEmpty { DEFAULT_DEVICE_NAME }
        val body = JsonWriter.obj { put("deviceName", cleanName) }
        return when (val res = agent.post("$ROOT/link/confirm", body, timeoutMs = LINK_START_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal link confirmation response.")
                SignalApiResult.Ok(parseStatus(json))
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
                val totalUnread = json.intOrNull("unread")
                    ?: json.intOrNull("totalUnread")
                    ?: chats.sumOf { it.unreadCount }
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
                val pageChat = json.nonBlankStringOrNull("chat") ?: json.nonBlankStringOrNull("chatId")
                if (pageChat != null && pageChat != chatId) {
                    return SignalApiResult.Error("The history belongs to a different Signal conversation.")
                }
                val rows = json.arrayOrNull("messages")?.items
                    ?: return SignalApiResult.Error("Malformed Signal history response.")
                val messages = rows.map { row ->
                    val message = (row as? JsonObject)?.let { parseMessage(it, fallbackChatId = pageChat) }
                    if (message == null || message.chatId != chatId) {
                        return SignalApiResult.Error("Could not verify the Signal conversation for this message.")
                    }
                    message
                }.sortedWith(compareBy<SignalMessage> { it.timestamp }.thenBy { it.id })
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
                val results = parseSearchPage(json)
                SignalApiResult.Ok(results)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    private fun checkText(text: String): SignalApiResult.Error? = when {
        text.isBlank() -> SignalApiResult.Error("Add text before sending a Signal message.")
        text.length > 4_096 -> SignalApiResult.Error("Signal messages can contain at most 4,096 characters.")
        else -> null
    }

    private fun sendReceipt(json: JsonObject?, chatId: String): SignalApiResult<SignalMessage> {
        val outcome = json?.stringOrNull("outcome")
        val sent = json?.boolOrNull("sent")
        if (outcome == "not-delivered" || sent == false) {
            return SignalApiResult.Error(json?.nonBlankStringOrNull("reason") ?: "Signal could not deliver the message.")
        }
        val confirmed = outcome == "delivered" || (outcome == null && sent == true)
        val message = json?.objectOrNull("message")?.let { parseMessage(it) }
        if (!confirmed || message == null || !message.isOutbound || message.chatId != chatId) {
            return SignalApiResult.Error("Signal did not confirm delivery. Check the conversation before retrying.")
        }
        return SignalApiResult.Ok(message)
    }

    suspend fun sendMessage(chatId: String, text: String): SignalApiResult<SignalMessage> {
        checkText(text)?.let { return it }
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("text", text)
        }
        return when (val res = agent.post("$ROOT/send", body)) {
            is AgentHttpResult.Success -> sendReceipt(res.json, chatId)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun replyMessage(
        chatId: String,
        replyToId: Long,
        text: String,
        idempotencyKey: String = "native-sig-reply-${UUID.randomUUID()}",
    ): SignalApiResult<SignalMessage> {
        checkText(text)?.let { return it }
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("replyTo", replyToId)
            put("text", text)
            put("key", idempotencyKey)
        }
        return when (val res = agent.post("$ROOT/reply", body)) {
            is AgentHttpResult.Success -> sendReceipt(res.json, chatId)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun reactToMessage(
        chatId: String,
        messageId: Long,
        emoji: String,
    ): SignalApiResult<SignalMessage?> {
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("message", messageId)
            put("emoji", emoji)
        }
        return when (val res = agent.post("$ROOT/react", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal reaction response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not update Signal reaction."
                    return SignalApiResult.Error(reason)
                }
                if (outcome != "delivered") {
                    return SignalApiResult.Error("Signal did not confirm updating this reaction.")
                }
                val message = json.objectOrNull("message")?.let { parseMessage(it) }
                if (message != null && (message.chatId != chatId || message.numericId != messageId)) {
                    return SignalApiResult.Error("The Signal receipt does not match this message.")
                }
                SignalApiResult.Ok(message)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun editMessage(
        chatId: String,
        messageId: Long,
        text: String,
    ): SignalApiResult<SignalMessage?> {
        checkText(text)?.let { return it }
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("message", messageId)
            put("text", text)
        }
        return when (val res = agent.post("$ROOT/edit", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal edit response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not edit Signal message."
                    return SignalApiResult.Error(reason)
                }
                if (outcome != "delivered") {
                    return SignalApiResult.Error("Signal did not confirm editing this message.")
                }
                val message = json.objectOrNull("message")?.let { parseMessage(it) }
                if (message != null && (message.chatId != chatId || message.numericId != messageId)) {
                    return SignalApiResult.Error("The Signal receipt does not match this message.")
                }
                SignalApiResult.Ok(message)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun deleteMessage(
        chatId: String,
        messageId: Long,
        forEveryone: Boolean,
    ): SignalApiResult<SignalMessage?> {
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("message", messageId)
            put("forEveryone", forEveryone)
        }
        return when (val res = agent.post("$ROOT/delete", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal delete response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not delete Signal message."
                    return SignalApiResult.Error(reason)
                }
                if (outcome != "delivered") {
                    return SignalApiResult.Error("Signal did not confirm deleting this message.")
                }
                val message = json.objectOrNull("message")?.let { parseMessage(it) }
                if (message != null && (message.chatId != chatId || message.numericId != messageId)) {
                    return SignalApiResult.Error("The Signal receipt does not match this message.")
                }
                SignalApiResult.Ok(message)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun markRead(chatId: String, upTo: Long): SignalApiResult<Int> {
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("upTo", upTo)
        }
        return when (val res = agent.post("$ROOT/read", body)) {
            is AgentHttpResult.Success -> {
                val unread = (res.json?.intOrNull("unread") ?: 0).coerceAtLeast(0)
                SignalApiResult.Ok(unread)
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
        checkText(text)?.let { return it }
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
            is AgentHttpResult.Success -> sendReceipt(res.json, chatId)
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
                val metaObj = json.objectOrNull("attachment")
                val id = json.nonBlankStringOrNull("id")
                    ?: metaObj?.nonBlankStringOrNull("id")
                    ?: return SignalApiResult.Error("Signal attachment response missing its id.")
                if (id != attachmentId.trim()) return SignalApiResult.Error("Signal returned a different attachment.")
                val dataBase64 = json.nonBlankStringOrNull("base64")
                    ?: json.nonBlankStringOrNull("dataBase64")
                    ?: return SignalApiResult.Error("Signal attachment response missing attachment bytes.")
                val limit = SignalStore.MAX_MESSAGE_ATTACHMENT_BYTES
                if (dataBase64.length > (limit + 2) / 3 * 4) {
                    return SignalApiResult.Error("Signal attachment exceeds 4 MiB.")
                }
                val bytes = runCatching { Base64.getDecoder().decode(dataBase64) }.getOrNull()
                    ?.takeIf { it.size in 1..limit }
                    ?: return SignalApiResult.Error("Signal attachment response contained invalid Base64.")
                val attachment = SignalAttachment(
                    id = id,
                    contentType = json.nonBlankStringOrNull("mime")
                        ?: metaObj?.nonBlankStringOrNull("mime")
                        ?: metaObj?.nonBlankStringOrNull("contentType")
                        ?: "application/octet-stream",
                    fileName = json.nonBlankStringOrNull("fileName")
                        ?: metaObj?.nonBlankStringOrNull("fileName"),
                    sizeBytes = bytes.size,
                    width = (metaObj?.intOrNull("width") ?: 0).coerceAtLeast(0),
                    height = (metaObj?.intOrNull("height") ?: 0).coerceAtLeast(0),
                    caption = metaObj?.nonBlankStringOrNull("caption"),
                    cdnNumber = (metaObj?.intOrNull("cdnNumber") ?: 0).coerceAtLeast(0),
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

    suspend fun decideProposal(id: Long, revision: Int, approve: Boolean): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            put("id", id)
            if (approve) put("revision", revision)
        }
        val action = if (approve) "approve" else "decline"
        return when (val res = agent.post("$ROOT/proposals/$action", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val expected = if (approve) "Delivered" else "NotDelivered"
                if (json?.longOrNull("id") == id && json.stringOrNull("told") == expected) {
                    SignalApiResult.Ok(Unit)
                } else {
                    SignalApiResult.Error("Signal did not confirm this decision. Check the conversation before retrying.")
                }
            }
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

        internal fun extractProvisioningUuid(uri: String): String {
            val query = uri.substringAfter('?', "")
            if (query.isEmpty()) return ""
            for (pair in query.split('&')) {
                val key = pair.substringBefore('=')
                if (key == "uuid") {
                    return UrlQueryCodec.decodeComponent(pair.substringAfter('=', "")).trim()
                }
            }
            return ""
        }

        private fun formatTroubleMessage(trouble: String?): String? = when (trouble?.trim()) {
            null, "", "Fine" -> null
            "QrExpired" -> "QR code expired. Generate a new code to link."
            "InvalidLinkUri" -> "Linking URI is not valid. Generate a new code."
            "SessionRevoked" -> "Signal session was revoked. Link this device again."
            "FloodWait" -> "Signal rate limit active. Try again shortly."
            "Unreachable" -> "Signal service is currently unreachable."
            "StoreFailed" -> "Could not save Signal session on device."
            "PinMismatch" -> "That Signal PIN did not match."
            "PinLocked" -> "Signal PIN recovery is locked after too many attempts."
            "BackupCorrupt" -> "Could not decrypt Signal backup with that passphrase."
            "TransferSasMismatch" -> "Verification codes did not match. Transfer canceled."
            else -> "Signal link issue: ${trouble.trim()}"
        }

        internal fun parseStatus(json: JsonObject): SignalStatus {
            val auth = json.objectOrNull("auth")
            if (auth != null) {
                val stage = auth.nonBlankStringOrNull("stage")
                val trouble = auth.nonBlankStringOrNull("trouble")
                val profile = json.objectOrNull("profile")
                val qrUri = json.nonBlankStringOrNull("qrUri")
                    ?: json.nonBlankStringOrNull("provisioningUri")
                val state = when (stage) {
                    "Authenticated" -> SignalConnectionState.CONNECTED
                    "LinkSecondaryQr", "LinkSecondaryNaming" -> SignalConnectionState.LINKING
                    else -> when {
                        !qrUri.isNullOrBlank() -> SignalConnectionState.LINKING
                        trouble != null && trouble != "Fine" -> SignalConnectionState.ERROR
                        else -> SignalConnectionState.DISCONNECTED
                    }
                }
                val connected = state == SignalConnectionState.CONNECTED
                val linking = state == SignalConnectionState.LINKING
                val deviceId = profile?.intOrNull("deviceId")?.takeIf { it > 0 }
                    ?: auth.intOrNull("deviceId")?.takeIf { it > 0 }
                    ?: json.intOrNull("deviceId")?.takeIf { it > 0 }
                val serverNowMs = json.longOrNull("now") ?: json.longOrNull("lastSyncAt") ?: 0L
                val qrExpiresAt = auth.longOrNull("qrExpiresAt") ?: json.longOrNull("expiresAt") ?: 0L
                return SignalStatus(
                    state = state,
                    connected = connected,
                    linking = linking,
                    aci = profile?.nonBlankStringOrNull("aci") ?: json.nonBlankStringOrNull("aci"),
                    pni = profile?.nonBlankStringOrNull("pni") ?: json.nonBlankStringOrNull("pni"),
                    number = profile?.nonBlankStringOrNull("phone") ?: json.nonBlankStringOrNull("number"),
                    deviceId = deviceId,
                    deviceName = profile?.nonBlankStringOrNull("deviceName")
                        ?: profile?.nonBlankStringOrNull("displayName")
                        ?: json.nonBlankStringOrNull("deviceName"),
                    provisioningUri = qrUri,
                    chatCount = (json.intOrNull("chatCount") ?: 0).coerceAtLeast(0),
                    unreadCount = (json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
                    websocketConnected = json.boolOrNull("websocketConnected") ?: connected,
                    lastSyncAt = json.longOrNull("lastSyncAt") ?: json.longOrNull("now"),
                    error = json.nonBlankStringOrNull("error") ?: formatTroubleMessage(trouble),
                    backend = json.nonBlankStringOrNull("backend") ?: auth.nonBlankStringOrNull("mode"),
                    authStage = stage,
                    configured = json.boolOrNull("configured") ?: true,
                    qrExpiresAt = qrExpiresAt,
                    serverNowMs = serverNowMs,
                    troubleCode = trouble,
                )
            }
            val state = SignalConnectionState.fromWire(json.stringOrNull("state"))
            val lastSyncAt = json.longOrNull("lastSyncAt")
            return SignalStatus(
                state = state,
                connected = json.boolOrNull("connected") ?: (state == SignalConnectionState.CONNECTED),
                linking = json.boolOrNull("linking") ?: (state == SignalConnectionState.LINKING),
                aci = json.nonBlankStringOrNull("aci"),
                pni = json.nonBlankStringOrNull("pni"),
                number = json.nonBlankStringOrNull("number"),
                deviceId = json.intOrNull("deviceId"),
                deviceName = json.nonBlankStringOrNull("deviceName"),
                provisioningUri = json.nonBlankStringOrNull("qrUri")
                    ?: json.nonBlankStringOrNull("provisioningUri"),
                chatCount = (json.intOrNull("chatCount") ?: 0).coerceAtLeast(0),
                unreadCount = (json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
                websocketConnected = json.boolOrNull("websocketConnected") ?: false,
                lastSyncAt = lastSyncAt,
                error = json.nonBlankStringOrNull("error"),
                backend = json.nonBlankStringOrNull("backend"),
                configured = json.boolOrNull("configured") ?: true,
                qrExpiresAt = json.longOrNull("expiresAt") ?: 0L,
                serverNowMs = json.longOrNull("now") ?: lastSyncAt ?: 0L,
            )
        }

        internal fun parseChat(json: JsonObject): SignalChat? {
            val id = json.nonBlankStringOrNull("chat")
                ?: json.nonBlankStringOrNull("id")
                ?: return null
            val title = json.nonBlankStringOrNull("title") ?: id
            val rawKind = json.nonBlankStringOrNull("kind")
                ?: json.nonBlankStringOrNull("type")
                ?: "direct"
            val normalizedType = when {
                rawKind.equals("GroupV2", ignoreCase = true) || rawKind.equals("group", ignoreCase = true) -> "group"
                rawKind.equals("NoteToSelf", ignoreCase = true) -> "note-to-self"
                else -> "direct"
            }
            val lastMessageObj = json.objectOrNull("lastMessage")
            val parsedLastMsg = lastMessageObj?.let { parseMessage(it, fallbackChatId = id) }
            val lastMessage = if (lastMessageObj != null) {
                parsedLastMsg?.previewLabel?.takeIf { it.isNotBlank() }
                    ?: lastMessageObj.nonBlankStringOrNull("text")
            } else {
                json.nonBlankStringOrNull("lastMessage")
            }
            val lastMessageAt = lastMessageObj?.longOrNull("timestamp")?.takeIf { it > 0L }
                ?: json.longOrNull("lastMessageAt")
            return SignalChat(
                id = id,
                type = normalizedType,
                title = title,
                number = json.nonBlankStringOrNull("phone") ?: json.nonBlankStringOrNull("number"),
                aci = json.nonBlankStringOrNull("aci"),
                lastMessage = lastMessage,
                lastMessageAt = lastMessageAt,
                unreadCount = (json.intOrNull("unread") ?: json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
            )
        }

        internal fun parseAttachment(json: JsonObject): SignalAttachment? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val contentType = json.nonBlankStringOrNull("mime")
                ?: json.nonBlankStringOrNull("contentType")
                ?: "application/octet-stream"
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

        internal fun parseMessage(json: JsonObject, fallbackChatId: String? = null): SignalMessage? {
            val id = json.nonBlankStringOrNull("id")
                ?: json.longOrNull("id")?.toString()
                ?: return null
            val chatId = json.nonBlankStringOrNull("chat")
                ?: json.nonBlankStringOrNull("chatId")
                ?: fallbackChatId
                ?: return null
            val senderId = json.stringOrNull("senderId").orEmpty()
            val text = json.stringOrNull("text").orEmpty()
            val attachments = json.arrayOrNull("attachments")?.objects()?.mapNotNull(::parseAttachment).orEmpty()
            val direction = json.boolOrNull("out")?.let { if (it) "outbound" else "inbound" }
                ?: json.nonBlankStringOrNull("direction")
                ?: "inbound"
            val read = json.boolOrNull("read")
                ?: json.nonBlankStringOrNull("receiptStatus")?.equals("read", ignoreCase = true)
                ?: false
            val replyTo = json.longOrNull("replyTo")?.takeIf { it > 0L }?.toString()
                ?: json.nonBlankStringOrNull("replyTo")
            val quote = json.objectOrNull("quote")?.let { q ->
                val qId = q.longOrNull("id")?.takeIf { it > 0L }?.toString()
                    ?: q.nonBlankStringOrNull("id")
                    ?: replyTo
                    ?: ""
                val qAuthor = q.nonBlankStringOrNull("author") ?: "Contact"
                val qText = q.stringOrNull("text").orEmpty()
                if (qId.isNotEmpty() || qText.isNotEmpty()) SignalQuote(id = qId, author = qAuthor, text = qText) else null
            }
            val reactions = json.arrayOrNull("reactions")?.objects()?.mapNotNull { item ->
                val emoji = item.nonBlankStringOrNull("emoji") ?: return@mapNotNull null
                SignalReaction(
                    emoji = emoji,
                    count = (item.intOrNull("count") ?: 1).coerceAtLeast(1),
                    chosen = item.boolOrNull("chosen") ?: false,
                )
            }.orEmpty()
            val edited = (json.intOrNull("editCount") ?: 0) > 0 ||
                (json.longOrNull("editedAt") ?: 0L) > 0L ||
                (json.boolOrNull("edited") == true)
            val deletedForEveryone = json.boolOrNull("deletedForEveryone") ?: false
            return SignalMessage(
                id = id,
                chatId = chatId,
                senderId = senderId,
                senderName = json.nonBlankStringOrNull("senderName") ?: senderId.ifBlank { "Contact" },
                direction = direction,
                text = text,
                timestamp = json.longOrNull("timestamp") ?: 0L,
                read = read,
                attachments = attachments,
                replyTo = replyTo,
                quote = quote,
                reactions = reactions,
                edited = edited,
                deletedForEveryone = deletedForEveryone,
            )
        }

        internal fun parseSearchPage(json: JsonObject): List<SignalSearchResult> {
            val pluginMessages = json.arrayOrNull("messages")
            if (pluginMessages != null) {
                val titlesByChat = json.arrayOrNull("chats")
                    ?.objects()
                    ?.mapNotNull(::parseChat)
                    ?.associate { it.id to it.title }
                    .orEmpty()
                return pluginMessages.objects().mapNotNull { obj ->
                    val msg = parseMessage(obj) ?: return@mapNotNull null
                    SignalSearchResult(
                        chatId = msg.chatId,
                        chatTitle = titlesByChat[msg.chatId] ?: msg.senderName.ifBlank { msg.chatId },
                        messageId = msg.id,
                        senderId = msg.senderId,
                        senderName = msg.senderName,
                        text = msg.text,
                        timestamp = msg.timestamp,
                    )
                }
            }
            return json.arrayOrNull("results")?.objects()?.mapNotNull(::parseSearchResult).orEmpty()
        }

        internal fun parseSearchResult(json: JsonObject): SignalSearchResult? {
            val chatId = json.nonBlankStringOrNull("chatId")
                ?: json.nonBlankStringOrNull("chat")
                ?: return null
            val messageId = json.nonBlankStringOrNull("messageId")
                ?: json.nonBlankStringOrNull("id")
                ?: json.longOrNull("id")?.toString()
                ?: return null
            val senderId = json.stringOrNull("senderId").orEmpty()
            return SignalSearchResult(
                chatId = chatId,
                chatTitle = json.nonBlankStringOrNull("chatTitle")
                    ?: json.nonBlankStringOrNull("title")
                    ?: chatId,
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
            if (id <= 0L || revision <= 0) return null
            val chatId = json.nonBlankStringOrNull("chat")
                ?: json.nonBlankStringOrNull("chatId")
                ?: return null
            val chatTitle = json.nonBlankStringOrNull("title")
                ?: json.nonBlankStringOrNull("chatTitle")
                ?: chatId
            val opKind = json.nonBlankStringOrNull("opKind") ?: "SendMessage"
            if (opKind !in PROPOSAL_OPS) return null
            val rawText = json.stringOrNull("text")?.trim().orEmpty()
            val targetMsg = json.longOrNull("targetMsg") ?: 0L
            val resolvedText = if (rawText.isNotEmpty()) {
                rawText
            } else if (opKind in TEXT_REQUIRED_PROPOSAL_OPS) {
                return null
            } else {
                describeNonTextProposal(opKind, chatTitle, targetMsg)
            }
            return SignalSendProposal(
                id = id,
                revision = revision,
                chatId = chatId,
                chatTitle = chatTitle,
                text = resolvedText,
                createdAt = json.longOrNull("createdAt") ?: 0L,
                opKind = opKind,
            )
        }

        private val TEXT_REQUIRED_PROPOSAL_OPS = setOf(
            "SendText", "ReplyText", "EditMsg", "SendMessage", "ReplyMessage", "EditMessage",
        )
        private val PROPOSAL_OPS = TEXT_REQUIRED_PROPOSAL_OPS + setOf(
            "React", "DeleteMsg", "SetTimer", "ManageChat", "ManageGroup", "VerifySafety",
            "LinkCompanion", "UnlinkDevice", "ChangePolicy", "ReactMessage", "DeleteMessage",
            "VerifySafetyNumber", "ManageDevices",
        )

        private fun describeNonTextProposal(opKind: String, chatTitle: String, targetMsg: Long): String {
            val msgSuffix = if (targetMsg > 0L) " #$targetMsg" else ""
            return when (opKind) {
                "React", "ReactMessage" -> "React to message$msgSuffix in $chatTitle"
                "DeleteMsg", "DeleteMessage" -> "Delete message$msgSuffix in $chatTitle"
                "ManageChat" -> "Update chat settings for $chatTitle"
                "ManageGroup" -> "Update group settings for $chatTitle"
                "VerifySafety", "VerifySafetyNumber" -> "Verify safety number for $chatTitle"
                "LinkCompanion", "UnlinkDevice", "ManageDevices" -> "Manage linked Signal devices"
                else -> "Signal $opKind for $chatTitle"
            }
        }
    }
}
