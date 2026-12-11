package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.AgentHttpResult
import ai.alphacompute.nativeapp.chatkit.JsonNumber
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonWriter
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.chatkit.ReplyDraftTurn
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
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
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed Telegram status response.")
                TelegramApiResult.Ok(parseStatus(json))
            }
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

    suspend fun signOut(): TelegramApiResult<TelegramAccountStatus> =
        postStatus("$ROOT/sign-out", "{}")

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
                val json = res.json ?: return TelegramApiResult.Error("Malformed chats response.")
                val chats = json.arrayOrNull("chats")?.objects()?.mapNotNull(::parseChat).orEmpty()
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
                val json = res.json ?: return TelegramApiResult.Error("Malformed history response.")
                val messages = json.arrayOrNull("messages")
                    ?.objects()
                    ?.mapNotNull(::parseMessage)
                    .orEmpty()
                    .sortedWith(compareBy<TelegramMessage> { it.dateSec }.thenBy { it.id })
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
                val chats = json.arrayOrNull("chats")?.objects()?.mapNotNull(::parseChat).orEmpty()
                val messages = json.arrayOrNull("messages")?.objects()?.mapNotNull(::parseMessage).orEmpty()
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
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed send response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Message could not be delivered."
                    return TelegramApiResult.Error(reason)
                }
                val message = json.objectOrNull("message")?.let(::parseMessage)
                    ?: return TelegramApiResult.Error("Send succeeded without a message receipt.")
                TelegramApiResult.Ok(message)
            }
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
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed media send response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Attachment could not be sent."
                    return TelegramApiResult.Error(reason)
                }
                if (outcome == "unknown") {
                    return TelegramApiResult.Error("Telegram did not confirm sending this attachment.")
                }
                val message = json.objectOrNull("message")?.let(::parseMessage)
                    ?: return TelegramApiResult.Error("Media send succeeded without a message receipt.")
                TelegramApiResult.Ok(message)
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun editMessage(
        chat: String,
        messageId: Long,
        text: String,
    ): TelegramApiResult<TelegramMessage?> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("message", messageId)
            put("text", text)
        }
        return when (val res = agent.post("$ROOT/edit", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed edit response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not edit message."
                    return TelegramApiResult.Error(reason)
                }
                if (outcome == "unknown") {
                    return TelegramApiResult.Error("Telegram did not confirm editing this message.")
                }
                TelegramApiResult.Ok(json.objectOrNull("message")?.let(::parseMessage))
            }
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
                if (outcome == "unknown") {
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
    ): TelegramApiResult<TelegramMessage?> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("message", messageId)
            put("emoji", emoji)
        }
        return when (val res = agent.post("$ROOT/react", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed reaction response.")
                val outcome = json.stringOrNull("outcome")
                if (outcome == "not-delivered") {
                    val reason = json.nonBlankStringOrNull("reason") ?: "Could not update reaction."
                    return TelegramApiResult.Error(reason)
                }
                if (outcome == "unknown") {
                    return TelegramApiResult.Error("Telegram did not confirm this reaction.")
                }
                TelegramApiResult.Ok(json.objectOrNull("message")?.let(::parseMessage))
            }
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun markRead(chat: String, upTo: Long): TelegramApiResult<Unit> {
        val body = JsonWriter.obj {
            put("chat", chat)
            put("upTo", upTo)
        }
        return when (val res = agent.post("$ROOT/read", body)) {
            is AgentHttpResult.Success -> TelegramApiResult.Ok(Unit)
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
                val muteUntil = res.json?.longOrNull("muteUntil") ?: if (muted) Int.MAX_VALUE.toLong() else 0L
                TelegramApiResult.Ok(muteUntil)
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
            is AgentHttpResult.Success -> TelegramApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun declineProposal(id: Long): TelegramApiResult<Unit> {
        val body = JsonWriter.obj { put("id", id) }
        return when (val res = agent.post("$ROOT/proposals/decline", body)) {
            is AgentHttpResult.Success -> TelegramApiResult.Ok(Unit)
            is AgentHttpResult.HttpError -> TelegramApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> TelegramApiResult.Unreachable(res.reason)
        }
    }

    suspend fun requestReplyDraft(
        chat: TelegramChat,
        messages: List<TelegramMessage>,
    ): ReplyDraftResult {
        val turns = messages.map { msg ->
            ReplyDraftTurn(
                direction = if (msg.out) "out" else "in",
                dateEpochMs = msg.epochMs,
                body = msg.text,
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
            is AgentHttpResult.Success -> {
                val json = res.json ?: return TelegramApiResult.Error("Malformed Telegram auth response.")
                TelegramApiResult.Ok(parseStatus(json))
            }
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
            return TelegramAccountStatus(
                configured = json.boolOrNull("configured") ?: true,
                stage = stage,
                trouble = trouble,
                work = work,
                user = json.objectOrNull("user")?.let(::parseUser),
                codeHint = codeHint,
                passwordHint = json.nonBlankStringOrNull("passwordHint"),
                qrUrl = json.nonBlankStringOrNull("qrUrl"),
                qrExpiresAt = qrExpiresAt,
                serverNowMs = serverNowMs,
                floodUntil = floodUntil,
                resendAt = resendAt,
            )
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
                unread = (json.intOrNull("unread") ?: 0).coerceAtLeast(0),
                mentions = (json.intOrNull("mentions") ?: 0).coerceAtLeast(0),
                pinned = json.boolOrNull("pinned") ?: false,
                archived = json.boolOrNull("archived") ?: false,
                muteUntil = json.longOrNull("muteUntil") ?: 0L,
                canPost = json.boolOrNull("canPost") ?: true,
                lastMessage = json.objectOrNull("lastMessage")?.let(::parseMessage),
                readOutboxMaxId = json.longOrNull("readOutboxMaxId")
                    ?: json.longOrNull("read_outbox_max_id")
                    ?: 0L,
            )
        }

        internal fun parseMessage(json: JsonObject): TelegramMessage? {
            val id = json.longOrNull("id") ?: return null
            val chat = json.nonBlankStringOrNull("chat") ?: return null
            val text = json.stringOrNull("text").orEmpty()
            val mediaCaption = if (text.isEmpty()) {
                val media = json.objectOrNull("media")
                when (media?.stringOrNull("kind")) {
                    "photo" -> "[Photo]"
                    "document" -> media.nonBlankStringOrNull("name")?.let { "[$it]" } ?: "[File]"
                    else -> ""
                }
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
                text = text.ifEmpty { mediaCaption },
                out = json.boolOrNull("out") ?: false,
                fromName = json.nonBlankStringOrNull("fromName"),
                replyTo = json.longOrNull("replyTo"),
                editDateSec = json.longOrNull("editDate"),
                reactions = reactions,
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
