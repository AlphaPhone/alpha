package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.AgentHttpResult
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonWriter
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.chatkit.ReplyDraftTurn
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.UrlQueryCodec
import java.util.Base64

sealed interface SlackApiResult<out T> {
    data class Ok<T>(val value: T) : SlackApiResult<T>
    data class Error(val message: String, val code: String = "") : SlackApiResult<Nothing>
    data class Unreachable(val message: String) : SlackApiResult<Nothing>
}

data class SlackAccountsSnapshot(
    val accounts: List<SlackAccount>,
    val signInState: String,
)

class SlackApiClient(
    private val agent: ResidentAgentClient,
) {
    suspend fun listAccounts(): SlackApiResult<SlackAccountsSnapshot> =
        when (val res = agent.get("$ROOT/accounts")) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SlackApiResult.Error("Malformed Slack accounts response.")
                val accounts = json.arrayOrNull("accounts")?.objects()?.mapNotNull(::parseAccount).orEmpty()
                val signIn = json.nonBlankStringOrNull("signIn") ?: "available"
                SlackApiResult.Ok(SlackAccountsSnapshot(accounts, signIn))
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }

    suspend fun startOAuth(redirect: String = "standalone"): SlackApiResult<SlackOAuthStart> {
        val body = JsonWriter.obj { put("redirect", redirect) }
        return when (val res = agent.post("$ROOT/oauth/start", body, OAUTH_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SlackApiResult.Error("Malformed Slack OAuth response.")
                val url = json.nonBlankStringOrNull("authorizeUrl")
                    ?: return SlackApiResult.Error("Missing Slack authorization URL.")
                val state = json.nonBlankStringOrNull("state")
                    ?: return SlackApiResult.Error("Missing Slack OAuth state.")
                val expiresAt = json.longOrNull("expiresAt") ?: 0L
                SlackApiResult.Ok(SlackOAuthStart(url, state, expiresAt))
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun completeOAuth(code: String, state: String): SlackApiResult<SlackAccount> {
        val body = JsonWriter.obj {
            put("code", code)
            put("state", state)
        }
        return when (val res = agent.post("$ROOT/oauth/complete", body, OAUTH_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SlackApiResult.Error("Malformed Slack sign-in response.")
                val account = parseAccount(json)
                    ?: return SlackApiResult.Error("Incomplete Slack workspace profile.")
                SlackApiResult.Ok(account)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    private suspend fun postConfirmed(path: String, body: String): SlackApiResult<Unit> =
        when (val res = agent.post(path, body)) {
            is AgentHttpResult.Success -> if (res.json?.boolOrNull("ok") == true) {
                SlackApiResult.Ok(Unit)
            } else {
                SlackApiResult.Error("Slack did not confirm this change.")
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }

    suspend fun signOut(accountId: String): SlackApiResult<Unit> {
        val enc = UrlQueryCodec.encodeComponent(accountId)
        return postConfirmed("$ROOT/accounts/$enc/sign-out", "{}")
    }

    suspend fun listConversations(
        accountId: String,
        section: SlackSection = SlackSection.ALL,
        query: String = "",
    ): SlackApiResult<List<SlackConversation>> {
        val enc = UrlQueryCodec.encodeComponent(accountId)
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/accounts/$enc/conversations",
            listOf(
                "section" to section.wireValue,
                "query" to query.trim().takeIf { it.isNotEmpty() },
            ),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val json = res.json ?: return SlackApiResult.Error("Malformed conversations response.")
                val items = json.arrayOrNull("conversations")?.objects()?.mapNotNull(::parseConversation).orEmpty()
                SlackApiResult.Ok(items)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun getHistory(accountId: String, channelId: String): SlackApiResult<List<SlackMessage>> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val encCh = UrlQueryCodec.encodeComponent(channelId)
        return readMessages(agent.get("$ROOT/accounts/$encAcc/conversations/$encCh/history"))
    }

    suspend fun getReplies(accountId: String, channelId: String, threadTs: String): SlackApiResult<List<SlackMessage>> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val encCh = UrlQueryCodec.encodeComponent(channelId)
        val replies = linkedMapOf<String, SlackMessage>()
        var cursor: String? = null
        do {
            val res = agent.get(
                UrlQueryCodec.buildPathWithQuery(
                    "$ROOT/accounts/$encAcc/conversations/$encCh/replies",
                    listOf("thread" to threadTs, "cursor" to cursor),
                ),
            )
            when (val page = readMessages(res, threadTs)) {
                is SlackApiResult.Ok -> page.value.associateByTo(replies) { it.ts }
                else -> return page
            }
            cursor = (res as? AgentHttpResult.Success)?.json?.nonBlankStringOrNull("nextCursor")
        } while (cursor != null)
        return SlackApiResult.Ok(replies.values.sortedBy { it.ts.toDoubleOrNull() ?: 0.0 })
    }

    private fun readMessages(res: AgentHttpResult, threadTs: String? = null): SlackApiResult<List<SlackMessage>> {
        return when (res) {
            is AgentHttpResult.Success -> {
                val malformed = SlackApiResult.Error(if (threadTs == null) "Malformed history response." else "Malformed thread replies response.")
                val rows = res.json?.arrayOrNull("messages")?.items ?: return malformed
                val seen = mutableSetOf<String>()
                val messages = rows.map { row ->
                    if (row !is JsonObject) return malformed
                    val message = parseMessage(row) ?: return malformed
                    if (row.stringOrNull("ts") != message.ts || !seen.add(message.ts) ||
                        row.stringOrNull("user") == null || row.stringOrNull("userName") == null ||
                        row.stringOrNull("text") == null || row.boolOrNull("edited") == null || row.boolOrNull("own") == null ||
                        row.doubleOrNull("replyCount") != message.replyCount.toDouble() ||
                        row.arrayOrNull("reactions")?.items?.size != message.reactions.size
                    ) return malformed
                    if (threadTs != null && (message.ts != threadTs || "threadTs" in row.fields)) {
                        if (row.stringOrNull("threadTs") != threadTs) return malformed
                    }
                    message
                }
                SlackApiResult.Ok(messages.sortedBy { it.ts.toDoubleOrNull() ?: 0.0 })
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun markRead(accountId: String, channelId: String, ts: String): SlackApiResult<Unit> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val encCh = UrlQueryCodec.encodeComponent(channelId)
        val body = JsonWriter.obj { put("ts", ts) }
        return postConfirmed("$ROOT/accounts/$encAcc/conversations/$encCh/mark", body)
    }

    suspend fun setMuted(accountId: String, channelId: String, muted: Boolean): SlackApiResult<Unit> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val encCh = UrlQueryCodec.encodeComponent(channelId)
        val body = JsonWriter.obj { put("muted", muted) }
        return postConfirmed("$ROOT/accounts/$encAcc/conversations/$encCh/mute", body)
    }

    suspend fun sendMessage(
        accountId: String,
        channelId: String,
        text: String,
        threadTs: String? = null,
    ): SlackApiResult<String> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val body = JsonWriter.obj {
            put("channel", channelId)
            put("text", text)
            if (!threadTs.isNullOrBlank()) {
                put("threadTs", threadTs)
                put("broadcast", false)
            }
        }
        return when (val res = agent.post("$ROOT/accounts/$encAcc/messages", body)) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val ts = json?.nonBlankStringOrNull("ts")
                when {
                    json?.stringOrNull("kind") == "sent" && ts != null -> SlackApiResult.Ok(ts)
                    json?.stringOrNull("kind") == "not_sent" -> SlackApiResult.Error("Slack could not send this message.")
                    else -> SlackApiResult.Error("Slack did not confirm delivery. Check the conversation before trying again.")
                }
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun editMessage(
        accountId: String,
        channelId: String,
        ts: String,
        text: String,
    ): SlackApiResult<Unit> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val body = JsonWriter.obj {
            put("channel", channelId)
            put("ts", ts)
            put("text", text)
        }
        return postConfirmed("$ROOT/accounts/$encAcc/messages/edit", body)
    }

    suspend fun deleteMessage(
        accountId: String,
        channelId: String,
        ts: String,
    ): SlackApiResult<Unit> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val body = JsonWriter.obj {
            put("channel", channelId)
            put("ts", ts)
        }
        return postConfirmed("$ROOT/accounts/$encAcc/messages/delete", body)
    }

    suspend fun uploadFile(
        accountId: String,
        channelId: String,
        upload: SlackPendingUpload,
        comment: String? = null,
        threadTs: String? = null,
    ): SlackApiResult<SlackUploadedFile> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val encCh = UrlQueryCodec.encodeComponent(channelId)
        val body = JsonWriter.obj {
            put("base64", Base64.getEncoder().encodeToString(upload.bytes))
            put("fileName", upload.fileName)
            put("mimeType", upload.mimeType)
            comment?.trim()?.takeIf { it.isNotEmpty() }?.let { put("comment", it) }
            threadTs?.trim()?.takeIf { it.isNotEmpty() }?.let { put("threadTs", it) }
        }
        return when (val res = agent.post("$ROOT/accounts/$encAcc/channels/$encCh/files", body, UPLOAD_TIMEOUT_MS)) {
            is AgentHttpResult.Success -> {
                val json = res.json
                val fileId = json?.nonBlankStringOrNull("fileId")
                if (json == null || fileId == null || json.boolOrNull("ok") != true ||
                    json.stringOrNull("channelId") != channelId ||
                    json.nonBlankStringOrNull("threadTs") != threadTs?.trim()?.takeIf { it.isNotEmpty() } ||
                    json.intOrNull("size") != upload.sizeBytes
                ) {
                    return SlackApiResult.Error("Slack did not confirm this upload. Check the conversation before trying again.")
                }
                SlackApiResult.Ok(
                    SlackUploadedFile(
                        fileId = fileId,
                        fileName = json.nonBlankStringOrNull("fileName") ?: upload.fileName,
                        mimeType = json.nonBlankStringOrNull("mimeType") ?: upload.mimeType,
                        size = upload.sizeBytes,
                        channelId = channelId,
                        threadTs = threadTs,
                    ),
                )
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun toggleReaction(
        accountId: String,
        channelId: String,
        ts: String,
        name: String,
        add: Boolean,
    ): SlackApiResult<Unit> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val body = JsonWriter.obj {
            put("channel", channelId)
            put("ts", ts)
            put("name", name)
            put("add", add)
        }
        return postConfirmed("$ROOT/accounts/$encAcc/reactions", body)
    }

    suspend fun search(accountId: String, query: String): SlackApiResult<List<SlackSearchMatch>> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/accounts/$encAcc/search",
            listOf("query" to query.trim()),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val malformed = SlackApiResult.Error("Malformed Slack search response.")
                val rows = res.json?.arrayOrNull("matches")?.items ?: return malformed
                val seen = mutableSetOf<Pair<String, String>>()
                val matches = rows.map { row ->
                    if (row !is JsonObject) return malformed
                    val match = parseSearchMatch(row) ?: return malformed
                    if (!seen.add(match.channel to match.ts)) return malformed
                    match
                }
                SlackApiResult.Ok(matches)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun findUsers(accountId: String, query: String): SlackApiResult<List<SlackUser>> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val path = UrlQueryCodec.buildPathWithQuery(
            "$ROOT/accounts/$encAcc/users",
            listOf("query" to query.trim()),
        )
        return when (val res = agent.get(path)) {
            is AgentHttpResult.Success -> {
                val malformed = SlackApiResult.Error("Malformed Slack users response.")
                val rows = res.json?.arrayOrNull("users")?.items ?: return malformed
                val seen = mutableSetOf<String>()
                val users = rows.map { row ->
                    if (row !is JsonObject) return malformed
                    val user = parseUser(row) ?: return malformed
                    if (!seen.add(user.id)) return malformed
                    user
                }
                SlackApiResult.Ok(users)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun openDirect(accountId: String, userId: String): SlackApiResult<String> {
        val encAcc = UrlQueryCodec.encodeComponent(accountId)
        val body = JsonWriter.obj { put("user", userId) }
        return when (val res = agent.post("$ROOT/accounts/$encAcc/direct", body)) {
            is AgentHttpResult.Success -> {
                val channel = res.json?.nonBlankStringOrNull("channel")
                    ?: return SlackApiResult.Error("Could not open direct message channel.")
                SlackApiResult.Ok(channel)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun listDrafts(): SlackApiResult<List<SlackDraft>> =
        when (val res = agent.get("$ROOT/drafts")) {
            is AgentHttpResult.Success -> {
                val drafts = res.json?.arrayOrNull("drafts")?.objects()?.mapNotNull(::parseDraft).orEmpty()
                SlackApiResult.Ok(drafts)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }

    suspend fun decideDraft(expected: SlackDraft, approve: Boolean): SlackApiResult<Unit> {
        val enc = UrlQueryCodec.encodeComponent(expected.id)
        val decision = if (approve) "approve" else "decline"
        val body = if (approve) JsonWriter.obj { put("revision", expected.revision) } else "{}"
        return when (val res = agent.post("$ROOT/drafts/$enc/$decision", body)) {
            is AgentHttpResult.Success -> {
                val receipt = res.json
                val phase = if (approve) "sent" else "declined"
                if (receipt == null || receipt.stringOrNull("id") != expected.id ||
                    receipt.stringOrNull("accountId") != expected.accountId || receipt.stringOrNull("channel") != expected.channel ||
                    receipt.intOrNull("revision") != expected.revision || receipt.stringOrNull("phase") != phase ||
                    (approve && receipt.nonBlankStringOrNull("ts") == null)
                ) {
                    return SlackApiResult.Error("Slack did not confirm this decision. Check the channel before trying again.")
                }
                SlackApiResult.Ok(Unit)
            }
            is AgentHttpResult.HttpError -> SlackApiResult.Error(res.message, res.code)
            is AgentHttpResult.Unreachable -> SlackApiResult.Unreachable(res.reason)
        }
    }

    suspend fun setFront(accountId: String?, channelId: String?): SlackApiResult<Unit> {
        val body = JsonWriter.obj {
            putIfNotNull("accountId", accountId)
            putIfNotNull("channel", channelId)
        }
        return postConfirmed("$ROOT/front", body)
    }

    suspend fun requestReplyDraft(
        conversation: SlackConversation,
        messages: List<SlackMessage>,
        directory: Map<String, SlackUser>,
    ): ReplyDraftResult {
        val turns = messages.map { msg ->
            ReplyDraftTurn(
                direction = if (msg.own) "out" else "in",
                dateEpochMs = msg.epochMs,
                body = SlackTextFormatter.formatMessageText(msg.text, directory),
            )
        }
        return agent.requestReplyDraft(
            participant = SlackTextFormatter.formatTitle(conversation, directory),
            messages = turns,
            truncated = messages.size > 20,
        )
    }

    companion object {
        const val ROOT = "/api/slack"
        const val OAUTH_TIMEOUT_MS = 20_000L
        const val UPLOAD_TIMEOUT_MS = 30_000L

        internal fun parseAccount(json: JsonObject): SlackAccount? {
            val accountId = json.nonBlankStringOrNull("accountId") ?: return null
            val teamId = json.nonBlankStringOrNull("teamId") ?: accountId
            val teamName = json.nonBlankStringOrNull("teamName") ?: teamId
            val userId = json.nonBlankStringOrNull("userId").orEmpty()
            val userName = json.nonBlankStringOrNull("userName").orEmpty()
            return SlackAccount(accountId, teamId, teamName, userId, userName)
        }

        internal fun extractAvatarUrl(json: JsonObject, vararg keys: String): String? {
            for (key in keys) {
                SlackAvatarResolver.safeAvatarUrl(json.nonBlankStringOrNull(key))?.let { return it }
            }
            val profile = json.objectOrNull("profile")
            if (profile != null) {
                for (key in keys) {
                    SlackAvatarResolver.safeAvatarUrl(profile.nonBlankStringOrNull(key))?.let { return it }
                }
            }
            return null
        }

        internal fun parseConversation(json: JsonObject): SlackConversation? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val name = json.stringOrNull("name").orEmpty().ifBlank { id }
            val title = json.stringOrNull("title").orEmpty().ifBlank { name }
            return SlackConversation(
                id = id,
                kind = json.nonBlankStringOrNull("kind") ?: "channel",
                name = name,
                title = title,
                topic = json.nonBlankStringOrNull("topic"),
                peer = json.nonBlankStringOrNull("peer") ?: json.nonBlankStringOrNull("user"),
                peerImage = extractAvatarUrl(json, "peerImage", "userImage", "image", "picture", "avatar", "image_72", "image_48"),
                latestTs = json.stringOrNull("latestTs").orEmpty(),
                lastRead = json.stringOrNull("lastRead").orEmpty(),
                unread = (json.intOrNull("unread") ?: 0).coerceAtLeast(0),
                mentions = (json.intOrNull("mentions") ?: 0).coerceAtLeast(0),
                threadReplies = (json.intOrNull("threadReplies") ?: 0).coerceAtLeast(0),
                muted = json.boolOrNull("muted") ?: false,
            )
        }

        internal fun parseMessage(json: JsonObject): SlackMessage? {
            val ts = json.nonBlankStringOrNull("ts") ?: return null
            val reactions = json.arrayOrNull("reactions")?.objects()?.mapNotNull { item ->
                val name = item.nonBlankStringOrNull("name") ?: return@mapNotNull null
                SlackReaction(
                    name = name,
                    count = (item.intOrNull("count") ?: 1).coerceAtLeast(1),
                    mine = item.boolOrNull("mine") ?: false,
                )
            }.orEmpty()
            val files = json.arrayOrNull("files")?.objects()?.mapNotNull { item ->
                val id = item.nonBlankStringOrNull("id") ?: return@mapNotNull null
                val name = item.stringOrNull("name").orEmpty().ifBlank { item.stringOrNull("title").orEmpty() }
                SlackFile(
                    id = id,
                    name = name.ifBlank { "File" },
                    title = item.nonBlankStringOrNull("title"),
                    mimeType = item.nonBlankStringOrNull("mimeType"),
                    size = (item.intOrNull("size") ?: 0).coerceAtLeast(0),
                )
            }.orEmpty()
            return SlackMessage(
                ts = ts,
                user = json.stringOrNull("user").orEmpty(),
                userName = json.nonBlankStringOrNull("userName") ?: json.stringOrNull("user").orEmpty().ifBlank { "Member" },
                userImage = extractAvatarUrl(json, "userImage", "image", "picture", "avatar", "image_72", "image_48"),
                text = json.stringOrNull("text").orEmpty(),
                threadTs = json.nonBlankStringOrNull("threadTs"),
                replyCount = (json.intOrNull("replyCount") ?: 0).coerceAtLeast(0),
                latestReply = json.nonBlankStringOrNull("latestReply"),
                reactions = reactions,
                files = files,
                edited = json.boolOrNull("edited") ?: false,
                own = json.boolOrNull("own") ?: false,
            )
        }

        internal fun parseUser(json: JsonObject): SlackUser? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val name = json.stringOrNull("name").orEmpty()
            val realName = json.stringOrNull("realName").orEmpty().ifBlank { name }
            val image = extractAvatarUrl(json, "image", "userImage", "picture", "avatar", "image_72", "image_48")
            return SlackUser(id = id, name = name, realName = realName, image = image)
        }

        internal fun parseSearchMatch(json: JsonObject): SlackSearchMatch? {
            val channel = json.nonBlankStringOrNull("channel") ?: return null
            val ts = json.nonBlankStringOrNull("ts") ?: return null
            return SlackSearchMatch(
                channel = channel,
                channelName = json.nonBlankStringOrNull("channelName") ?: channel,
                ts = ts,
                user = json.stringOrNull("user").orEmpty(),
                userName = json.nonBlankStringOrNull("userName")
                    ?: SlackTextFormatter.knownSystemUserName(json.stringOrNull("user")) ?: "Member",
                text = json.stringOrNull("text").orEmpty(),
            )
        }

        internal fun parseDraft(json: JsonObject): SlackDraft? {
            val id = json.nonBlankStringOrNull("id") ?: return null
            val accountId = json.nonBlankStringOrNull("accountId") ?: return null
            val channel = json.nonBlankStringOrNull("channel") ?: return null
            val text = json.stringOrNull("text").orEmpty()
            val rawDestination = json.nonBlankStringOrNull("destination") ?: channel
            return SlackDraft(
                id = id,
                accountId = accountId,
                teamName = json.nonBlankStringOrNull("teamName") ?: accountId,
                channel = channel,
                destination = SlackTextFormatter.knownSystemUserName(rawDestination) ?: rawDestination,
                text = text,
                revision = json.intOrNull("revision") ?: 1,
                phase = json.nonBlankStringOrNull("phase") ?: "open",
            )
        }
    }
}
