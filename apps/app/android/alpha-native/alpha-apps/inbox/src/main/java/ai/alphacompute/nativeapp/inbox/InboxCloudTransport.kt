package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.requestPlatformCloud
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import org.json.JSONObject
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object AlphaCloudBrokerContract {
    const val CORE_PACKAGE = AlphaBinderContract.CORE_PACKAGE
    const val ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
    const val MAX_BYTES = 8 * 1024 * 1024

    const val DEFAULT_TIMEOUT_MS = 12_000L
    const val ATTACHMENT_TIMEOUT_MS = 25_000L

    const val PATH_GOOGLE_STATUS = "/api/v1/eliza/google/status"
    const val PATH_GOOGLE_ACCOUNTS = "/api/v1/eliza/google/accounts"
    const val PATH_GOOGLE_CONNECT = "/api/v1/eliza/google/connect/initiate"
    const val PATH_GMAIL_SEARCH = "/api/v1/eliza/google/gmail/search"
    const val PATH_GMAIL_READ = "/api/v1/eliza/google/gmail/read"
    const val PATH_GMAIL_THREAD = "/api/v1/eliza/google/gmail/inbox-v1/thread"
    const val PATH_GMAIL_ATTACHMENT = "/api/v1/eliza/google/gmail/inbox-v1/attachment"
    const val PATH_GMAIL_DRAFTS = "/api/v1/eliza/google/gmail/inbox-v1/drafts"
    const val PATH_GMAIL_DRAFT = "/api/v1/eliza/google/gmail/inbox-v1/draft"
    const val PATH_GMAIL_OPERATIONS = "/api/v1/eliza/google/gmail/inbox-v1/operations"

    fun operationPath(requestId: String): String {
        val encoded = URLEncoder.encode(requestId, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "$PATH_GMAIL_OPERATIONS/$encoded"
    }

    fun dispatchOperationPath(requestId: String): String = "${operationPath(requestId)}/dispatch"
}

data class CloudRequestFrame(
    val callId: String,
    val method: String,
    val path: String,
    val queryParams: Map<String, String> = emptyMap(),
    val bodyJson: String? = null,
    val headersJson: String = """{"content-type":"application/json"}""",
)

data class CloudResponseFrame(
    val callId: String,
    val status: Int,
    val bodyJson: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
) {
    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299

    private fun envelopeField(field: String): String? {
        val envelope = MailJsonParser.parse(bodyJson) as? MailJson.Obj ?: return null
        return (envelope.map[field] as? MailJson.Str)?.value
    }

    val isReauthError: Boolean
        get() {
            if (status == 401 || status == 403 ||
                errorCode == "sign-in-required" || errorCode == "mail-lease-upgrade-required" ||
                errorCode?.contains("reauth", ignoreCase = true) == true
            ) return true
            // An error envelope can have a successful transport status. A quoted error in an email is just text.
            val denied = "google_reauth_required"
            return bodyJson.contains(denied, ignoreCase = true) &&
                envelopeField("error").equals(denied, ignoreCase = true)
        }

    private val lacksCapability: Boolean
        get() = status == 403 && errorCode == null && envelopeField("error") == "access_denied" &&
            envelopeField("reason") == "capability_missing"

    internal fun labelFailure(): CloudCallResult<Nothing>? = when {
        status == 0 && errorCode == "reauth-required" && bodyJson.isBlank() ->
            CloudCallResult.Failed("Sign in to Alpha to change mail.")
        lacksCapability -> CloudCallResult.Failed("This account cannot change mail.")
        isReauthError -> CloudCallResult.ReauthRequired
        else -> null
    }

    internal fun draftFailure(): CloudCallResult<Nothing>? = when {
        lacksCapability -> CloudCallResult.Failed("This account cannot read drafts.")
        isReauthError -> CloudCallResult.ReauthRequired
        else -> null
    }
}

interface InboxCloudProbe {
    val isConnected: Boolean
    fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit): Boolean
    fun disconnect()
    suspend fun cloudRequest(
        frame: CloudRequestFrame,
        timeoutMs: Long = AlphaCloudBrokerContract.DEFAULT_TIMEOUT_MS,
    ): CloudResponseFrame?
}

