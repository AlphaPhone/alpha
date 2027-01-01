package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaGoogleConnect
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec

internal sealed interface MailJson {
    data class Obj(val map: Map<String, MailJson>) : MailJson
    data class Arr(val items: List<MailJson>) : MailJson
    data class Str(val value: String) : MailJson
    data class Num(val raw: String) : MailJson {
        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun asInt(): Int? = raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }
    data class Bool(val value: Boolean) : MailJson
    data object Null : MailJson
}

internal object MailJsonParser {
    fun parse(input: String?): MailJson? {
        if (input.isNullOrBlank()) return null
        val cursor = Cursor(input)
        val value = cursor.readValue() ?: return null
        cursor.skipWs()
        return if (cursor.pos == input.length) value else null
    }

    private class Cursor(private val s: String) {
        var pos: Int = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos += 1
        }

        fun readValue(): MailJson? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObj()
                '[' -> readArr()
                '"' -> readStr()?.let { MailJson.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; MailJson.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; MailJson.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; MailJson.Null } else null
                '-', in '0'..'9' -> readNum()
                else -> null
            }
        }

        private fun readObj(): MailJson.Obj? {
            pos += 1
            val map = LinkedHashMap<String, MailJson>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos += 1
                return MailJson.Obj(map)
            }
            while (pos < s.length) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') return null
                val key = readStr() ?: return null
                skipWs()
                if (pos >= s.length || s[pos] != ':') return null
                pos += 1
                val value = readValue() ?: return null
                if (map.put(key, value) != null) return null
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    '}' -> { pos += 1; return MailJson.Obj(map) }
                    else -> return null
                }
            }
            return null
        }

        private fun readArr(): MailJson.Arr? {
            pos += 1
            val out = ArrayList<MailJson>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos += 1
                return MailJson.Arr(out)
            }
            while (pos < s.length) {
                val value = readValue() ?: return null
                out += value
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    ']' -> { pos += 1; return MailJson.Arr(out) }
                    else -> return null
                }
            }
            return null
        }

        private fun readStr(): String? {
            if (pos >= s.length || s[pos] != '"') return null
            pos += 1
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos]
                if (ch == '"') {
                    pos += 1
                    return sb.toString()
                }
                if (ch == '\\') {
                    pos += 1
                    if (pos >= s.length) return null
                    when (val esc = s[pos]) {
                        '"', '\\', '/' -> { sb.append(esc); pos += 1 }
                        'b' -> { sb.append('\b'); pos += 1 }
                        'f' -> { sb.append('\u000C'); pos += 1 }
                        'n' -> { sb.append('\n'); pos += 1 }
                        'r' -> { sb.append('\r'); pos += 1 }
                        't' -> { sb.append('\t'); pos += 1 }
                        'u' -> {
                            if (pos + 4 >= s.length) return null
                            val hex = s.substring(pos + 1, pos + 5).toIntOrNull(16) ?: return null
                            sb.append(hex.toChar())
                            pos += 5
                        }
                        else -> return null
                    }
                } else {
                    sb.append(ch)
                    pos += 1
                }
            }
            return null
        }

        private fun readNum(): MailJson.Num? {
            val start = pos
            if (s[pos] == '-') pos += 1
            var digits = 0
            while (pos < s.length && s[pos] in '0'..'9') {
                pos += 1
                digits += 1
            }
            if (digits == 0) return null
            if (pos < s.length && s[pos] == '.') {
                pos += 1
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos += 1
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos += 1
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            return MailJson.Num(s.substring(start, pos))
        }
    }
}

private fun MailJson.Obj.str(key: String): String? = (map[key] as? MailJson.Str)?.value
private fun MailJson.Obj.bool(key: String): Boolean? = (map[key] as? MailJson.Bool)?.value
private fun MailJson.Obj.long(key: String): Long? = (map[key] as? MailJson.Num)?.asLong()
private fun MailJson.Obj.obj(key: String): MailJson.Obj? = map[key] as? MailJson.Obj
private fun MailJson.Obj.arr(key: String): List<MailJson> = (map[key] as? MailJson.Arr)?.items.orEmpty()
private fun MailJson.Obj.strList(key: String): List<String> = arr(key).mapNotNull { (it as? MailJson.Str)?.value }

