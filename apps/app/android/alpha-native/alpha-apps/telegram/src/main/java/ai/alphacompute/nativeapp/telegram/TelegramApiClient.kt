package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.AgentBinaryResult
import ai.alphacompute.nativeapp.chatkit.AgentHttpResult
import ai.alphacompute.nativeapp.chatkit.JsonNumber
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.JsonWriter
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.chatkit.ReplyDraftTurn
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID

sealed interface TelegramApiResult<out T> {
    data class Ok<T>(val value: T) : TelegramApiResult<T>
    data object NotOffered : TelegramApiResult<Nothing>
    data class Error(val message: String, val code: String = "") : TelegramApiResult<Nothing>
    data class Unreachable(val message: String) : TelegramApiResult<Nothing>
}

data class TelegramChatsPage(
    val chats: List<TelegramChat>,
    val totalUnread: Int,
    val totalMentions: Int,
)

class TelegramApiClient(
    private val agent: ResidentAgentClient,
) {
    suspend fun getStatus(): TelegramApiResult<TelegramAccountStatus> =
        when (val res = agent.get("$ROOT/status")) {
            is AgentHttpResult.Success -> validatedStatus(res.json)
            is AgentHttpResult.HttpError -> {
                if (res.status == 404) TelegramApiResult.NotOffered
                else TelegramApiResult.Error(res.message, res.code)
            }
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }

    suspend fun submitPhone(phone: String): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-in/phone", JsonWriter.obj { put("phone", phone) }, SIGN_IN_TIMEOUT_MS)

    suspend fun submitCode(code: String): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-in/code", JsonWriter.obj { put("code", code) }, SIGN_IN_TIMEOUT_MS)

    suspend fun resendCode(): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-in/resend", "{}", SIGN_IN_TIMEOUT_MS)

    suspend fun submitPassword(password: String): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-in/password", JsonWriter.obj { put("password", password) }, SIGN_IN_TIMEOUT_MS)

    suspend fun startQrSignIn(): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-in/qr", "{}", SIGN_IN_TIMEOUT_MS)

    suspend fun backToPhone(): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-in/back", "{}")

    suspend fun signOut(): TelegramApiResult<TelegramAccountStatus> {
        val result = postStatus("$ROOT/sign-out", "{}")
        if (result is TelegramApiResult.Ok &&
            (result.value.stage != TelegramAuthStage.SIGNED_OUT || result.value.work != "Idle")
        ) {
            return TelegramApiResult.Error("Telegram did not confirm sign-out.")
        }
        return result
    }

    suspend fun listChats(
        filter: TelegramChatFilter = TelegramChatFilter.ALL,
        query: String = "",
        limit: Int = 50,
    ): TelegramApiResult<TelegramChatsPage> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/chats",
            listOf(
                "filter" to filter.wireValue,
                "query" to query.trim().takeIf { it.isNotEmpty() },
                "limit" to limit.toString(),
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val malformed = TelegramApiResult.Error("Malformed chats response.")
                val json = res.json ?: return malformed
                val peers = mutableSetOf<String>()
                val chats = json.arrayOrNull("chats")?.items?.map { row ->
                    if (row !is JsonObject) return malformed
                    parseChat(row)?.takeIf { peers.add(it.chat) } ?: return malformed
                } ?: return malformed
                val unread = json.intOrNull("unread") ?: chats.sumOf { it.unread }
                val mentions = json.intOrNull("mentions") ?: chats.sumOf { it.mentions }
                TelegramApiResult.Ok(TelegramChatsPage(chats, unread, mentions))
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getHistory(chat: String, limit: Int = 60): TelegramApiResult<List<TelegramMessage>> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/history",
            listOf("chat" to chat, "limit" to limit.toString()),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val malformed = TelegramApiResult.Error("Malformed history response.")
                val rows = res.json?.arrayOrNull("messages")?.items ?: return malformed
                val seen = mutableSetOf<Long>()
                val messages = rows.map { row ->
                    if (row !is JsonObject) return malformed
                    val message = parseMessage(row) ?: return malformed
                    if (message.chat != chat || message.id <= 0L || !seen.add(message.id)) return malformed
                    message
                }.sortedWith(compareBy<TelegramMessage> { it.dateSec }.thenBy { it.id })
                TelegramApiResult.Ok(messages)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun search(query: String, chat: String? = null, limit: Int = 30): TelegramApiResult<TelegramSearchResults> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/search",
            listOf(
                "query" to query.trim(),
                "chat" to chat?.trim()?.takeIf { it.isNotEmpty() },
                "limit" to limit.toString(),
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed search response.")
                val rows = json.arrayOrNull("messages") ?: return TelegramApiResult.Error("Malformed search response.")
                val chats = json.arrayOrNull("chats")?.objects()?.mapNotNull(::parseChat).orEmpty()
                val messages = rows.objects().mapNotNull(::parseMessage)
                if (messages.size != rows.items.size || messages.any { chat != null && it.chat != chat } ||
                    messages.distinctBy { it.chat to it.id }.size != messages.size
                ) return TelegramApiResult.Error("Could not verify these search results.")
                TelegramApiResult.Ok(TelegramSearchResults(query.trim(), chats, messages))
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun resolveUsername(name: String): TelegramApiResult<TelegramUser> {
        val cleaned = name.trim().removePrefix("@")
        val path = UrlQueryCodec.buildPathWithQuery("$ROOT/resolve", listOf("name" to cleaned))
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed resolve response.")
                val user = parseUser(json) ?: return TelegramApiResult.Error("Could not resolve Telegram user.")
                TelegramApiResult.Ok(user)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    private fun confirmedMessage(json: JsonObject?, chat: String, messageId: Long? = null): TelegramApiResult<TelegramMessage> {
        if (json?.stringOrNull("outcome") == "not-delivered") {
            return TelegramApiResult.Error(json.nonBlankStringOrNull("reason") ?: "Telegram could not apply this change.")
        }
        val message = json?.objectOrNull("message")?.let(::parseMessage)
        if (json?.stringOrNull("outcome") != "delivered" || message == null || message.id <= 0 ||
            message.chat != chat || (messageId != null && message.id != messageId)
        ) {
            return TelegramApiResult.Error("Telegram did not confirm this change. Check the conversation before trying again.")
        }
        return TelegramApiResult.Ok(message)
    }

    suspend fun sendMessage(
        chat: String,
        text: String,
        replyTo: Long? = null,
        idempotencyKey: String = "native-tg-${UUID.randomUUID()}",
    ): TelegramApiResult<TelegramMessage> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("text", text)
            put("key", idempotencyKey)
            if (replyTo != null && replyTo > 0L) put("replyTo", replyTo)
        }
        return when (val res = agent.post("$ROOT/send", body)) {
            is AgentHttpResult.Success -> confirmedMessage(res.json, chat)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun sendMedia(
        chat: String,
        media: TelegramPendingMedia,
        caption: String? = null,
        replyTo: Long? = null,
        idempotencyKey: String = "native-tg-media-${UUID.randomUUID()}",
    ): TelegramApiResult<TelegramMessage> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("kind", media.kind.wireValue)
            put("mime", media.mime)
            put("base64", Base64.getEncoder().encodeToString(media.bytes))
            put("fileName", media.fileName)
            caption?.trim()?.takeIf { it.isNotEmpty() }?.let { put("caption", it) }
            if (replyTo != null && replyTo > 0L) put("replyTo", replyTo)
            media.durationSec?.takeIf { it >= 0 }?.let { put("duration", it) }
            put("key", idempotencyKey)
        }
        return when (val res = agent.post("$ROOT/send-media", body, MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> confirmedMessage(res.json, chat)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun editMessage(
        chat: String,
        messageId: Long,
        text: String,
    ): TelegramApiResult<TelegramMessage> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("message", messageId)
            put("text", text)
        }
        return when (val res = agent.post("$ROOT/edit", body)) {
            is AgentHttpResult.Success -> confirmedMessage(res.json, chat, messageId)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun deleteMessages(
        chat: String,
        messageIds: List<Long>,
    ): TelegramApiResult<Unit> {
        val body = JsonWriter.obj {
            put("chat", chat)
            putArray("messages") {
                messageIds.forEach { id -> add(JsonNumber(id.toString(), id.toDouble())) }
            }
        }
        return when (val res = agent.post("$ROOT/delete", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val outcome = json?.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not delete message."
                    return TelegramApiResult.Error(reason)
                }
                if (outcome != "delivered") {
                    return TelegramApiResult.Error("Telegram did not confirm deleting this message.")
                }
                TelegramApiResult.Ok(Unit)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun reactToMessage(
        chat: String,
        messageId: Long,
        emoji: String,
    ): TelegramApiResult<TelegramMessage> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("message", messageId)
            put("emoji", emoji)
        }
        return when (val res = agent.post("$ROOT/react", body)) {
            is AgentHttpResult.Success -> confirmedMessage(res.json, chat, messageId)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun fetchChatPhotoBytes(chat: String, revision: String): ByteArray? {
        val cleanChat = chat.trim()
        val cleanRev = revision.trim()
        if (cleanChat.isEmpty() || cleanRev.isEmpty()) return null
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/photo",
            listOf("chat" to cleanChat, "revision" to cleanRev),
        )
        return when (val res = agent.getBytes(path, MEDIA_TIMEOUT_MS)) {
            is AgentBinaryResult.Success -> extractImagePayloadBytes(
                rawBytes = res.bytes,
                jsonField = "photo",
                maxBytes = TelegramMediaPolicy.MAX_MEDIA_BYTES,
            )
            else -> null
        }
    }

    suspend fun fetchMessageMediaBytes(chat: String, messageId: Long, mediaId: String): ByteArray? {
        val cleanChat = chat.trim()
        val cleanMediaId = mediaId.trim()
        if (cleanChat.isEmpty() || messageId <= 0L || cleanMediaId.isEmpty()) return null
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/media",
            listOf(
                "chat" to cleanChat,
                "message" to messageId.toString(),
                "id" to cleanMediaId,
            ),
        )
        return when (val res = agent.getBytes(path, MEDIA_TIMEOUT_MS)) {
            is AgentBinaryResult.Success -> extractImagePayloadBytes(
                rawBytes = res.bytes,
                jsonField = "media",
                maxBytes = TelegramMediaPolicy.MAX_MEDIA_BYTES,
            )
            else -> null
        }
    }

    suspend fun getProfile(
        chat: String,
        offset: Int = 0,
        limit: Int = 50,
    ): TelegramApiResult<TelegramPeerProfile> {
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/profile",
            listOf(
                "chat" to chat.trim(),
                "offset" to offset.coerceAtLeast(0).toString(),
                "limit" to limit.coerceIn(1, 100).toString(),
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed profile response.")
                val profile = parsePeerProfile(json)
                    ?: return TelegramApiResult.Error("Incomplete Telegram profile response.")
                if (profile.chat != chat.trim()) return TelegramApiResult.Error("Telegram returned a different profile.")
                TelegramApiResult.Ok(profile)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun updateMeProfile(
        firstName: String? = null,
        lastName: String? = null,
        about: String? = null,
        photo: TelegramProfilePhotoUpload? = null,
        clearPhoto: Boolean = false,
    ): TelegramApiResult<TelegramMeProfile> {
        val body = JsonWriter.obj {
            firstName?.let { put("firstName", it) }
            lastName?.let { put("lastName", it) }
            about?.let { put("about", it) }
            if (photo != null) {
                put(
                    "photo",
                    JsonWriter.obj {
                        put("mime", photo.mime)
                        put("base64", Base64.getEncoder().encodeToString(photo.bytes))
                    }.let { raw -> JsonParser.parseObjectOrNull(raw)!! },
                )
            } else if (clearPhoto) {
                put("clearPhoto", true)
            }
        }
        return when (val res = agent.post("$ROOT/me/profile", body, MEDIA_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed profile update response.")
                val user = json.objectOrNull("user")?.let(::parseUser)
                    ?: return TelegramApiResult.Error("Profile update succeeded without user data.")
                TelegramApiResult.Ok(
                    TelegramMeProfile(
                        user = user,
                        about = json.stringOrNull("about"),
                    ),
                )
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun forwardMessages(
        fromChat: String,
        toChat: String,
        messageIds: List<Long>,
        dropAuthor: Boolean = false,
    ): TelegramApiResult<List<TelegramMessage>> {
        val body = JsonWriter.obj {
            put("fromChat", fromChat)
            put("toChat", toChat)
            putArray("messages") {
                messageIds.forEach { id -> add(JsonNumber(id.toString(), id.toDouble())) }
            }
            if (dropAuthor) put("dropAuthor", true)
        }
        return when (val res = agent.post("$ROOT/forward", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed forward response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not forward message."
                    return TelegramApiResult.Error(reason)
                }
                if (outcome == "unknown") {
                    return TelegramApiResult.Error("Telegram did not confirm forwarding this message.")
                }
                val forwarded = json.arrayOrNull("messages")?.objects()?.mapNotNull(::parseMessage).orEmpty()
                if (outcome != "delivered" || forwarded.isEmpty() || forwarded.size != messageIds.size ||
                    forwarded.any { it.id <= 0 || it.chat != toChat }
                ) {
                    return TelegramApiResult.Error("Telegram did not confirm forwarding this message.")
                }
                TelegramApiResult.Ok(forwarded)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun pinMessage(
        chat: String,
        messageId: Long,
        unpin: Boolean = false,
    ): TelegramApiResult<TelegramPinResult> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("message", messageId)
            if (unpin) put("unpin", true)
        }
        return when (val res = agent.post("$ROOT/pin", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed pin response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not update pinned message."
                    return TelegramApiResult.Error(reason)
                }
                if (outcome == "unknown") {
                    return TelegramApiResult.Error("Telegram did not confirm updating pinned state.")
                }
                if (outcome != "delivered" || json.nonBlankStringOrNull("chat") != chat ||
                    json.longOrNull("message") != messageId || json.boolOrNull("pinned") != !unpin
                ) {
                    return TelegramApiResult.Error("Telegram did not confirm updating pinned state.")
                }
                TelegramApiResult.Ok(TelegramPinResult(chat = chat, messageId = messageId, pinned = !unpin))
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun markRead(chat: String, upTo: Long): TelegramApiResult<Int> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("upTo", upTo)
        }
        return when (val res = agent.post("$ROOT/read", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val unread = json?.intOrNull("unread")
                if (json?.stringOrNull("chat") != chat || unread == null || unread < 0 ||
                    (json.longOrNull("readUpTo") ?: -1L) < 0L
                ) {
                    return TelegramApiResult.Error("Telegram did not confirm this read receipt.")
                }
                TelegramApiResult.Ok(unread)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun setMuted(chat: String, muted: Boolean): TelegramApiResult<Long> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("muted", muted)
        }
        return when (val res = agent.post("$ROOT/mute", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val until = json?.longOrNull("muteUntil")
                if (json?.stringOrNull("outcome") != "delivered" || json.stringOrNull("chat") != chat ||
                    until == null || until < 0L || (until > 0L) != muted
                ) {
                    return TelegramApiResult.Error("Telegram did not confirm this notification change.")
                }
                TelegramApiResult.Ok(until)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun setFrontChat(chat: String): TelegramApiResult<Unit> {
        val body = JsonWriter.obj { put("chat", chat) }
        return when (val res = agent.post("$ROOT/front", body)) {
            is AgentHttpResult.Success -> TelegramApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getPendingProposal(): TelegramApiResult<TelegramProposal?> =
        when (val res = agent.get("$ROOT/proposals")) {
            is AgentHttpResult.Success -> {
                val pending = res.json?.objectOrNull("pending")?.let(::parseProposal)
                TelegramApiResult.Ok(pending)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }

    suspend fun approveProposal(id: Long, revision: Int): TelegramApiResult<Unit> {
        val body = JsonWriter.obj {
            put("id", id)
            put("revision", revision)
        }
        return when (val res = agent.post("$ROOT/proposals/approve", body)) {
            is AgentHttpResult.Success -> if (
                res.json?.longOrNull("id") == id && res.json?.stringOrNull("told") == "Delivered"
            ) {
                TelegramApiResult.Ok(Unit)
            } else {
                TelegramApiResult.Error("Telegram did not confirm this decision. Check the chat before trying again.")
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun declineProposal(id: Long): TelegramApiResult<Unit> {
        val body = JsonWriter.obj { put("id", id) }
        return when (val res = agent.post("$ROOT/proposals/decline", body)) {
            is AgentHttpResult.Success -> if (
                res.json?.longOrNull("id") == id && res.json?.stringOrNull("told") == "NotDelivered"
            ) {
                TelegramApiResult.Ok(Unit)
            } else {
                TelegramApiResult.Error("Telegram did not confirm this decision. Check the chat before trying again.")
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun requestReplyDraft(
        chat: TelegramChat,
        messages: List<TelegramMessage>,
    ): ReplyDraftResult {
        if (TelegramStore.isChatSensitive(chat, messages)) {
            return ReplyDraftResult.Failed("A reply draft is unavailable for this conversation.")
        }
        val turns = messages.map { msg ->
            ReplyDraftTurn(
                direction = if (msg.out) "out" else "in",
                dateEpochMs = msg.epochMs,
                body = msg.previewText,
            )
        }
        return agent.requestReplyDraft(
            participant = chat.title,
            messages = turns,
            truncated = messages.size > 20,
        )
    }

    private suspend fun postStatus(
        path: String,
        bodyJson: String,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): TelegramApiResult<TelegramAccountStatus> =
        when (val res = agent.post(path, bodyJson, timeoutMs)) {
            is AgentHttpResult.Success -> validatedStatus(res.json)
            is AgentHttpResult.HttpError -> {
                if (res.status == 404) TelegramApiResult.NotOffered
                else TelegramApiResult.Error(res.message, res.code)
            }
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }

    companion object {
        const val ROOT = "/api/telegram/account"
        const val SIGN_IN_TIMEOUT_MS = 20_000L
        const val MEDIA_TIMEOUT_MS = 30_000L

        internal const val MALFORMED_STATUS = "MALFORMED_TELEGRAM_STATUS"

        private fun validatedStatus(json: JsonObject?): TelegramApiResult<TelegramAccountStatus> {
            val status = json?.let(::parseStatus)
            if (status == null || status.stage == TelegramAuthStage.UNKNOWN) {
                return TelegramApiResult.Error("Telegram could not verify this account. Refresh and try again.", MALFORMED_STATUS)
            }
            return TelegramApiResult.Ok(status)
        }

        internal fun parseStatus(json: JsonObject): TelegramAccountStatus {
            val authObj = json.objectOrNull("auth")
            val stage = TelegramAuthStage.fromWire(authObj?.stringOrNull("stage") ?: json.stringOrNull("stage"))
            val trouble = authObj?.stringOrNull("trouble").orEmpty().ifBlank { "Fine" }
            val work = authObj?.stringOrNull("work").orEmpty().ifBlank { "Idle" }
            val qrExpiresAt = authObj?.longOrNull("qrExpiresAt") ?: 0L
            val serverNowMs = json.longOrNull("now") ?: 0L
            val floodUntil = authObj?.longOrNull("floodUntil") ?: 0L
            val resendAt = authObj?.longOrNull("resendAt") ?: 0L
            val codeObj = json.objectOrNull("code")
            val codeHint = codeObj?.let {
                TelegramCodeHint(
                    delivery = it.stringOrNull("delivery") ?: "app",
                    length = it.intOrNull("length") ?: 5,
                    phone = it.stringOrNull("phone").orEmpty(),
                )
            }
            val configured = json.boolOrNull("configured")
            val owner = json.objectOrNull("user")?.let(::parseUser)?.takeIf { configured == true && stage.isSignedIn && it.id > 0 }
            return TelegramAccountStatus(
                configured = configured == true,
                stage = if (configured == null || (stage.isSignedIn && owner == null)) TelegramAuthStage.UNKNOWN else stage,
                trouble = trouble,
                work = work,
                user = owner,
                codeHint = codeHint,
                passwordHint = json.nonBlankStringOrNull("passwordHint"),
                qrUrl = json.nonBlankStringOrNull("qrUrl"),
                qrExpiresAt = qrExpiresAt,
                serverNowMs = serverNowMs,
                floodUntil = floodUntil,
                resendAt = resendAt,
            )
        }

        internal fun extractImagePayloadBytes(
            rawBytes: ByteArray,
            jsonField: String,
            maxBytes: Int,
        ): ByteArray? {
            if (rawBytes.isEmpty()) return null
            if (looksLikeRasterImage(rawBytes)) {
                return rawBytes.takeIf { it.size <= maxBytes }
            }
            val text = String(rawBytes, StandardCharsets.UTF_8).trim()
            if (!text.startsWith("{")) return null
            val obj = JsonParser.parseObjectOrNull(text) ?: return null
            val inner = obj.objectOrNull(jsonField) ?: return null
            val b64 = inner.nonBlankStringOrNull("base64") ?: return null
            val decoded = try {
                Base64.getDecoder().decode(b64)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return decoded.takeIf { it.isNotEmpty() && it.size <= maxBytes }
        }

        private fun looksLikeRasterImage(bytes: ByteArray): Boolean {
            if (bytes.size < 4) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val isJpeg = b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF
            val isPng = b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47
            val isGif = b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38
            val isWebp = bytes.size >= 12 &&
                b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                (bytes[8].toInt() and 0xFF) == 0x57 &&
                (bytes[9].toInt() and 0xFF) == 0x45 &&
                (bytes[10].toInt() and 0xFF) == 0x42 &&
                (bytes[11].toInt() and 0xFF) == 0x50
            return isJpeg || isPng || isGif || isWebp
        }

        internal fun parseUser(json: JsonObject): TelegramUser? {
            val id = json.longOrNull("id") ?: return null
            val firstName = json.stringOrNull("firstName").orEmpty()
            return TelegramUser(
                id = id,
                firstName = firstName,
                lastName = json.nonBlankStringOrNull("lastName"),
                username = json.nonBlankStringOrNull("username"),
                phone = json.nonBlankStringOrNull("phone"),
                photoVersion = json.nonBlankStringOrNull("photoVersion"),
            )
        }

        internal fun parseChat(json: JsonObject): TelegramChat? {
            val chat = json.nonBlankStringOrNull("chat") ?: return null
            val title = json.nonBlankStringOrNull("title") ?: chat
            return TelegramChat(
                chat = chat,
                title = title,
                kind = json.nonBlankStringOrNull("kind") ?: "DirectMessage",
                username = json.nonBlankStringOrNull("username"),
                photoVersion = json.nonBlankStringOrNull("photoVersion"),
                unread = (json.intOrNull("unread") ?: 0).coerceAtLeast(0),
                mentions = (json.intOrNull("mentions") ?: 0).coerceAtLeast(0),
                pinned = json.boolOrNull("pinned") ?: false,
                archived = json.boolOrNull("archived") ?: false,
                muteUntil = json.longOrNull("muteUntil") ?: 0L,
                canPost = json.boolOrNull("canPost") == true,
                lastMessage = json.objectOrNull("lastMessage")?.let(::parseMessage),
                readOutboxMaxId = json.longOrNull("readOutboxMaxId")
                    ?: json.longOrNull("read_outbox_max_id")
                    ?: 0L,
            )
        }

        internal fun parseMedia(json: JsonObject): TelegramMessageMedia? {
            val kind = json.nonBlankStringOrNull("kind") ?: return null
            val id = json.nonBlankStringOrNull("id")
                ?: json.longOrNull("id")?.toString()
                ?: ""
            val mime = json.nonBlankStringOrNull("mime")
                ?: if (kind.equals("photo", ignoreCase = true)) "image/jpeg" else "application/octet-stream"
            return TelegramMessageMedia(
                kind = kind,
                id = id,
                mime = mime,
                size = json.intOrNull("size")?.takeIf { it >= 0 },
                width = json.intOrNull("width")?.takeIf { it > 0 },
                height = json.intOrNull("height")?.takeIf { it > 0 },
                name = json.nonBlankStringOrNull("name") ?: json.nonBlankStringOrNull("fileName"),
            )
        }

        internal fun parsePeerProfile(json: JsonObject): TelegramPeerProfile? {
            val chat = json.nonBlankStringOrNull("chat") ?: return null
            val title = json.nonBlankStringOrNull("title") ?: chat
            val members = json.arrayOrNull("members")?.objects()?.mapNotNull { item ->
                val memberId = item.nonBlankStringOrNull("id") ?: return@mapNotNull null
                val name = item.nonBlankStringOrNull("name") ?: memberId
                TelegramProfileMember(
                    id = memberId,
                    name = name,
                    username = item.nonBlankStringOrNull("username"),
                    photoVersion = item.nonBlankStringOrNull("photoVersion"),
                    role = item.nonBlankStringOrNull("role") ?: "member",
                )
            }.orEmpty()
            return TelegramPeerProfile(
                chat = chat,
                kind = json.nonBlankStringOrNull("kind") ?: "DirectMessage",
                title = title,
                firstName = json.nonBlankStringOrNull("firstName"),
                lastName = json.nonBlankStringOrNull("lastName"),
                username = json.nonBlankStringOrNull("username"),
                phone = json.nonBlankStringOrNull("phone"),
                about = json.nonBlankStringOrNull("about"),
                photoVersion = json.nonBlankStringOrNull("photoVersion"),
                commonChatsCount = json.intOrNull("commonChatsCount")?.takeIf { it >= 0 },
                memberCount = json.intOrNull("memberCount")?.takeIf { it >= 0 },
                members = members,
                nextMembersOffset = json.intOrNull("nextMembersOffset")?.takeIf { it >= 0 },
                canViewMembers = json.boolOrNull("canViewMembers") ?: true,
            )
        }

        internal fun parseMessage(json: JsonObject): TelegramMessage? {
            val id = json.longOrNull("id") ?: return null
            val chat = json.nonBlankStringOrNull("chat") ?: return null
            val text = json.stringOrNull("text").orEmpty()
            val mediaObj = json.objectOrNull("media") ?: json.objectOrNull("webPage")?.objectOrNull("photo")
            val media = mediaObj?.let(::parseMedia)
            val fallbackCaption = if (text.isEmpty() && media != null && !media.isInlineImage) {
                "[${media.displayLabel}]"
            } else {
                ""
            }
            val reactions = json.arrayOrNull("reactions")?.objects()?.mapNotNull { item ->
                val emoji = item.nonBlankStringOrNull("emoji") ?: return@mapNotNull null
                TelegramReaction(
                    emoji = emoji,
                    count = (item.intOrNull("count") ?: 1).coerceAtLeast(1),
                    chosen = item.boolOrNull("chosen") ?: false,
                )
            }.orEmpty()
            return TelegramMessage(
                id = id,
                chat = chat,
                dateSec = json.longOrNull("date") ?: 0L,
                text = text.ifEmpty { fallbackCaption },
                out = json.boolOrNull("out") ?: false,
                from = json.nonBlankStringOrNull("from"),
                fromName = json.nonBlankStringOrNull("fromName"),
                fromPhotoVersion = json.nonBlankStringOrNull("fromPhotoVersion"),
                replyTo = json.longOrNull("replyTo"),
                editDateSec = json.longOrNull("editDate"),
                reactions = reactions,
                media = media,
                read = json.boolOrNull("read") ?: json.boolOrNull("seen"),
            )
        }

        internal fun parseProposal(json: JsonObject): TelegramProposal? {
            val id = json.longOrNull("id") ?: return null
            val chat = json.nonBlankStringOrNull("chat") ?: return null
            val text = json.nonBlankStringOrNull("text") ?: return null
            val revision = json.intOrNull("revision") ?: return null
            val title = json.nonBlankStringOrNull("title") ?: chat
            return TelegramProposal(
                id = id,
                chat = chat,
                title = title,
                text = text,
                revision = revision,
            )
        }
    }
}