class AndroidPlatformCloudProbe(
    context: Context,
    private val isCurrent: () -> Boolean,
) : InboxCloudProbe {
    private val appContext = context.applicationContext
    @Volatile
    private var connection: ServiceConnection? = null
    @Volatile
    private var remoteBinder: IBinder? = null
    @Volatile
    private var bound = false

    override val isConnected: Boolean
        get() = isCurrent() && bound && remoteBinder?.isBinderAlive == true

    internal suspend fun notice(session: ResidentSession, method: String, token: String): JSONObject? {
        val binder = remoteBinder ?: return null
        if (!isConnected) return null
        return withContext(Dispatchers.IO) {
            if (!isCurrent()) return@withContext null
            runCatching {
                val key = when (method) {
                    "claimNativeTap" -> "receipt"
                    "status", "configure", "withdraw" -> "grantId"
                    "consume", "releaseQuestion" -> "token"
                    else -> return@withContext null
                }
                val args = JSONObject().put("epoch", session.epoch).put("ownerScope", session.ownerScope).put(key, token)
                val broker = IAlphaPlatformBroker.Stub.asInterface(binder)
                val result = JSONObject(broker.corePluginCall("AlphaInboxNotices", method, args.toString()))
                if (isCurrent() && result.opt("ok") == true) result.optJSONObject("result") else null
            }.getOrNull()
        }
    }

    override fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit): Boolean {
        if (!isCurrent() || !AlphaCrossAppIntents.hasTrustedCore(appContext)) return false
        if (isConnected) {
            onConnected()
            return true
        }
        if (connection != null) return true
        val intent = Intent(AlphaCloudBrokerContract.ACTION_PLATFORM_BROKER).apply {
            setPackage(AlphaCloudBrokerContract.CORE_PACKAGE)
        }
        val serviceConn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (connection !== this || !isCurrent()) return
                remoteBinder = service
                bound = service != null
                if (service != null) onConnected()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (connection !== this) return
                remoteBinder = null
                bound = false
                onDisconnected()
            }

            override fun onBindingDied(name: ComponentName?) {
                if (connection !== this) return
                disconnect()
                onDisconnected()
                if (isCurrent()) connect(onConnected, onDisconnected)
            }

            override fun onNullBinding(name: ComponentName?) {
                if (connection !== this) return
                disconnect()
                onDisconnected()
            }
        }
        return runCatching {
            val ok = appContext.bindService(intent, serviceConn, Context.BIND_AUTO_CREATE)
            if (ok) {
                connection = serviceConn
                bound = true
            } else {
                runCatching { appContext.unbindService(serviceConn) }
            }
            ok
        }.getOrDefault(false)
    }

    override fun disconnect() {
        val conn = connection ?: return
        bound = false
        remoteBinder = null
        connection = null
        runCatching { appContext.unbindService(conn) }
    }

    override suspend fun cloudRequest(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame? {
        val binding = connection ?: return null
        val binder = remoteBinder ?: return null
        val request = BrokerRequestFrame(frame.callId, frame.method, frame.path, frame.bodyJson, frame.headersJson)
        val response = request.requestPlatformCloud(
            binder, InboxJsonCodec.encodeQueryMap(frame.queryParams), timeoutMs, AlphaCloudBrokerContract.MAX_BYTES,
        ) { connection === binding && remoteBinder === binder && isConnected } ?: return null
        return CloudResponseFrame(
            response.callId, response.status, response.bodyJson, response.errorCode, response.errorMessage,
        )
    }
}

sealed interface CloudCallResult<out T> {
    data class Ok<T>(val value: T) : CloudCallResult<T>
    data object ReauthRequired : CloudCallResult<Nothing>
    data class Offline(val reason: String) : CloudCallResult<Nothing>
    data class Failed(val reason: String, val unconfirmed: Boolean = false) : CloudCallResult<Nothing>
}

