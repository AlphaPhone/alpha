package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import org.json.JSONObject
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object AlphaCloudBrokerContract {
    const val CORE_PACKAGE = AlphaBinderContract.CORE_PACKAGE
    const val ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
    const val PLATFORM_BROKER_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaPlatformBroker"
    const val CLOUD_CALLBACK_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaCloudCallback"

    const val TRANSACTION_CLOUD_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CALLBACK_ON_RESPONSE = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CALLBACK_ON_ERROR = IBinder.FIRST_CALL_TRANSACTION + 1

    const val DEFAULT_TIMEOUT_MS = 12_000L
    const val ATTACHMENT_TIMEOUT_MS = 25_000L
    const val INLINE_LIMIT_BYTES = AlphaBinderContract.INLINE_BODY_LIMIT_BYTES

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

    fun dispatchOperationPath(requestId: String): String {
        val encoded = URLEncoder.encode(requestId, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "$PATH_GMAIL_OPERATIONS/$encoded/dispatch"
    }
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

    val isReauthError: Boolean
        get() = status == 401 || status == 403 ||
            bodyJson.contains("google_reauth_required", ignoreCase = true) ||
            errorCode?.contains("reauth", ignoreCase = true) == true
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
        val binder = remoteBinder ?: return null
        if (!binder.isBinderAlive) return null

        val deferred = CompletableDeferred<CloudResponseFrame?>()
        val callback = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    AlphaCloudBrokerContract.CALLBACK_ON_RESPONSE -> {
                        data.enforceInterface(AlphaCloudBrokerContract.CLOUD_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val status = data.readInt()
                        data.readString()
                        val inlineBytes = data.createByteArray()
                        val pfd = if (data.readInt() != 0) {
                            ParcelFileDescriptor.CREATOR.createFromParcel(data)
                        } else {
                            null
                        }
                        val bytes = when {
                            pfd != null -> readPfd(pfd)
                            inlineBytes != null -> inlineBytes
                            else -> ByteArray(0)
                        }
                        deferred.complete(
                            CloudResponseFrame(
                                callId = callId,
                                status = status,
                                bodyJson = String(bytes, StandardCharsets.UTF_8),
                            ),
                        )
                        true
                    }
                    AlphaCloudBrokerContract.CALLBACK_ON_ERROR -> {
                        data.enforceInterface(AlphaCloudBrokerContract.CLOUD_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val codeStr = data.readString().orEmpty()
                        val msg = data.readString().orEmpty()
                        deferred.complete(
                            CloudResponseFrame(
                                callId = callId,
                                status = 0,
                                bodyJson = "",
                                errorCode = codeStr,
                                errorMessage = msg,
                            ),
                        )
                        true
                    }
                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }

        val dispatched = withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            var readPipe: ParcelFileDescriptor? = null
            try {
                val payload = frame.bodyJson?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
                val usePfd = payload.size > AlphaCloudBrokerContract.INLINE_LIMIT_BYTES
                data.writeInterfaceToken(AlphaCloudBrokerContract.PLATFORM_BROKER_DESCRIPTOR)
                data.writeString(frame.callId)
                data.writeString(frame.method)
                data.writeString(frame.path)
                data.writeString(InboxJsonCodec.encodeQueryMap(frame.queryParams))
                data.writeString(frame.headersJson)
                if (usePfd) {
                    val pipe = ParcelFileDescriptor.createPipe()
                    readPipe = pipe[0]
                    val writeEnd = pipe[1]
                    Thread(
                        {
                            runCatching {
                                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                                    out.write(payload)
                                    out.flush()
                                }
                            }
                        },
                        "AlphaInboxCloudPfdWriter",
                    ).apply { isDaemon = true }.start()
                    data.writeByteArray(null)
                    data.writeInt(1)
                    readPipe.writeToParcel(data, 0)
                } else {
                    data.writeByteArray(if (frame.bodyJson == null) null else payload)
                    data.writeInt(0)
                }
                data.writeString(null)
                data.writeString(null)
                data.writeStrongBinder(callback)
                if (remoteBinder !== binder || !isCurrent()) return@withContext false
                val ok = binder.transact(AlphaCloudBrokerContract.TRANSACTION_CLOUD_REQUEST, data, reply, 0)
                if (ok) reply.readException()
                ok
            } catch (_: RemoteException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            } finally {
                runCatching { readPipe?.close() }
                data.recycle()
                reply.recycle()
            }
        }
        if (!dispatched) return null
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?.takeIf { it.callId == frame.callId && remoteBinder === binder && isCurrent() }
    }

    private fun readPfd(pfd: ParcelFileDescriptor): ByteArray = pfd.use { descriptor ->
        FileInputStream(descriptor.fileDescriptor).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0
            val maxBytes = 8 * 1024 * 1024
            while (total < maxBytes) {
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toByteArray()
        }
    }
}

sealed interface CloudCallResult<out T> {
    data class Ok<T>(val value: T) : CloudCallResult<T>
    data object ReauthRequired : CloudCallResult<Nothing>
    data class Offline(val reason: String) : CloudCallResult<Nothing>
    data class Failed(val reason: String) : CloudCallResult<Nothing>
}