data class MailSearchPage(
    val messages: List<MailSummary>,
    val nextPageToken: String?,
    val mailboxHistoryId: String?,
)

data class MailOperationReceipt(
    val requestId: String,
    val kind: String,
    val reviewDigest: String,
    val state: String,
)

object InboxJsonCodec {
    fun encodeQueryMap(params: Map<String, String>): String {
        if (params.isEmpty()) return "{}"
        return params.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
            """"${BinderJsonCodec.escape(k)}":"${BinderJsonCodec.escape(v)}""""
        }
    }

    // spec/app/account/google.md, "A readback replaces the accounts, says when one allows less than before, and forgets the mail of every account no longer listed or no longer readable"
    fun parseAccounts(json: String?, single: Boolean = false): List<GoogleMailAccount>? {
        fun MailJson.Obj.failed() = bool("ok") == false || bool("success") == false ||
            ("error" in map && map["error"] != MailJson.Null)
        val parsed = MailJsonParser.parse(json) ?: return null
        if (parsed is MailJson.Obj && parsed.failed()) return null
        val data = (parsed as? MailJson.Obj)?.map?.get("data") ?: parsed
        if (data is MailJson.Obj && data.failed()) return null
        val rows = when {
            single && data is MailJson.Obj -> {
                if (data.bool("connected") == false) return emptyList()
                listOf(data)
            }
            data is MailJson.Arr -> data.items
            data is MailJson.Obj -> ((data.map["accounts"] ?: data.map["connections"]) as? MailJson.Arr)?.items
            else -> null
        } ?: return null
        val ids = HashSet<String>()
        return rows.mapNotNull { item ->
            val row = item as? MailJson.Obj ?: return null
            val id = row.str("connectionId") ?: return null
            if (!id.matches(Regex("[A-Za-z0-9_-]{1,256}")) || !ids.add(id) || row.failed()) return null
            val connected = row.bool("connected") ?: return null
            if (!connected) return@mapNotNull null
            if ("configured" in row.map && row.bool("configured") == null ||
                "provider" in row.map && row.str("provider") == null ||
                "side" in row.map && row.str("side") == null
            ) return null
            val caps = row.map["grantedCapabilities"] as? MailJson.Arr ?: return null
            if (caps.items.any { it !is MailJson.Str || it.value.isBlank() }) return null
            parseAccountObj(row)?.takeIf { it.connected }
        }
    }

    fun parseConnectAuthUrl(json: String?): String? {
        val obj = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        val url = obj.str("authUrl")?.trim() ?: return null
        return url.takeIf { it.startsWith("https://", ignoreCase = true) }
    }

    fun parseSearchPage(json: String?): MailSearchPage? {
        val obj = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        val messages = obj.arr("messages").mapNotNull { parseCard(it as? MailJson.Obj) }
        if (messages.distinctBy { it.id }.size != messages.size) return null
        return MailSearchPage(
            messages = messages,
            nextPageToken = obj.str("nextPageToken")?.takeIf { it.isNotBlank() },
            mailboxHistoryId = obj.str("mailboxHistoryId")?.takeIf { it.isNotBlank() },
        )
    }

    fun parseSingleMessage(json: String?): MailFullMessage? {
        val obj = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        return parseFullMessageObj(obj)
    }

    fun parseThreadMessages(json: String?): List<MailFullMessage> {
        val obj = MailJsonParser.parse(json) as? MailJson.Obj ?: return emptyList()
        val list = obj.arr("messages").mapNotNull { parseFullMessageObj(it as? MailJson.Obj) }
        if (list.isNotEmpty()) return list
        return listOfNotNull(parseFullMessageObj(obj))
    }

    fun parseDownloadedAttachment(json: String?): DownloadedAttachment? {
        val root = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        val obj = root.obj("attachment") ?: root
        val dataBase64 = obj.str("dataBase64")?.takeIf { it.isNotBlank() } ?: return null
        val partId = obj.str("partId")?.takeIf { it.isNotBlank() } ?: ""
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: "attachment"
        val mimeType = obj.str("mimeType")?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val sizeBytes = obj.long("size") ?: 0L
        return DownloadedAttachment(
            partId = partId,
            name = name,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            dataBase64 = dataBase64,
        )
    }

    fun parseDraftsPage(json: String?): MailSearchPage? {
        val obj = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        val drafts = obj.arr("drafts").mapNotNull { parseDraftCard(it as? MailJson.Obj) }
        if (drafts.distinctBy { it.id }.size != drafts.size) return null
        return MailSearchPage(
            messages = drafts,
            nextPageToken = obj.str("nextPageToken")?.takeIf { it.isNotBlank() },
            mailboxHistoryId = null,
        )
    }

    fun parseDraftDetail(json: String?): GmailDraftDetail? {
        val root = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        val draftId = root.str("draftId")?.takeIf { it.isNotBlank() }
            ?: root.str("id")?.takeIf { it.isNotBlank() }
            ?: return null
        val content = root.obj("content") ?: root
        val mode = when (content.str("mode")?.lowercase()) {
            "reply" -> ComposeMode.REPLY
            "reply-all" -> ComposeMode.REPLY_ALL
            "forward" -> ComposeMode.FORWARD
            else -> ComposeMode.COMPOSE
        }
        return GmailDraftDetail(
            draftId = draftId,
            messageId = root.str("messageId")?.takeIf { it.isNotBlank() },
            providerDigest = root.str("providerDigest")?.takeIf { it.isNotBlank() },
            mode = mode,
            to = content.strList("to"),
            cc = content.strList("cc"),
            bcc = content.strList("bcc"),
            subject = content.str("subject").orEmpty(),
            bodyText = content.str("bodyText") ?: content.str("text") ?: "",
            replyMessageId = content.str("replyMessageId")?.takeIf { it.isNotBlank() },
            threaded = content.bool("threaded") == true,
        )
    }

    private val reviewDigest = Regex("[a-f0-9]{64}")

    fun parseOperationReceipt(json: String?): MailOperationReceipt? {
        val root = MailJsonParser.parse(json) as? MailJson.Obj ?: return null
        if (root.map["version"] != MailJson.Num("1") || root.bool("providerExactlyOnce") != false) return null
        val receipt = root.obj("receipt") ?: return null
        val requestId = receipt.str("requestId") ?: return null
        val kind = receipt.str("kind") ?: return null
        val state = receipt.str("state") ?: return null
        val digest = receipt.str("reviewDigest")?.takeIf(reviewDigest::matches) ?: return null
        when (state) {
            "succeeded" -> if (receipt.obj("providerResult") == null) return null
            "prepared", "dispatched", "rejected", "outcome-unknown" -> if (receipt.map["providerResult"] != MailJson.Null) return null
            else -> return null
        }
        return MailOperationReceipt(
            requestId = requestId,
            kind = kind,
            reviewDigest = digest,
            state = state,
        )
    }

    fun parseForwardedAttachmentsReview(json: String?): List<MailAttachment> {
        val root = MailJsonParser.parse(json) as? MailJson.Obj ?: return emptyList()
        return root.obj("review")?.arr("forwardedAttachments").orEmpty().mapNotNull { parseAttachment(it as? MailJson.Obj) }
    }

    val DEFAULT_GOOGLE_CAPABILITIES: List<String> = listOf(
        "google.basic_identity",
        "google.calendar.read",
        "google.calendar.write",
        "google.gmail.triage",
        "google.gmail.mailbox",
        "google.gmail.manage",
        "google.gmail.drafts",
        "google.gmail.send",
    )

    fun encodeConnectInitiateBody(): String {
        val redirectUrl = AlphaGoogleConnect.newReturnUrl()
        val capsJson = DEFAULT_GOOGLE_CAPABILITIES.joinToString(",") { "\"$it\"" }
        return """{"capabilities":[$capsJson],"redirectUrl":"${BinderJsonCodec.escape(redirectUrl)}"}"""
    }

    fun encodeRelabelPrepareBody(
        grantId: String,
        requestId: String,
        kind: String,
        messageId: String,
        expectedHistoryId: String,
    ): String = """{"grantId":"${BinderJsonCodec.escape(grantId)}","requestId":"${BinderJsonCodec.escape(requestId)}","proposal":{"kind":"${BinderJsonCodec.escape(kind)}","messageId":"${BinderJsonCodec.escape(messageId)}","expectedHistoryId":"${BinderJsonCodec.escape(expectedHistoryId)}"}}"""

    fun encodeRelabelDispatchBody(
        grantId: String,
        reviewDigest: String,
        kind: String,
        messageId: String,
        expectedHistoryId: String,
    ): String = """{"grantId":"${BinderJsonCodec.escape(grantId)}","reviewDigest":"${BinderJsonCodec.escape(reviewDigest)}","proposal":{"kind":"${BinderJsonCodec.escape(kind)}","messageId":"${BinderJsonCodec.escape(messageId)}","expectedHistoryId":"${BinderJsonCodec.escape(expectedHistoryId)}"}}"""

    fun encodeSendProposal(
        mode: ComposeMode,
        to: List<String>,
        cc: List<String>,
        bcc: List<String>,
        subject: String,
        bodyText: String,
        replyMessageId: String?,
        draftId: String? = null,
        expectedDigest: String? = null,
        forwardAttachments: ForwardAttachments? = null,
    ): String = buildString {
        append("""{"kind":"send","mode":"${mode.wire}"""")
        append(""","to":[${encodeStringArray(to)}]""")
        append(""","cc":[${encodeStringArray(cc)}]""")
        append(""","bcc":[${encodeStringArray(bcc)}]""")
        append(""","subject":"${BinderJsonCodec.escape(subject)}"""")
        append(""","bodyText":"${BinderJsonCodec.escape(bodyText)}"""")
        if (!replyMessageId.isNullOrBlank()) {
            append(""","replyMessageId":"${BinderJsonCodec.escape(replyMessageId)}"""")
        }
        if (!draftId.isNullOrBlank() && !expectedDigest.isNullOrBlank()) {
            append(""","draftId":"${BinderJsonCodec.escape(draftId)}"""")
            append(""","expectedDigest":"${BinderJsonCodec.escape(expectedDigest)}"""")
        }
        if (forwardAttachments != null) {
            append(""","forwardAttachments":{"messageId":"${BinderJsonCodec.escape(forwardAttachments.messageId)}"""")
            append(""","historyId":"${BinderJsonCodec.escape(forwardAttachments.historyId)}"""")
            append(""","partIds":[${encodeStringArray(forwardAttachments.attachments.map { it.partId })}]}""")
        }
        append('}')
    }

    fun encodeOperationPrepareEnvelope(grantId: String, requestId: String, proposalJson: String): String =
        """{"grantId":"${BinderJsonCodec.escape(grantId)}","requestId":"${BinderJsonCodec.escape(requestId)}","proposal":$proposalJson}"""

    fun encodeOperationDispatchEnvelope(
        grantId: String,
        reviewDigest: String,
        proposalJson: String,
    ): String =
        """{"grantId":"${BinderJsonCodec.escape(grantId)}","reviewDigest":"${BinderJsonCodec.escape(reviewDigest)}","proposal":$proposalJson}"""

    fun encodeStringList(items: List<String>): String = "[${encodeStringArray(items)}]"

    fun decodeStringList(raw: String?): List<String> {
        val arr = MailJsonParser.parse(raw) as? MailJson.Arr ?: return emptyList()
        return arr.items.mapNotNull { (it as? MailJson.Str)?.value }
    }

    fun encodeAttachments(items: List<MailAttachment>): String {
        if (items.isEmpty()) return "[]"
        return items.joinToString(prefix = "[", postfix = "]") { att ->
            """{"partId":"${BinderJsonCodec.escape(att.partId)}","name":"${BinderJsonCodec.escape(att.name)}","mimeType":"${BinderJsonCodec.escape(att.mimeType)}","size":${att.sizeBytes}}"""
        }
    }

    fun decodeAttachments(raw: String?): List<MailAttachment> {
        val arr = MailJsonParser.parse(raw) as? MailJson.Arr ?: return emptyList()
        return arr.items.mapNotNull { parseAttachment(it as? MailJson.Obj) }
    }

    private fun parseAccountObj(obj: MailJson.Obj?): GoogleMailAccount? {
        if (obj == null) return null
        val connected = obj.bool("connected") ?: false
        if (!connected) return null
        val connectionId = obj.str("connectionId")?.takeIf { it.isNotBlank() } ?: return null
        val email = obj.obj("identity")?.str("email")?.takeIf { it.isNotBlank() }
            ?: obj.str("email")?.takeIf { it.isNotBlank() }
            ?: connectionId
        return GoogleMailAccount(
            connectionId = connectionId,
            email = email,
            connected = ("configured" !in obj.map || obj.bool("configured") == true) &&
                ("provider" !in obj.map || obj.str("provider") == "google") &&
                ("side" !in obj.map || obj.str("side") == "owner"),
            capabilities = obj.strList("grantedCapabilities"),
            linkedAt = obj.str("linkedAt"),
        )
    }

    private fun parseCard(obj: MailJson.Obj?): MailSummary? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val labels = obj.strList("labels")
        val isUnread = obj.bool("isUnread") ?: labels.contains("UNREAD")
        val isStarred = labels.contains("STARRED")
        val historyId = obj.obj("metadata")?.str("historyId") ?: obj.str("historyId")
        return MailSummary(
            id = id,
            threadId = obj.str("threadId")?.takeIf { it.isNotBlank() } ?: id,
            subject = obj.str("subject")?.ifBlank { "(No subject)" } ?: "(No subject)",
            from = obj.str("from") ?: "Unknown",
            to = obj.strList("to"),
            cc = obj.strList("cc"),
            snippet = obj.str("snippet") ?: "",
            receivedAt = obj.str("receivedAt") ?: "",
            labels = labels,
            isUnread = isUnread,
            isStarred = isStarred,
            hasAttachments = obj.bool("hasAttachments") ?: false,
            historyId = historyId?.takeIf { it.isNotBlank() },
            draftId = obj.str("draftId")?.takeIf { it.isNotBlank() },
            replyAddress = if ("replyTo" in obj.map) obj.str("replyTo")?.let(MailTextUtils::extractEmailAddress)
                else MailTextUtils.extractEmailAddress(obj.str("from").orEmpty()),
        )
    }

    private fun parseDraftCard(obj: MailJson.Obj?): MailSummary? {
        if (obj == null) return null
        val draftId = obj.str("draftId")?.takeIf { it.isNotBlank() }
            ?: obj.str("id")?.takeIf { it.isNotBlank() }
            ?: return null
        val messageId = obj.str("messageId")?.takeIf { it.isNotBlank() } ?: draftId
        val toList = obj.strList("to")
        val fromLabel = if (toList.isNotEmpty()) {
            "To ${toList.joinToString(", ")}"
        } else {
            "Draft"
        }
        return MailSummary(
            id = messageId,
            threadId = messageId,
            subject = obj.str("subject")?.ifBlank { "(No subject)" } ?: "(No subject)",
            from = fromLabel,
            to = toList,
            cc = emptyList(),
            snippet = obj.str("snippet").orEmpty(),
            receivedAt = obj.str("updatedAt").orEmpty(),
            labels = listOf("DRAFT"),
            isUnread = false,
            isStarred = false,
            hasAttachments = false,
            historyId = null,
            draftId = draftId,
        )
    }

    private fun parseFullMessageObj(obj: MailJson.Obj?): MailFullMessage? {
        if (obj == null) return null
        val card = parseCard(obj.obj("message") ?: obj) ?: return null
        val attachments = obj.arr("attachments").mapNotNull { parseAttachment(it as? MailJson.Obj) }
        val rawBody = obj.str("bodyText") ?: obj.str("body")
        val rawHtml = obj.str("bodyHtml")?.takeIf { it.isNotBlank() }
            ?: obj.str("htmlBody")?.takeIf { it.isNotBlank() }
        val text = MailTextUtils.formatReadableBody(rawBody.orEmpty(), rawHtml)
        return MailFullMessage(
            summary = card.copy(
                hasAttachments = card.hasAttachments || attachments.isNotEmpty(),
            ),
            bodyText = text,
            bodyHtml = rawHtml,
            attachments = attachments,
            previewOnly = rawBody == null && text.isBlank() && attachments.isEmpty() &&
                MailRemoteImageParser.extractRemoteImages(rawHtml).isEmpty(),
        )
    }

    private fun parseAttachment(obj: MailJson.Obj?): MailAttachment? {
        if (obj == null) return null
        val partId = obj.str("partId")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: "Attachment"
        return MailAttachment(
            partId = partId,
            name = name,
            mimeType = obj.str("mimeType") ?: "application/octet-stream",
            sizeBytes = obj.long("size") ?: 0L,
        )
    }

    private fun encodeStringArray(items: List<String>): String =
        items.joinToString(",") { "\"${BinderJsonCodec.escape(it)}\"" }
}