class InboxCloudClient(
    private val probe: InboxCloudProbe,
) {
    val isConnected: Boolean
        get() = probe.isConnected

    suspend fun fetchAccounts(known: List<GoogleMailAccount> = emptyList()): CloudCallResult<List<GoogleMailAccount>> {
        val unknown = CloudCallResult.Failed("Couldn’t verify Google accounts. Try again.")
        if (!probe.isConnected) return CloudCallResult.Offline("Alpha Cloud broker unavailable")
        val listResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("g-accts"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS,
            ),
        )
        if (listResp == null) return CloudCallResult.Offline("Could not reach Alpha Cloud")
        if (listResp.isReauthError) return CloudCallResult.ReauthRequired
        if (listResp.isSuccess) return CloudCallResult.Ok(InboxJsonCodec.parseAccounts(listResp.bodyJson) ?: return unknown)
        if (listResp.status == 0 || listResp.errorCode == "network") return CloudCallResult.Offline("Offline")
        if (listResp.status != 404 || known.size > 1) return unknown
        val statusResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("g-status"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GOOGLE_STATUS,
            ),
        ) ?: return CloudCallResult.Offline("Could not reach Alpha Cloud")
        if (statusResp.isReauthError) return CloudCallResult.ReauthRequired
        if (!statusResp.isSuccess) {
            return if (statusResp.errorCode == "network" || statusResp.status == 0) {
                CloudCallResult.Offline(statusResp.errorMessage ?: "Offline")
            } else {
                CloudCallResult.Failed(statusResp.errorMessage ?: "HTTP ${statusResp.status}")
            }
        }
        val fallback = InboxJsonCodec.parseAccounts(statusResp.bodyJson, single = true) ?: return unknown
        if (known.isNotEmpty() && fallback.singleOrNull()?.connectionId != known.single().connectionId) return unknown
        return CloudCallResult.Ok(fallback)
    }

    suspend fun initiateGoogleConnect(): CloudCallResult<String> {
        if (!probe.isConnected) return CloudCallResult.Offline("Alpha Cloud broker unavailable")
        val resp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("g-conn"),
                method = "POST",
                path = AlphaCloudBrokerContract.PATH_GOOGLE_CONNECT,
                bodyJson = InboxJsonCodec.encodeConnectInitiateBody(),
            ),
        ) ?: return CloudCallResult.Offline("No response from Alpha Cloud")
        if (resp.isReauthError) return CloudCallResult.ReauthRequired
        if (!resp.isSuccess) return CloudCallResult.Failed(resp.errorMessage ?: "Could not start Google sign-in")
        val url = InboxJsonCodec.parseConnectAuthUrl(resp.bodyJson)
            ?: return CloudCallResult.Failed("Invalid Google auth link")
        return CloudCallResult.Ok(url)
    }

    suspend fun searchMail(
        grantId: String,
        query: String,
        maxResults: Int = 25,
        pageToken: String? = null,
    ): CloudCallResult<MailSearchPage> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val params = LinkedHashMap<String, String>().apply {
            put("grantId", grantId)
            put("query", query)
            put("maxResults", maxResults.coerceIn(1, 50).toString())
            if (!pageToken.isNullOrBlank()) put("pageToken", pageToken)
        }
        val resp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-srch"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_SEARCH,
                queryParams = params,
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        if (resp.isReauthError) return CloudCallResult.ReauthRequired
        if (!resp.isSuccess) return CloudCallResult.Failed(resp.errorMessage ?: "Search failed (${resp.status})")
        val page = InboxJsonCodec.parseSearchPage(resp.bodyJson)
            ?: return CloudCallResult.Failed("Malformed mail search response")
        return CloudCallResult.Ok(page)
    }

    suspend fun readThreadOrMessage(
        grantId: String,
        messageId: String,
        threadId: String,
    ): CloudCallResult<List<MailFullMessage>> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val threadResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-thr"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_THREAD,
                queryParams = mapOf(
                    "grantId" to grantId,
                    "threadId" to threadId,
                    "offset" to "0",
                ),
            ),
        )
        if (threadResp != null) {
            if (threadResp.isReauthError) return CloudCallResult.ReauthRequired
            if (threadResp.isSuccess) {
                val parsed = InboxJsonCodec.parseThreadMessages(threadResp.bodyJson)
                if (parsed.any { it.summary.threadId != threadId } || parsed.distinctBy { it.summary.id }.size != parsed.size) {
                    return CloudCallResult.Failed("Gmail returned inconsistent thread details")
                }
                if (parsed.any { it.summary.id == messageId }) {
                    return CloudCallResult.Ok(parsed)
                }
            }
        }
        val readResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-read"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_READ,
                queryParams = mapOf(
                    "grantId" to grantId,
                    "messageId" to messageId,
                ),
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        if (readResp.isReauthError) return CloudCallResult.ReauthRequired
        if (!readResp.isSuccess) return CloudCallResult.Failed(readResp.errorMessage ?: "Read failed (${readResp.status})")
        val message = InboxJsonCodec.parseSingleMessage(readResp.bodyJson)
            ?: return CloudCallResult.Failed("Malformed message response")
        if (message.summary.id != messageId || message.summary.threadId != threadId) {
            return CloudCallResult.Failed("Gmail returned a different message")
        }
        return CloudCallResult.Ok(listOf(message))
    }

    suspend fun fetchAttachment(
        grantId: String,
        messageId: String,
        partId: String,
        historyId: String?,
    ): CloudCallResult<DownloadedAttachment> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val params = LinkedHashMap<String, String>().apply {
            put("grantId", grantId)
            put("messageId", messageId)
            put("partId", partId)
            if (!historyId.isNullOrBlank()) put("historyId", historyId)
        }
        val resp = probe.cloudRequest(
            frame = CloudRequestFrame(
                callId = nextId("gm-att"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_ATTACHMENT,
                queryParams = params,
            ),
            timeoutMs = AlphaCloudBrokerContract.ATTACHMENT_TIMEOUT_MS,
        ) ?: return CloudCallResult.Offline("Offline")
        if (resp.isReauthError) return CloudCallResult.ReauthRequired
        if (!resp.isSuccess) return CloudCallResult.Failed(resp.errorMessage ?: "Attachment download failed (${resp.status})")
        val attachment = InboxJsonCodec.parseDownloadedAttachment(resp.bodyJson)
            ?: return CloudCallResult.Failed("Malformed attachment response")
        return CloudCallResult.Ok(attachment)
    }

    suspend fun fetchDrafts(
        grantId: String,
        pageToken: String? = null,
    ): CloudCallResult<MailSearchPage> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val params = LinkedHashMap<String, String>().apply {
            put("grantId", grantId)
            if (!pageToken.isNullOrBlank()) put("pageToken", pageToken)
        }
        val resp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-dfts"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_DRAFTS,
                queryParams = params,
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        resp.draftFailure()?.let { return it }
        if (!resp.isSuccess) return CloudCallResult.Failed(resp.errorMessage ?: "Drafts load failed (${resp.status})")
        val page = InboxJsonCodec.parseDraftsPage(resp.bodyJson)
            ?: return CloudCallResult.Failed("Malformed drafts response")
        return CloudCallResult.Ok(page)
    }

    suspend fun fetchDraft(
        grantId: String,
        draftId: String,
    ): CloudCallResult<GmailDraftDetail> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val resp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-dft"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_DRAFT,
                queryParams = mapOf(
                    "grantId" to grantId,
                    "draftId" to draftId,
                ),
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        resp.draftFailure()?.let { return it }
        if (!resp.isSuccess) return CloudCallResult.Failed(resp.errorMessage ?: "Could not open draft (${resp.status})")
        val detail = InboxJsonCodec.parseDraftDetail(resp.bodyJson)
            ?: return CloudCallResult.Failed("Malformed draft response")
        return CloudCallResult.Ok(detail)
    }

    private suspend fun historyIdOf(grantId: String, messageId: String): String? {
        val resp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-read"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GMAIL_READ,
                queryParams = mapOf("grantId" to grantId, "messageId" to messageId),
            ),
        )?.takeIf { it.isSuccess } ?: return null
        return InboxJsonCodec.parseSingleMessage(resp.bodyJson)?.summary?.takeIf { it.id == messageId }?.historyId
    }

    /** The answer is the message's history id once the change is in it, or [expectedHistoryId] when Gmail did not say. */
    suspend fun relabelMessage(
        grantId: String,
        kind: String,
        messageId: String,
        expectedHistoryId: String,
        isCurrent: () -> Boolean,
    ): CloudCallResult<String> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val requestId = UUID.randomUUID().toString()
        suspend fun changed(receipt: MailOperationReceipt) =
            CloudCallResult.Ok(receipt.historyId ?: historyIdOf(grantId, messageId) ?: expectedHistoryId)
        val prepResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-prep"),
                method = "POST",
                path = AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS,
                bodyJson = InboxJsonCodec.encodeRelabelPrepareBody(grantId, requestId, kind, messageId, expectedHistoryId),
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        prepResp.labelFailure()?.let { return it }
        if (!prepResp.isSuccess) return CloudCallResult.Failed("Prepare failed (${prepResp.status})")
        val prepared = InboxJsonCodec.parseOperationReceipt(prepResp.bodyJson)
            ?: return CloudCallResult.Failed("Invalid prepare receipt")
        if (prepared.requestId != requestId || prepared.kind != kind) {
            return CloudCallResult.Failed("Mismatched operation receipt")
        }
        if (!isCurrent() || prepared.reviewDigest.isBlank()) {
            return CloudCallResult.Failed("Review changed before dispatch")
        }
        if (prepared.state == "succeeded") return changed(prepared)
        if (prepared.state == "rejected") return CloudCallResult.Failed("Operation rejected")
        if (prepared.state != "prepared") return CloudCallResult.Failed("Operation unconfirmed", unconfirmed = true)

        val dispResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-disp"),
                method = "POST",
                path = AlphaCloudBrokerContract.dispatchOperationPath(requestId),
                bodyJson = InboxJsonCodec.encodeRelabelDispatchBody(
                    grantId = grantId,
                    reviewDigest = prepared.reviewDigest,
                    kind = kind,
                    messageId = messageId,
                    expectedHistoryId = expectedHistoryId,
                ),
            ),
        ) ?: return CloudCallResult.Failed("Offline during dispatch", unconfirmed = true)
        dispResp.labelFailure()?.let { return it }
        if (!dispResp.isSuccess) return CloudCallResult.Failed("Dispatch failed (${dispResp.status})", unconfirmed = true)
        val ended = InboxJsonCodec.parseOperationReceipt(dispResp.bodyJson)
        if (ended == null || ended.requestId != requestId || ended.kind != kind || ended.reviewDigest != prepared.reviewDigest) {
            return CloudCallResult.Failed("Invalid dispatch receipt", unconfirmed = true)
        }
        return when (ended.state) {
            "succeeded" -> changed(ended)
            "rejected" -> CloudCallResult.Failed("Operation rejected")
            else -> CloudCallResult.Failed("Operation unconfirmed", unconfirmed = true)
        }
    }

    suspend fun sendMessage(
        grantId: String,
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
        onDispatch: (String) -> Unit = {},
        isCurrent: () -> Boolean,
    ): CloudCallResult<Boolean> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        if (draftId != null || expectedDigest != null) return CloudCallResult.Failed(SAVED_DRAFT_NOTICE)
        val requestId = UUID.randomUUID().toString()
        val proposalJson = InboxJsonCodec.encodeSendProposal(
            mode = mode,
            to = to,
            cc = cc,
            bcc = bcc,
            subject = subject,
            bodyText = bodyText,
            replyMessageId = replyMessageId,
            draftId = draftId,
            expectedDigest = expectedDigest,
            forwardAttachments = forwardAttachments,
        )
        val prepResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-sprep"),
                method = "POST",
                path = AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS,
                bodyJson = InboxJsonCodec.encodeOperationPrepareEnvelope(grantId, requestId, proposalJson),
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        if (prepResp.isReauthError) return CloudCallResult.ReauthRequired
        if (!prepResp.isSuccess) return CloudCallResult.Failed("Send prepare refused (${prepResp.status})")
        val prepared = InboxJsonCodec.parseOperationReceipt(prepResp.bodyJson)
            ?: return CloudCallResult.Failed("Invalid send prepare receipt")
        if (prepared.requestId != requestId || prepared.kind != "send") {
            return CloudCallResult.Failed("Mismatched operation receipt")
        }
        if (!isCurrent() || prepared.reviewDigest.isBlank()) {
            return CloudCallResult.Failed("Review changed before dispatch")
        }
        if (prepared.state == "succeeded") return CloudCallResult.Ok(true)
        if (prepared.state != "prepared") return CloudCallResult.Failed("Gmail did not prepare this send")
        val carried = forwardAttachments?.attachments.orEmpty()
        if (carried.isNotEmpty() && InboxJsonCodec.parseForwardedAttachmentsReview(prepResp.bodyJson) != carried) {
            return CloudCallResult.Failed("Forwarded attachments changed; open the message and forward it again")
        }

        onDispatch(requestId)
        val dispResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-sdisp"),
                method = "POST",
                path = AlphaCloudBrokerContract.dispatchOperationPath(requestId),
                bodyJson = InboxJsonCodec.encodeOperationDispatchEnvelope(
                    grantId = grantId,
                    reviewDigest = prepared.reviewDigest,
                    proposalJson = proposalJson,
                ),
            ),
        )
        fun confirmed(response: CloudResponseFrame?): CloudCallResult<Boolean>? {
            if (response == null) return null
            if (response.isReauthError) return CloudCallResult.ReauthRequired
            if (!response.isSuccess) return null
            val ended = InboxJsonCodec.parseOperationReceipt(response.bodyJson) ?: return null
            if (ended.requestId != requestId || ended.kind != prepared.kind ||
                ended.reviewDigest != prepared.reviewDigest
            ) return null
            return when (ended.state) {
                "succeeded" -> CloudCallResult.Ok(true)
                "rejected" -> CloudCallResult.Failed("Gmail refused this send")
                else -> null
            }
        }
        confirmed(dispResp)?.let { return it }
        // spec/app/inbox/drafts.md, "Story: Find out whether a send went"
        if (isCurrent() && probe.isConnected) {
            val check = probe.cloudRequest(
                CloudRequestFrame(
                    callId = nextId("gm-receipt"),
                    method = "GET",
                    path = AlphaCloudBrokerContract.operationPath(requestId),
                    queryParams = mapOf("grantId" to grantId),
                ),
            )
            confirmed(check)?.let { return it }
        }
        return CloudCallResult.Failed(UNCONFIRMED_SEND_NOTICE, unconfirmed = true)
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID()}"
}