class InboxCloudClient(
    private val probe: InboxCloudProbe,
) {
    val isConnected: Boolean
        get() = probe.isConnected

    suspend fun fetchAccounts(): CloudCallResult<List<GoogleMailAccount>> {
        if (!probe.isConnected) return CloudCallResult.Offline("Alpha Cloud broker unavailable")
        val listResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("g-accts"),
                method = "GET",
                path = AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS,
            ),
        )
        if (listResp != null) {
            if (listResp.isReauthError) return CloudCallResult.ReauthRequired
            if (listResp.isSuccess) {
                return CloudCallResult.Ok(InboxJsonCodec.parseAccounts(listResp.bodyJson))
            }
        }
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
        return CloudCallResult.Ok(InboxJsonCodec.parseAccounts(statusResp.bodyJson))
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
                if (parsed.any { it.summary.id == messageId && it.summary.threadId == threadId }) {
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
        if (resp.isReauthError) return CloudCallResult.ReauthRequired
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
        if (resp.isReauthError) return CloudCallResult.ReauthRequired
        if (!resp.isSuccess) return CloudCallResult.Failed(resp.errorMessage ?: "Could not open draft (${resp.status})")
        val detail = InboxJsonCodec.parseDraftDetail(resp.bodyJson)
            ?: return CloudCallResult.Failed("Malformed draft response")
        return CloudCallResult.Ok(detail)
    }

    suspend fun relabelMessage(
        grantId: String,
        kind: String,
        messageId: String,
        expectedHistoryId: String,
        isCurrent: () -> Boolean,
    ): CloudCallResult<Boolean> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val requestId = nextId("op-$kind")
        val prepResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-prep"),
                method = "POST",
                path = AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS,
                bodyJson = InboxJsonCodec.encodeRelabelPrepareBody(grantId, requestId, kind, messageId, expectedHistoryId),
            ),
        ) ?: return CloudCallResult.Offline("Offline")
        if (prepResp.isReauthError) return CloudCallResult.ReauthRequired
        if (!prepResp.isSuccess) return CloudCallResult.Failed("Prepare failed (${prepResp.status})")
        val prepared = InboxJsonCodec.parseOperationReceipt(prepResp.bodyJson)
            ?: return CloudCallResult.Failed("Invalid prepare receipt")
        if (prepared.requestId != requestId || prepared.kind != kind) {
            return CloudCallResult.Failed("Mismatched operation receipt")
        }
        if (!isCurrent() || prepared.reviewDigest.isBlank()) {
            return CloudCallResult.Failed("Review changed before dispatch")
        }
        if (prepared.state == "succeeded") return CloudCallResult.Ok(true)
        if (prepared.state != "prepared") return CloudCallResult.Failed("Operation ${prepared.state}")

        val dispResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-disp"),
                method = "POST",
                path = AlphaCloudBrokerContract.dispatchOperationPath(requestId),
                bodyJson = InboxJsonCodec.encodeRelabelDispatchBody(
                    grantId = grantId,
                    requestId = requestId,
                    reviewDigest = prepared.reviewDigest,
                    kind = kind,
                    messageId = messageId,
                    expectedHistoryId = expectedHistoryId,
                ),
            ),
        ) ?: return CloudCallResult.Offline("Offline during dispatch")
        if (dispResp.isReauthError) return CloudCallResult.ReauthRequired
        if (!dispResp.isSuccess) return CloudCallResult.Failed("Dispatch failed (${dispResp.status})")
        val ended = InboxJsonCodec.parseOperationReceipt(dispResp.bodyJson)
        return if (ended?.state == "succeeded" && ended.requestId == requestId &&
            ended.kind == prepared.kind && ended.reviewDigest == prepared.reviewDigest) {
            CloudCallResult.Ok(true)
        } else {
            CloudCallResult.Failed("Operation ${ended?.state ?: "unconfirmed"}")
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
        isCurrent: () -> Boolean,
    ): CloudCallResult<Boolean> {
        if (!probe.isConnected) return CloudCallResult.Offline("Offline")
        val requestId = nextId("op-send")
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
        if (prepared.state != "prepared") return CloudCallResult.Failed("Send ${prepared.state}")
        val carried = forwardAttachments?.attachments.orEmpty()
        if (carried.isNotEmpty() && InboxJsonCodec.parseForwardedAttachmentsReview(prepResp.bodyJson) != carried) {
            return CloudCallResult.Failed("Forwarded attachments changed; open the message and forward it again")
        }

        val dispResp = probe.cloudRequest(
            CloudRequestFrame(
                callId = nextId("gm-sdisp"),
                method = "POST",
                path = AlphaCloudBrokerContract.dispatchOperationPath(requestId),
                bodyJson = InboxJsonCodec.encodeOperationDispatchEnvelope(
                    grantId = grantId,
                    requestId = requestId,
                    reviewDigest = prepared.reviewDigest,
                    proposalJson = proposalJson,
                ),
            ),
        ) ?: return CloudCallResult.Offline("Offline during send")
        if (dispResp.isReauthError) return CloudCallResult.ReauthRequired
        if (!dispResp.isSuccess) return CloudCallResult.Failed("Send failed (${dispResp.status})")
        val ended = InboxJsonCodec.parseOperationReceipt(dispResp.bodyJson)
        return if (ended?.state == "succeeded" && ended.requestId == requestId &&
            ended.kind == prepared.kind && ended.reviewDigest == prepared.reviewDigest) {
            CloudCallResult.Ok(true)
        } else {
            CloudCallResult.Failed("Send ${ended?.state ?: "unconfirmed"}")
        }
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID()}"
}
