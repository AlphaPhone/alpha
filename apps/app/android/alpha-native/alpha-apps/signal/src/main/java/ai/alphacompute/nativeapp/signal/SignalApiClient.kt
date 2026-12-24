package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.AgentHttpResult
import ai.alphacompute.nativeapp.chatkit.JsonNumber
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
    data class Error(val message: String, val code: String = "", val httpStatus: Int? = null) : SignalApiResult<Nothing>
    data class Unreachable(val message: String) : SignalApiResult<Nothing>
}

data class SignalChatsResponse(
    val chats: List<SignalChat>,
    val totalUnread: Int,
    val requestCount: Int = 0,
    val nextCursor: String = "",
)

data class SignalHistoryResponse(
    val messages: List<SignalMessage>,
    val nextCursor: String = "",
    val unread: Int = 0,
)

class SignalApiClient(
    private val agent: ResidentAgentClient,
) {
    suspend fun getStatus(): SignalApiResult<SignalStatus> =
        readStatus(agent.get("$ROOT/status"))

    private fun readStatus(res: AgentHttpResult): SignalApiResult<SignalStatus> {
        return when (res) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal status response.")
                val status = parseStatus(json)
                if (status.parsedStage == null && json.stringOrNull("state").isNullOrBlank()) {
                    return SignalApiResult.Error("Signal did not return an account status.")
                }
                SignalApiResult.Ok(status)
            }
            is AgentHttpResult.HttpError -> {
                if (res.status == 404) SignalApiResult.NotOffered
                else SignalApiResult.Error(res.message, res.code)
            }
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    // ---- Onboarding: Register, Link, Migrate ----

    suspend fun registerStart(phone: String, transport: String = "Sms"): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj {
            put("phone", phone.trim())
            put("transport", transport)
        }
        return postStatus("$ROOT/register/start", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun resendCode(transport: String): SignalApiResult<SignalStatus> =
        postStatus("$ROOT/register/resend", JsonWriter.obj { put("transport", transport) }, LINK_START_TIMEOUT_MS)

    suspend fun cancelOnboarding(): SignalApiResult<SignalStatus> =
        postStatus("$ROOT/onboarding/cancel", "{}", LINK_START_TIMEOUT_MS)

    suspend fun registerCaptcha(token: String): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj { put("token", token.trim()) }
        return postStatus("$ROOT/register/captcha", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun registerVerify(code: String): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj { put("code", code.trim()) }
        return postStatus("$ROOT/register/verify", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun registerProfilePin(displayName: String, pin: String, regLock: Boolean = false): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj {
            put("displayName", displayName.trim())
            put("pin", pin.trim())
            put("regLock", regLock)
        }
        return postStatus("$ROOT/register/profile-pin", body, LINK_START_TIMEOUT_MS)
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
                val json = res.json ?: return SignalApiResult.Error("Malformed Signal QR response.")
                val uri = json.nonBlankStringOrNull("qrUri")
                    ?: json.nonBlankStringOrNull("provisioningUri")
                    ?: return SignalApiResult.Error("Signal link QR code missing from response.")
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
        return postStatus("$ROOT/link/confirm", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun migrateStart(method: String, phone: String? = null): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj {
            put("method", method)
            phone?.trim()?.takeIf { it.isNotEmpty() }?.let { put("phone", it) }
        }
        return postStatus("$ROOT/migrate/start", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun migrateVerifyPin(pin: String): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj {
            put("method", "Svr2PinRecovery")
            put("pin", pin.trim())
        }
        return postStatus("$ROOT/migrate/verify", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun migrateConfirmSas(matched: Boolean): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj {
            put("method", "DirectDeviceTransfer")
            put("matched", matched)
        }
        return postStatus("$ROOT/migrate/verify", body, LINK_START_TIMEOUT_MS)
    }

    suspend fun migrateImportBackup(
        passphrase: String,
        backupPayload: String,
        backupMac: String = "",
    ): SignalApiResult<SignalStatus> {
        val body = JsonWriter.obj {
            put("method", "EncryptedBackupImport")
            put("passphrase", passphrase.trim())
            put("backupPayload", backupPayload)
            if (backupMac.isNotBlank()) put("backupMac", backupMac.trim())
        }
        return postStatus("$ROOT/migrate/verify", body, MEDIA_TIMEOUT_MS)
    }

    suspend fun requestSync(): SignalApiResult<Unit> =
        when (val res = agent.post("$ROOT/sync", "{}", timeoutMs = MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val receipt = res.json
                val requested = receipt?.boolOrNull("requested")
                when {
                    receipt?.boolOrNull("ok") != true -> SignalApiResult.Error("Signal did not confirm the sync request.")
                    requested == true -> SignalApiResult.Ok(Unit)
                    requested == false && receipt.stringOrNull("reason") == "primary_device" -> SignalApiResult.NotOffered
                    else -> SignalApiResult.Error("Signal did not confirm the sync request.")
                }
            }
            is AgentHttpResult.HttpError -> {
                if (res.status == 404 || res.status == 405 || res.status == 501) {
                    SignalApiResult.NotOffered
                } else {
                    SignalApiResult.Error(res.message, res.code, res.status)
                }
            }
            is AgentHttpResult.Unreachable -> {
                if (res.reason.contains("Route not permitted", ignoreCase = true) ||
                    res.reason.contains("route_refused", ignoreCase = true)
                ) {
                    SignalApiResult.NotOffered
                } else {
                    SignalApiResult.Unreachable(res.reason)
                }
            }
        }

    suspend fun signOut(): SignalApiResult<SignalStatus?> {
        return when (val res = agent.post("$ROOT/sign-out", "{}")) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val stage = json?.objectOrNull("auth")?.stringOrNull("stage")
                val knownStage = stage == "SignedOut" || stage == "ModeChoice"
                if (json == null || (!knownStage && json.stringOrNull("state") != "disconnected")) {
                    return SignalApiResult.Error("Signal did not confirm unlinking this device.")
                }
                val status = parseStatus(json)
                if (status.isLinked) return SignalApiResult.Error("This device is still linked.")
                SignalApiResult.Ok(status)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    private suspend fun postStatus(
        path: String,
        body: String,
        timeoutMs: Long,
    ): SignalApiResult<SignalStatus> =
        readStatus(agent.post(path, body, timeoutMs = timeoutMs))

    // ---- Chats & Management ----

    suspend fun listChats(
        query: String = "",
        filter: SignalChatFilter = SignalChatFilter.ALL,
        cursor: String = "",
        limit: Int = 50,
    ): SignalApiResult<SignalChatsResponse> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/chats",
            listOf(
                "query" to query.trim().takeIf { it.isNotEmpty() },
                "filter" to filter.wireValue.takeIf { filter != SignalChatFilter.ALL },
                "cursor" to cursor.trim().takeIf { it.isNotEmpty() },
                "limit" to limit.toString(),
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val invalid = SignalApiResult.Error("Could not load Signal chats. Try again.")
                val json = res.json ?: return invalid
                if ("ok" in json.fields && json.boolOrNull("ok") != true) return invalid
                val rows = json.arrayOrNull("chats") ?: return invalid
                var imageBudget = 192 * 1024
                val chats = rows.items.map { row ->
                    val item = row as? JsonObject ?: return invalid
                    val chat = parseChat(item)?.copy(
                        nativeUniqueDirectName = item.boolOrNull("nativeUniqueDirectName") == true,
                    ) ?: return invalid
                    val picture = SignalThumbnail.fromList(item.stringOrNull("nativeContactThumbnail"))
                    if (picture != null && picture.encoded.length <= imageBudget) {
                        imageBudget -= picture.encoded.length
                        chat.copy(thumbnail = picture)
                    } else chat
                }
                if (chats.distinctBy { it.id }.size != chats.size) return invalid
                val totalUnread = json.intOrNull("unread")
                    ?: json.intOrNull("totalUnread")
                    ?: chats.sumOf { it.unreadCount }
                val requestCount = (json.intOrNull("requests") ?: chats.count { it.isPendingRequest }).coerceAtLeast(0)
                val nextCursor = json.stringOrNull("cursor").orEmpty()
                SignalApiResult.Ok(SignalChatsResponse(chats, totalUnread, requestCount, nextCursor))
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun createChat(recipient: String, title: String? = null): SignalApiResult<SignalChat> {
        val body = JsonWriter.obj {
            put("recipient", recipient.trim())
            title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
        }
        return when (val res = agent.post("$ROOT/chats/new", body)) {
            is AgentHttpResult.Success -> {
                val chatObj = res.json?.objectOrNull("chat") ?: res.json
                val chat = chatObj?.let(::parseChat)
                    ?: return SignalApiResult.Error("Could not start chat.")
                SignalApiResult.Ok(chat)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun pinChat(chatId: String, pinned: Boolean): SignalApiResult<Unit> =
        postChange("$ROOT/chats/${pathId(chatId)}/pin", JsonWriter.obj { put("pinned", pinned) })

    suspend fun muteChat(chatId: String, muted: Boolean): SignalApiResult<Unit> =
        postChange("$ROOT/chats/${pathId(chatId)}/mute", JsonWriter.obj { put("muted", muted) })

    suspend fun archiveChat(chatId: String, archived: Boolean): SignalApiResult<Unit> =
        postChange("$ROOT/chats/${pathId(chatId)}/archive", JsonWriter.obj { put("archived", archived) })

    suspend fun respondRequest(chatId: String, decision: String): SignalApiResult<Unit> =
        postChange("$ROOT/chats/${pathId(chatId)}/request", JsonWriter.obj { put("decision", decision) })

    suspend fun setDisappearing(chatId: String, seconds: Int): SignalApiResult<Unit> =
        postChange("$ROOT/chats/${pathId(chatId)}/disappearing", JsonWriter.obj { put("seconds", seconds.coerceAtLeast(0)) })

    // ---- History, Search & Messaging ----

    suspend fun getHistory(chatId: String, cursor: String = "", limit: Int = 50): SignalApiResult<SignalHistoryResponse> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/history",
            listOf(
                "chat" to chatId,
                "cursor" to cursor.trim().takeIf { it.isNotEmpty() },
                "limit" to limit.toString(),
            ),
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
                SignalApiResult.Ok(
                    SignalHistoryResponse(
                        messages = messages,
                        nextCursor = json.stringOrNull("cursor").orEmpty(),
                        unread = (json.intOrNull("unread") ?: 0).coerceAtLeast(0),
                    ),
                )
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
                SignalApiResult.Ok(parseSearchPage(json))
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

    /** A chat started by number keeps the number as its id, while the receipt names the person's own chat. */
    private fun sendReceipt(json: JsonObject?, chatId: String): SignalApiResult<SignalMessage> {
        val outcome = json?.stringOrNull("outcome")
        val sent = json?.boolOrNull("sent")
        if (outcome == "not-delivered" || sent == false) {
            return SignalApiResult.Error(json?.nonBlankStringOrNull("reason") ?: "Signal could not deliver the message.")
        }
        val confirmed = outcome == "delivered" || (outcome == null && sent == true)
        val message = json?.objectOrNull("message")?.let { parseMessage(it) }
        val reached = message?.chatId == chatId || (chatId.startsWith("+") && message?.chatId?.startsWith("aci:") == true)
        if (!confirmed || message == null || !message.isOutbound || !reached) {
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
        return postMessage("$ROOT/send", body, chatId)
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
        return postMessage("$ROOT/reply", body, chatId)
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

    suspend fun markRead(
        chatId: String,
        upTo: Long,
        listed: SignalChat? = null,
        timestamp: Long? = listed?.lastMessageAt,
    ): SignalApiResult<Int> {
        if (upTo <= 0L || (listed != null && (listed.id != chatId || !listed.accepted || listed.listedMessageId != upTo))) {
            return SignalApiResult.Error("Missing Signal message.")
        }
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("upTo", upTo)
        }
        return when (val res = agent.post("$ROOT/read", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Missing read receipt.")
                val chat = json.nonBlankStringOrNull("chat") ?: json.nonBlankStringOrNull("chatId")
                val unread = (json.fields["unread"] as? JsonNumber)?.raw?.toIntOrNull()
                    ?: if (listed == null && json.boolOrNull("ok") == true) 0 else -1
                val through = (json.fields["readUpTo"] as? JsonNumber)?.raw?.toLongOrNull()
                val wrongTarget = "readUpTo" in json.fields &&
                    (through == null || through <= 0 || (through != upTo && through != timestamp))
                val incomplete = listed != null && (chat == null || through == null)
                if (wrongTarget || incomplete || unread < 0 || (chat != null && chat != chatId) || json.boolOrNull("ok") == false) {
                    return SignalApiResult.Error("Signal could not confirm this read receipt.")
                }
                SignalApiResult.Ok(unread)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code, res.status)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun sendTyping(chatId: String, typing: Boolean): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            put("chat", chatId)
            put("typing", typing)
        }
        return postUnit("$ROOT/typing", body)
    }

    suspend fun sendMediaMessage(
        chatId: String,
        text: String,
        attachments: List<PendingSignalAttachment>,
    ): SignalApiResult<SignalMessage> {
        checkText(text)?.let { return it }
        if (attachments.any { it.voiceNote && it.contentType != "audio/ogg" && it.contentType != "audio/aac" }) {
            return SignalApiResult.Error("A Signal voice message requires Ogg or AAC audio.")
        }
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
        return postMessage("$ROOT/send", body, chatId, timeoutMs = MEDIA_TIMEOUT_MS)
    }

    private suspend fun postMessage(
        path: String,
        body: String,
        chatId: String,
        timeoutMs: Long = 15_000L,
    ): SignalApiResult<SignalMessage> {
        return when (val res = agent.post(path, body, timeoutMs = timeoutMs)) {
            is AgentHttpResult.Success -> sendReceipt(res.json, chatId)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    private suspend fun uploadAttachment(item: PendingSignalAttachment): SignalApiResult<String> {
        val body = JsonWriter.obj {
            put("mime", item.contentType)
            put("base64", Base64.getEncoder().encodeToString(item.bytes))
            put("fileName", item.fileName.take(128))
            if (item.voiceNote) put("voiceNote", true)
        }
        return when (val res = agent.post("$ROOT/attachments", body, timeoutMs = MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> res.json?.nonBlankStringOrNull("id")?.let { SignalApiResult.Ok(it) }
                ?: SignalApiResult.Error("Attachment upload response missing id.")
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getAttachment(attachmentId: String): SignalApiResult<SignalAttachmentPayload> {
        val path = "$ROOT/attachments/${UrlQueryCodec.encodeComponent(attachmentId.trim())}"
        return when (val res = agent.get(path, timeoutMs = MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed attachment response.")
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
                    voiceNote = json.boolOrNull("voiceNote") ?: metaObj?.boolOrNull("voiceNote") ?: false,
                )
                SignalApiResult.Ok(SignalAttachmentPayload(attachment, bytes))
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    // ---- Groups, Safety Numbers, Devices & Policy ----

    suspend fun createGroup(
        title: String,
        members: List<String>,
        disappearingSeconds: Int = 0,
        adminOnly: Boolean = false,
    ): SignalApiResult<SignalChat> {
        val body = JsonWriter.obj {
            put("title", title.trim())
            putArray("members") { members.forEach { add(JsonString(it.trim())) } }
            if (disappearingSeconds > 0) put("disappearingSeconds", disappearingSeconds)
            if (adminOnly) put("adminOnly", true)
        }
        return when (val res = agent.post("$ROOT/groups", body)) {
            is AgentHttpResult.Success -> {
                val chatObj = res.json?.objectOrNull("chat") ?: res.json
                val chat = chatObj?.let(::parseChat)
                    ?: return SignalApiResult.Error("Could not create group.")
                SignalApiResult.Ok(chat)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun updateGroup(
        groupId: String,
        title: String? = null,
        adminOnly: Boolean? = null,
        promoteAdmin: String? = null,
        demoteAdmin: String? = null,
    ): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
            adminOnly?.let { put("adminOnly", it) }
            promoteAdmin?.trim()?.takeIf { it.isNotEmpty() }?.let { put("promoteAdmin", it) }
            demoteAdmin?.trim()?.takeIf { it.isNotEmpty() }?.let { put("demoteAdmin", it) }
        }
        return when (val res = agent.patch("$ROOT/groups/${pathId(groupId)}", body)) {
            is AgentHttpResult.Success -> SignalApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun addGroupMembers(groupId: String, members: List<String>): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            putArray("members") { members.forEach { add(JsonString(it.trim())) } }
        }
        return postUnit("$ROOT/groups/${pathId(groupId)}/members", body)
    }

    suspend fun removeGroupMember(groupId: String, aci: String): SignalApiResult<Unit> {
        val path = "$ROOT/groups/${pathId(groupId)}/members/${pathId(aci)}"
        return when (val res = agent.delete(path)) {
            is AgentHttpResult.Success -> SignalApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun leaveGroup(groupId: String): SignalApiResult<Unit> =
        postChange("$ROOT/groups/${pathId(groupId)}/leave", "{}")

    suspend fun getSafetyNumber(chatId: String): SignalApiResult<SignalSafetyNumber> {
        val path = "$ROOT/safety-number/${pathId(chatId)}"
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed safety number response.")
                val number = parseSafetyNumber(json, chatId)
                    ?: return SignalApiResult.Error("Signal did not return a valid safety number for this chat.")
                SignalApiResult.Ok(number)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun verifySafetyNumber(chatId: String): SignalApiResult<SignalSafetyNumber> {
        val path = "$ROOT/safety-number/${pathId(chatId)}/verify"
        return when (val res = agent.post(path, "{}")) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SignalApiResult.Error("Malformed safety verification response.")
                val number = parseSafetyNumber(json, chatId)
                    ?: return SignalApiResult.Error("Signal did not return a valid safety number for this chat.")
                SignalApiResult.Ok(number)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    suspend fun listDevices(): SignalApiResult<List<SignalLinkedDevice>> =
        when (val res = agent.get("$ROOT/devices")) {
            is AgentHttpResult.Success -> {
                val arr = res.json?.arrayOrNull("devices")?.objects().orEmpty()
                SignalApiResult.Ok(arr.mapNotNull(::parseLinkedDevice))
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }

    suspend fun linkCompanion(uri: String): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            put("uri", uri.trim())
            put("confirm", true)
        }
        return postUnit("$ROOT/devices/link-companion", body)
    }

    suspend fun unlinkDevice(deviceId: Int): SignalApiResult<Unit> {
        val body = JsonWriter.obj {
            put("deviceId", deviceId)
            put("confirm", true)
        }
        return postUnit("$ROOT/devices/unlink", body)
    }

    suspend fun getPolicy(): SignalApiResult<SignalAgentPolicy> =
        when (val res = agent.get("$ROOT/policy")) {
            is AgentHttpResult.Success -> {
                val parsed = res.json?.let(::parsePolicy)
                    ?: return SignalApiResult.Error("Malformed policy response.")
                SignalApiResult.Ok(parsed)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }

    suspend fun updatePolicy(policy: SignalAgentPolicy): SignalApiResult<SignalAgentPolicy> {
        val body = JsonWriter.obj {
            put("mode", policy.mode)
            putArray("autoChats") { policy.autoChats.forEach { add(JsonString(it)) } }
            put("allowAutoReact", policy.allowAutoReact)
            put("undoWindowMs", policy.undoWindowMs)
        }
        return when (val res = agent.patch("$ROOT/policy", body)) {
            is AgentHttpResult.Success -> {
                val parsed = res.json?.let(::parsePolicy)
                if (parsed == null || parsed != policy) return SignalApiResult.Error("Signal did not confirm this policy.")
                SignalApiResult.Ok(parsed)
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }
    }

    // ---- Front Chat, Proposals & Reply Draft ----

    suspend fun setFrontChat(chatId: String): SignalApiResult<Unit> =
        postUnit("$ROOT/front", JsonWriter.obj { put("chat", chatId) })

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
        if (!chat.canWrite || chat.containsCredentials || messages.any { it.chatId != chat.id } ||
            SignalStore.isSensitiveThread(chat.id, messages)
        ) return ReplyDraftResult.Failed("A reply draft is unavailable for this conversation.")
        val turns = messages.filterNot { it.isDeleted }.map { msg ->
            ReplyDraftTurn(
                direction = if (msg.isOutbound) "out" else "in",
                dateEpochMs = msg.timestamp,
                body = msg.text,
            )
        }
        return agent.requestReplyDraft(
            participant = signalPersonLabel(signalTitle(chat.id, chat.title)),
            messages = turns,
            truncated = messages.size > 20,
        )
    }

    private suspend fun postChange(path: String, body: String): SignalApiResult<Unit> =
        when (val result = agent.post(path, body)) {
            is AgentHttpResult.Success -> when (result.json?.stringOrNull("outcome")) {
                "delivered" -> SignalApiResult.Ok(Unit)
                "not-delivered" -> SignalApiResult.Error(
                    result.json?.nonBlankStringOrNull("reason") ?: "Signal could not apply this change.",
                )
                else -> SignalApiResult.Error("Signal did not confirm this change. Refresh before retrying.")
            }
            is AgentHttpResult.HttpError -> SignalApiResult.Error(result.message, result.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(result.reason)
        }

    private suspend fun postUnit(path: String, body: String): SignalApiResult<Unit> =
        when (val res = agent.post(path, body)) {
            is AgentHttpResult.Success -> SignalApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> SignalApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SignalApiResult.Unreachable(res.reason)
        }

    companion object {
        const val ROOT = "/api/signal/account"
        private val TRANSFER_CODE = Regex("[0-9]{3} ?[0-9]{3}")
        const val DEFAULT_DEVICE_NAME = "Alpha Phone"
        const val LINK_START_TIMEOUT_MS = 20_000L
        const val MEDIA_TIMEOUT_MS = 30_000L

        /** The phone's route gate refuses `%` in a path, and Signal ids carry `:` or a leading `+`. */
        private fun pathId(id: String): String =
            UrlQueryCodec.encodeComponent(id).replace("%3A", ":").replace("%2B", "+")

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

        internal fun formatTroubleMessage(trouble: String?): String? = when (trouble?.trim()) {
            null, "", "Fine" -> null
            "InvalidPhone" -> "Enter a valid phone number with country code."
            "CaptchaRequired" -> "Complete the CAPTCHA to continue."
            "WrongCode" -> "That verification code didn't match. Try again."
            "ExpiredCode" -> "Verification code expired. Request a new code."
            "FloodWait" -> "Too many attempts. Wait a moment and try again."
            "PinMismatch" -> "Incorrect Signal PIN. Try again."
            "PinLocked" -> "Too many incorrect PIN attempts. Try again later."
            "QrExpired" -> "QR code expired. Generate a new code."
            "InvalidLinkUri" -> "That link QR code isn't valid."
            "TransferSasMismatch" -> "Verification codes did not match. Transfer cancelled."
            "BackupCorrupt" -> "Could not read that backup file or passphrase."
            "SessionRevoked" -> "This device was unlinked. Sign in again."
            "Unreachable" -> "Could not reach Signal. Check your connection."
            "StoreFailed" -> "Could not save account data on this device."
            else -> "Could not complete Signal sign-in. Try again."
        }

        internal fun parseStatus(json: JsonObject): SignalStatus {
            val auth = json.objectOrNull("auth")
            if (auth != null) {
                val stage = auth.nonBlankStringOrNull("stage")
                val parsedStage = SignalAuthStage.fromWire(stage)
                val trouble = auth.nonBlankStringOrNull("trouble")
                val profile = json.objectOrNull("profile")
                val qrUri = (json.nonBlankStringOrNull("qrUri") ?: json.nonBlankStringOrNull("provisioningUri"))
                    ?.takeUnless { parsedStage == SignalAuthStage.SIGNED_OUT || parsedStage == SignalAuthStage.MODE_CHOICE }
                val transfer = parsedStage == SignalAuthStage.MIGRATE_DEVICE_TRANSFER
                val sas = if (transfer && auth.boolOrNull("sasPending") == true) {
                    (json.nonBlankStringOrNull("sasCode") ?: json.nonBlankStringOrNull("transferSasCode")
                        ?: json.nonBlankStringOrNull("sas"))?.takeIf(TRANSFER_CODE::matches)?.replace(" ", "")
                } else null
                val explicitError = json.nonBlankStringOrNull("error")
                val rawState = json.nonBlankStringOrNull("state")
                val hasTerminalLinkError = parsedStage != SignalAuthStage.AUTHENTICATED && (
                    explicitError != null ||
                        rawState.equals("error", ignoreCase = true) ||
                        (trouble != null && trouble != "Fine" && trouble != "QrExpired")
                    )
                val state = if (hasTerminalLinkError) SignalConnectionState.ERROR else when (parsedStage) {
                    SignalAuthStage.AUTHENTICATED -> SignalConnectionState.CONNECTED
                    SignalAuthStage.LINK_SECONDARY_QR,
                    SignalAuthStage.LINK_SECONDARY_NAMING,
                    SignalAuthStage.REGISTER_PHONE,
                    SignalAuthStage.REGISTER_CAPTCHA,
                    SignalAuthStage.REGISTER_VERIFY,
                    SignalAuthStage.REGISTER_PROFILE_PIN,
                    SignalAuthStage.MIGRATE_CHOOSE,
                    SignalAuthStage.MIGRATE_SVR_PIN,
                    SignalAuthStage.MIGRATE_DEVICE_TRANSFER,
                    SignalAuthStage.MIGRATE_BACKUP_IMPORT -> SignalConnectionState.LINKING
                    SignalAuthStage.SESSION_EXPIRED -> SignalConnectionState.ERROR
                    SignalAuthStage.SIGNED_OUT,
                    SignalAuthStage.MODE_CHOICE,
                    null -> when {
                        !qrUri.isNullOrBlank() -> SignalConnectionState.LINKING
                        trouble != null && trouble != "Fine" -> SignalConnectionState.ERROR
                        else -> SignalConnectionState.DISCONNECTED
                    }
                }
                val connected = state == SignalConnectionState.CONNECTED
                val linking = !connected && !hasTerminalLinkError && (
                    parsedStage == SignalAuthStage.LINK_SECONDARY_QR ||
                        parsedStage == SignalAuthStage.LINK_SECONDARY_NAMING ||
                        !qrUri.isNullOrBlank()
                    )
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
                    provisioningUri = qrUri.takeUnless { transfer || hasTerminalLinkError || connected },
                    chatCount = (json.intOrNull("chatCount") ?: 0).coerceAtLeast(0),
                    unreadCount = (json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
                    websocketConnected = json.boolOrNull("websocketConnected") ?: connected,
                    lastSyncAt = json.longOrNull("lastSyncAt") ?: json.longOrNull("now"),
                    error = explicitError ?: formatTroubleMessage(trouble),
                    backend = json.nonBlankStringOrNull("backend") ?: auth.nonBlankStringOrNull("mode"),
                    authStage = stage,
                    accountMode = auth.nonBlankStringOrNull("mode") ?: profile?.nonBlankStringOrNull("mode"),
                    transferMethod = auth.nonBlankStringOrNull("transferMethod"),
                    credentialRevision = auth.longOrNull("credentialRev"),
                    transferSasCode = sas,
                    transferTicket = if (transfer) auth.longOrNull("ticket") else null,
                    transferUri = if (transfer) json.nonBlankStringOrNull("transferUri") ?: qrUri else null,
                    resendAt = auth.longOrNull("resendAt") ?: 0L,
                    pinTriesLeft = (auth.intOrNull("pinTriesLeft") ?: 0).coerceAtLeast(0),
                    regLock = profile?.boolOrNull("regLock") ?: false,
                    configured = json.boolOrNull("configured") ?: true,
                    qrExpiresAt = qrExpiresAt,
                    serverNowMs = serverNowMs,
                    troubleCode = trouble,
                )
            }
            val state = SignalConnectionState.fromWire(json.stringOrNull("state"))
            val lastSyncAt = json.longOrNull("lastSyncAt")
            val error = json.nonBlankStringOrNull("error")
            val hasError = state == SignalConnectionState.ERROR || error != null
            return SignalStatus(
                state = if (hasError && state != SignalConnectionState.CONNECTED) SignalConnectionState.ERROR else state,
                connected = json.boolOrNull("connected") ?: (state == SignalConnectionState.CONNECTED),
                linking = if (hasError) false else (json.boolOrNull("linking") ?: (state == SignalConnectionState.LINKING)),
                aci = json.nonBlankStringOrNull("aci"),
                pni = json.nonBlankStringOrNull("pni"),
                number = json.nonBlankStringOrNull("number"),
                deviceId = json.intOrNull("deviceId"),
                deviceName = json.nonBlankStringOrNull("deviceName"),
                provisioningUri = if (hasError) {
                    null
                } else {
                    json.nonBlankStringOrNull("qrUri") ?: json.nonBlankStringOrNull("provisioningUri")
                },
                chatCount = (json.intOrNull("chatCount") ?: 0).coerceAtLeast(0),
                unreadCount = (json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
                websocketConnected = json.boolOrNull("websocketConnected") ?: false,
                lastSyncAt = lastSyncAt,
                error = error,
                backend = json.nonBlankStringOrNull("backend"),
                authStage = json.nonBlankStringOrNull("authStage"),
                configured = json.boolOrNull("configured") ?: true,
                qrExpiresAt = json.longOrNull("expiresAt") ?: 0L,
                serverNowMs = json.longOrNull("now") ?: lastSyncAt ?: 0L,
            )
        }

        internal fun parseChat(json: JsonObject): SignalChat? {
            val id = json.nonBlankStringOrNull("chat")
                ?: json.nonBlankStringOrNull("id")
                ?: return null
            val title = signalTitle(id, json.nonBlankStringOrNull("title"))
            val rawKind = json.nonBlankStringOrNull("kind")
                ?: json.nonBlankStringOrNull("type")
                ?: "direct"
            val normalizedType = when {
                rawKind.equals("GroupV2", ignoreCase = true) || rawKind.equals("group", ignoreCase = true) -> "group"
                rawKind.equals("NoteToSelf", ignoreCase = true) || rawKind.equals("note-to-self", ignoreCase = true) -> "note-to-self"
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
            val previewId = (lastMessageObj?.fields?.get("id") as? JsonNumber)?.raw?.toLongOrNull()
            val lastMessageAt = lastMessageObj?.longOrNull("timestamp")?.takeIf { it > 0L }
                ?: json.longOrNull("lastMessageAt")
            val members = json.arrayOrNull("members")
            val membersList = members?.objects()?.mapNotNull { it.nonBlankStringOrNull("aci") }
                .orEmpty().ifEmpty { members?.strings().orEmpty() }
            val memberCount = (json.intOrNull("memberCount") ?: membersList.size).coerceAtLeast(0)
            return SignalChat(
                id = id,
                type = normalizedType,
                title = title,
                number = json.nonBlankStringOrNull("phone") ?: json.nonBlankStringOrNull("number"),
                aci = json.nonBlankStringOrNull("aci"),
                lastMessage = lastMessage,
                lastMessageAt = lastMessageAt,
                listedMessageId = previewId?.takeIf {
                    it in 1L..9_007_199_254_740_991L && !lastMessage.isNullOrBlank() &&
                        json.stringOrNull("requestState") == "Accepted" && lastMessageObj?.stringOrNull("chat") == id
                },
                unreadCount = (json.intOrNull("unread") ?: json.intOrNull("unreadCount") ?: 0).coerceAtLeast(0),
                pinned = json.boolOrNull("pinned") ?: false,
                muted = json.boolOrNull("muted") ?: false,
                archived = json.boolOrNull("archived") ?: false,
                blocked = json.boolOrNull("blocked") ?: false,
                requestState = json.nonBlankStringOrNull("requestState") ?: "Accepted",
                safetyState = json.nonBlankStringOrNull("safetyState") ?: "Unverified",
                disappearingSeconds = (json.intOrNull("disappearingSeconds") ?: 0).coerceAtLeast(0),
                isMember = json.boolOrNull("isMember") ?: true,
                isAdmin = json.boolOrNull("isAdmin") ?: false,
                adminOnly = json.boolOrNull("adminOnly") ?: false,
                memberCount = memberCount,
                members = membersList,
                typing = json.boolOrNull("typing") ?: false,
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
                voiceNote = json.boolOrNull("voiceNote") ?: false,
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
            val receiptStatus = json.nonBlankStringOrNull("receiptStatus")
                ?: if (direction.equals("outbound", ignoreCase = true)) {
                    if (json.boolOrNull("read") == true) "read" else "sent"
                } else {
                    "received"
                }
            val read = json.boolOrNull("read")
                ?: receiptStatus.equals("read", ignoreCase = true)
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
            } ?: json.nonBlankStringOrNull("quoteText")?.let { qText ->
                SignalQuote(
                    id = replyTo.orEmpty(),
                    author = json.nonBlankStringOrNull("quoteAuthor") ?: "Contact",
                    text = qText,
                )
            }
            val reactions = json.arrayOrNull("reactions")?.objects()?.mapNotNull { item ->
                val emoji = item.nonBlankStringOrNull("emoji") ?: return@mapNotNull null
                SignalReaction(
                    emoji = emoji,
                    count = (item.intOrNull("count") ?: 1).coerceAtLeast(1),
                    chosen = item.boolOrNull("chosen") ?: false,
                )
            }.orEmpty()
            val editCount = (json.intOrNull("editCount") ?: 0).coerceAtLeast(0)
            val editedAt = (json.longOrNull("editedAt") ?: 0L).coerceAtLeast(0L)
            val edited = editCount > 0 || editedAt > 0L || (json.boolOrNull("edited") == true)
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
                editCount = editCount,
                editedAt = editedAt,
                edited = edited,
                reactions = reactions,
                expiresInSeconds = (json.intOrNull("expiresInSeconds") ?: 0).coerceAtLeast(0),
                receiptStatus = receiptStatus,
                deletedForMe = json.boolOrNull("deletedForMe") ?: false,
                deletedForEveryone = deletedForEveryone,
            )
        }

        /** Signal's v2 CombinedFingerprints contains two 32-byte logical fingerprints. */
        private fun displayedDigits(fingerprint: String): String? {
            if (fingerprint.length != 100) return null
            val bytes = try {
                Base64.getDecoder().decode(fingerprint)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (bytes.size != 74 || Base64.getEncoder().encodeToString(bytes) != fingerprint) return null
            if (!bytes.copyOfRange(0, 6).contentEquals(byteArrayOf(8, 2, 18, 34, 10, 32)) ||
                !bytes.copyOfRange(38, 42).contentEquals(byteArrayOf(26, 34, 10, 32))
            ) return null
            fun half(offset: Int) = buildString(30) {
                for (start in offset until offset + 30 step 5) {
                    var group = 0L
                    for (index in start until start + 5) {
                        group = (group shl 8) or (bytes[index].toLong() and 255L)
                    }
                    append((group % 100_000).toString().padStart(5, '0'))
                }
            }
            val first = half(6)
            val second = half(42)
            return if (first <= second) first + second else second + first
        }

        internal fun parseSafetyNumber(json: JsonObject, chatId: String): SignalSafetyNumber? {
            val owner = json.nonBlankStringOrNull("chat") ?: json.nonBlankStringOrNull("chatId")
            if (owner != chatId) return null
            val digits = (json.stringOrNull("digits60") ?: json.stringOrNull("digits")
                ?: json.stringOrNull("safetyNumber"))?.filterNot(Char::isWhitespace) ?: return null
            val fingerprint = json.nonBlankStringOrNull("fingerprint") ?: return null
            if (digits.length != 60 || displayedDigits(fingerprint) != digits) return null
            val state = json.stringOrNull("state") ?: return null
            if (state != "Verified" && state != "Changed" && state != "Unverified") return null
            return SignalSafetyNumber(
                chatId = chatId,
                digits = digits,
                state = state,
                verifiedAt = (json.longOrNull("verifiedAt") ?: 0L).coerceAtLeast(0L),
                fingerprint = fingerprint,
            )
        }

        internal fun parseLinkedDevice(json: JsonObject): SignalLinkedDevice? {
            val id = json.intOrNull("id") ?: json.intOrNull("deviceId") ?: return null
            val name = json.nonBlankStringOrNull("name")
                ?: json.nonBlankStringOrNull("deviceName")
                ?: if (id == 1) "Primary phone" else "Device $id"
            return SignalLinkedDevice(
                id = id,
                name = name,
                lastSeen = (json.longOrNull("lastSeenAt") ?: json.longOrNull("lastSeen") ?: 0L).coerceAtLeast(0L),
                isCurrent = json.boolOrNull("isCurrent") ?: json.boolOrNull("current") ?: false,
                isPrimary = json.boolOrNull("isPrimary") ?: (id == 1),
            )
        }

        internal fun parsePolicy(json: JsonObject): SignalAgentPolicy? {
            val target = json.objectOrNull("policy") ?: json
            val mode = target.nonBlankStringOrNull("mode") ?: return null
            if (mode != "AutoReplyAllowlist" && mode != "ProposalOnly") return null
            val autoChats = target.arrayOrNull("autoChats") ?: return null
            val ids = autoChats.strings()
            if (ids.size != autoChats.items.size || ids.any { it.isBlank() }) return null
            return SignalAgentPolicy(
                mode = mode,
                autoChats = ids,
                allowAutoReact = target.boolOrNull("allowAutoReact") ?: return null,
                undoWindowMs = target.intOrNull("undoWindowMs")?.takeIf { it >= 0 } ?: return null,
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
                        chatTitle = titlesByChat[msg.chatId] ?: if (msg.chatId.startsWith("group:")) {
                            "Signal Group"
                        } else msg.senderName.ifBlank { msg.chatId },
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
                chatTitle = signalTitle(chatId, json.nonBlankStringOrNull("chatTitle")
                    ?: json.nonBlankStringOrNull("title")),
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
            val opKind = json.nonBlankStringOrNull("opKind") ?: "SendText"
            if (opKind !in PROPOSAL_OPS) return null
            val rawChatId = json.nonBlankStringOrNull("chat")
                ?: json.nonBlankStringOrNull("chatId")
            val chatId = if (rawChatId != null) {
                rawChatId
            } else if (opKind in CHAT_OPTIONAL_PROPOSAL_OPS) {
                ""
            } else {
                return null
            }
            val chatTitle = signalTitle(chatId, json.nonBlankStringOrNull("title")
                ?: json.nonBlankStringOrNull("chatTitle")
                ?: chatId.ifBlank {
                    if (opKind == "ChangePolicy") "Signal settings" else "Signal devices"
                })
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
                targetMsg = targetMsg,
            )
        }

        private val TEXT_REQUIRED_PROPOSAL_OPS = setOf(
            "SendText", "ReplyText", "EditMsg", "SendMessage", "ReplyMessage", "EditMessage",
        )
        private val CHAT_OPTIONAL_PROPOSAL_OPS = setOf(
            "LinkCompanion", "UnlinkDevice", "ManageDevices", "ChangePolicy",
        )
        private val PROPOSAL_OPS = TEXT_REQUIRED_PROPOSAL_OPS + setOf(
            "ForwardMsg", "React", "DeleteMsg", "SetTimer", "ManageChat", "ManageGroup", "VerifySafety",
            "LinkCompanion", "UnlinkDevice", "ChangePolicy", "ReactMessage", "DeleteMessage",
            "VerifySafetyNumber", "ManageDevices",
        )

        private fun describeNonTextProposal(opKind: String, chatTitle: String, targetMsg: Long): String {
            val msgSuffix = if (targetMsg > 0L) " #$targetMsg" else ""
            return when (opKind) {
                "React", "ReactMessage" -> "React to message$msgSuffix in $chatTitle"
                "DeleteMsg", "DeleteMessage" -> "Delete message$msgSuffix in $chatTitle"
                "ForwardMsg" -> "Forward message$msgSuffix in $chatTitle"
                "SetTimer" -> "Update disappearing messages in $chatTitle"
                "ManageChat" -> "Update chat settings for $chatTitle"
                "ManageGroup" -> "Update group settings for $chatTitle"
                "VerifySafety", "VerifySafetyNumber" -> "Verify safety number for $chatTitle"
                "ManageDevices" -> "Manage linked Signal devices"
                "LinkCompanion" -> "Link a companion device"
                "UnlinkDevice" -> "Unlink a linked device"
                "ChangePolicy" -> "Update Ask Alpha Signal settings"
                else -> "Action for $chatTitle"
            }
        }
    }
}
