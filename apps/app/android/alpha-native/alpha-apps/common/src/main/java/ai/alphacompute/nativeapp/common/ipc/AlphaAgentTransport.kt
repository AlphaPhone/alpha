package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.AlphaSuitePolicy
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaRequestCallback
import ai.alphacompute.ipc.IAlphaEventCallback
import ai.alphacompute.ipc.PfdStreams
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Binder IPC constants aligned with `ai.alphacompute.ipc.AlphaIpcContract` and `IAlphaAgentBroker.aidl`.
 */
object AlphaBinderContract {
    const val CORE_PACKAGE = "ai.alphacompute.alphaphone"
    const val CORE_OVERLAY_SERVICE = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService"
    const val ACTION_CORE_ASK_ALPHA = "ai.alphacompute.alphaphone.action.ASK_ALPHA"
    const val ACTION_AGENT_BROKER = "ai.alphacompute.ipc.ACTION_AGENT_BROKER"

    fun agentBrokerBindFlags(sdkInt: Int = android.os.Build.VERSION.SDK_INT): Int =
        if (sdkInt >= android.os.Build.VERSION_CODES.Q) {
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES
        } else {
            Context.BIND_AUTO_CREATE
        }

    const val ACTION_ASK_ALPHA = "ai.alphacompute.os.overlay.ASK_ALPHA"
    const val ACTION_TEXT_ASK = "ai.alphacompute.alphaphone.TEXT_ASK"
    const val ACTION_ADD_SCREENSHOT_TO_CHAT = "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT"
    const val EXTRA_SCREENSHOT_SOURCE_PACKAGE = "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE"
    const val EXTRA_PROMPT = "prompt"
    const val EXTRA_START_VOICE = "start_voice"
    const val EXTRA_ASSIST_WEB_URI = "assist_web_uri"
    const val EXTRA_ASSIST_WEB_TITLE = "assist_web_title"
    const val EXTRA_ASSIST_PACKAGE = "assist_package"
    const val ACTION_SETTINGS = "ai.alphacompute.action.SETTINGS"
    const val DEFAULT_LOCAL_MODEL = "Gemma 4 E2B"

    const val PATH_CONVERSATIONS = "/api/conversations"
    const val PATH_CHAT = "/api/chat"
    const val PATH_LOCAL_PII = "/api/alpha/privacy/local-pii"

    internal fun requiresInteractiveScreen(path: String): Boolean =
        path == PATH_LOCAL_PII || path == AlphaSuitePolicy.CALENDAR_REOPEN || path == PATH_CHAT ||
            path == PATH_CONVERSATIONS || path.startsWith("$PATH_CONVERSATIONS/")
    const val PATH_CONTROL_STATE = "/api/alpha/control/state"
    const val PATH_NOTIFICATIONS_STATUS = "/api/alpha/notifications/status"
    const val PATH_NOTES_ASK = "/api/notes/ask"

    const val INLINE_BODY_LIMIT_BYTES = AlphaIpcContract.INLINE_BODY_LIMIT_BYTES
    const val MAX_PFD_BODY_BYTES = AlphaIpcContract.MAX_PFD_BODY_BYTES
    const val MAX_METADATA_BYTES = 64 * 1024
    const val DEFAULT_REQUEST_TIMEOUT_MS = 6_000L
    const val CHAT_REQUEST_TIMEOUT_MS = 90_000L
}

enum class TransportMode {
    BINDER_LIVE,
    LOCAL_FALLBACK,
}

data class AgentConnectionState(
    val mode: TransportMode = TransportMode.LOCAL_FALLBACK,
    val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
    val detail: String = "On-device local runtime",
    val controlBridgeStatus: String = "Standby",
    val notificationsStatus: String = "Local privacy filter ready",
    internal val controlOwner: ResidentSession? = null,
) {
    fun forResident(current: ResidentSession?): AgentConnectionState =
        if (controlOwner === current || controlOwner == null) this
        else copy(controlBridgeStatus = AgentConnectionState().controlBridgeStatus, controlOwner = null)
}

enum class ToolReceiptCategory {
    CALENDAR,
    MESSAGES,
    PHONE_USE,
    CONTACTS,
    NOTES,
}

data class ToolCallReceipt(
    val id: String,
    val category: ToolReceiptCategory,
    val title: String,
    val summary: String,
    val executionTier: String,
    val verified: Boolean = false,
)

data class ChatImageAttachment(
    val dataUrl: String,
    val base64Data: String,
    val mimeType: String,
    val name: String,
)

sealed interface ConversationRoute {
    data object Latest : ConversationRoute
    data class New(val earlierTurns: String = "") : ConversationRoute
    data class Existing(val id: String) : ConversationRoute
}

// spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
data class CalendarSubmission(val clientMessageId: String, val ownerInput: Boolean)

data class AssistantAgentReply(
    val text: String,
    val receipts: List<ToolCallReceipt> = emptyList(),
    val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
    val conversationId: String? = null,
    val calendarOrigin: CalendarOrigin? = null,
    val messageId: String? = null,
    val reviewedRead: CompletableDeferred<String?>? = null,
)

data class CallAgentInsight(
    val label: String,
    val detail: String,
    val isVoicemailSummary: Boolean,
)

data class NoteAgentAnalysis(
    val summary: String,
    val actionItems: List<String>,
    val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
)

data class BrokerRequestFrame(
    val callId: String,
    val method: String,
    val path: String,
    val bodyJson: String? = null,
    val headersJson: String = "{}",
    val expectsBinary: Boolean = false,
) {
    fun inlineBodyBytes(): ByteArray = bodyJson?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
}

// spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
internal fun BrokerRequestFrame.withReadSubscription(): Pair<String, BrokerRequestFrame> {
    val body = try {
        JSONObject(bodyJson ?: "")
    } catch (_: org.json.JSONException) {
        throw AssistantSendFailure(AssistantSendProblem.REFUSED)
    }
    if (body.has("clientMessageId")) {
        val saved = body.opt("clientMessageId") as? String
        if (saved == null || !calendarRequestKey.matches(saved)) throw AssistantSendFailure(AssistantSendProblem.REFUSED)
        return "assistant-read-$saved" to this
    }
    val id = UUID.randomUUID().toString()
    return "assistant-read-$id" to copy(bodyJson = body.put("clientMessageId", id).toString())
}

internal suspend fun BrokerRequestFrame.exchangeAgentFrame(
    timeoutMs: Long,
    sessions: StateFlow<ResidentSession?>,
    expected: ResidentSession?,
    bindingCurrent: () -> Boolean,
    abort: (String) -> Unit,
    dispatch: (PfdStreams.Payload, IAlphaRequestCallback) -> Unit,
): BrokerResponseFrame? {
    fun current() = bindingCurrent() && (expected == null || sessions.value === expected)
    if (!current()) return null
    val reply = CompletableDeferred<BrokerResponseFrame?>()
    val settled = AtomicBoolean(false)
    val callback = object : IAlphaRequestCallback.Stub() {
        override fun onResponse(callId: String?, status: Int, inlineBody: ByteArray?, bodyFd: ParcelFileDescriptor?) {
            if (callId == this@exchangeAgentFrame.callId) settled.set(true)
            if (!current() || !reply.isActive) {
                PfdStreams.closeQuietly(bodyFd)
                reply.complete(null)
                return
            }
            if (bodyFd != null) reply.invokeOnCompletion { PfdStreams.closeQuietly(bodyFd) }
            reply.complete(decodeResponse(callId, status, inlineBody, bodyFd))
        }

        override fun onError(callId: String?, failCode: String?, message: String?) {
            if (callId == this@exchangeAgentFrame.callId) settled.set(true)
            val failure = if (current() && callId == this@exchangeAgentFrame.callId) {
                BrokerResponseFrame(this@exchangeAgentFrame.callId, 500, "", failCode.orEmpty(), message.orEmpty())
            } else null
            reply.complete(failure)
        }
    }
    return withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            val watch = if (expected == null) null else launch(start = CoroutineStart.UNDISPATCHED) {
                sessions.first { it !== expected }
                reply.complete(null)
            }
            var dispatched = false
            try {
                val bytes = inlineBodyBytes().takeUnless { it.isEmpty() }
                PfdStreams.pack(bytes, AlphaBinderContract.MAX_PFD_BODY_BYTES).use { payload ->
                    ensureActive()
                    if (!current()) return@withContext null
                    dispatch(payload, callback)
                    dispatched = true
                }
                reply.await()
            } finally {
                watch?.cancel()
                reply.cancel()
                if (dispatched && !settled.get()) runCatching { abort(callId) }
            }
        }
    }?.takeIf { current() }
}

/** Consumes the callback's descriptor, retaining only the selected representation of its payload. */
internal fun BrokerRequestFrame.decodeResponse(
    responseId: String?,
    status: Int,
    inlineBody: ByteArray?,
    bodyFd: ParcelFileDescriptor?,
    maxBytes: Int = AlphaBinderContract.MAX_PFD_BODY_BYTES,
): BrokerResponseFrame? {
    if (responseId != callId || status !in 100..599 || PfdStreams.shouldUsePfd(inlineBody) ||
        (bodyFd != null && inlineBody != null)
    ) {
        PfdStreams.closeQuietly(bodyFd)
        return null
    }
    val bytes = try {
        PfdStreams.unpack(inlineBody, bodyFd, maxBytes) ?: ByteArray(0)
    } catch (_: IOException) {
        return null
    } catch (_: RuntimeException) {
        return null
    }
    return if (expectsBinary && status in 200..299) {
        BrokerResponseFrame(callId, status, bodyJson = "", bodyBytes = bytes)
    } else {
        BrokerResponseFrame(callId, status, bodyJson = String(bytes, StandardCharsets.UTF_8))
    }
}

data class BrokerResponseFrame(
    val callId: String,
    val status: Int,
    val bodyJson: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val bodyBytes: ByteArray? = null,
    val retryAfter: String? = null,
    val contentType: String? = null,
    val cacheControl: String? = null,
) {
    internal var reviewedRead: CompletableDeferred<String?>? = null

    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299

    fun rawBodyBytes(): ByteArray = bodyBytes ?: bodyJson.toByteArray(StandardCharsets.UTF_8)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BrokerResponseFrame) return false
        return callId == other.callId &&
            status == other.status &&
            bodyJson == other.bodyJson &&
            errorCode == other.errorCode &&
            errorMessage == other.errorMessage &&
            ((bodyBytes == null && other.bodyBytes == null) ||
                (bodyBytes != null && other.bodyBytes != null && bodyBytes.contentEquals(other.bodyBytes)))
    }

    override fun hashCode(): Int {
        var result = callId.hashCode()
        result = 31 * result + status
        result = 31 * result + bodyJson.hashCode()
        result = 31 * result + (errorCode?.hashCode() ?: 0)
        result = 31 * result + (errorMessage?.hashCode() ?: 0)
        result = 31 * result + (bodyBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Pure-Kotlin JSON framing & lightweight extraction helpers for Binder requests/responses.
 * Avoids Android's unmocked `org.json` stub traps during local JVM unit tests.
 */
object BinderJsonCodec {
    fun escape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    fun buildConversationCreateBody(title: String = "Ask Alpha"): String {
        val safeTitle = title.trim().ifEmpty { "Ask Alpha" }
        return """{"title":"${escape(safeTitle)}"}"""
    }

    fun buildConversationMessageBody(
        prompt: String,
        threadId: String? = null,
        attachments: List<String> = emptyList(),
        images: List<ChatImageAttachment> = emptyList(),
        askBeforeActing: Boolean = false,
        clientMessageId: String? = null,
    ): String {
        val safeRefs = attachments
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
            .distinct()
        val baseMetadata = buildString {
            append("""{"source":"native-assistant"""")
            if (!threadId.isNullOrBlank()) {
                append(""","threadId":"""")
                append(escape(threadId))
                append('"')
            }
            if (askBeforeActing) {
                append(""","askBeforeActing":true""")
            }
            append('}')
        }
        val metadataWithRefs = if (safeRefs.isNotEmpty()) {
            val candidate = buildString {
                append(baseMetadata.dropLast(1))
                append(""","attachments":[""")
                safeRefs.forEachIndexed { index, item ->
                    if (index > 0) append(',')
                    append('"').append(escape(item)).append('"')
                }
                append("]}")
            }
            if (candidate.toByteArray(StandardCharsets.UTF_8).size <= AlphaBinderContract.MAX_METADATA_BYTES) {
                candidate
            } else {
                baseMetadata
            }
        } else {
            baseMetadata
        }
        return buildString {
            append("""{"text":"""")
            append(escape(prompt))
            append('"')
            if (clientMessageId != null) append(""","clientMessageId":"""").append(escape(clientMessageId)).append('"')
            if (images.isNotEmpty()) {
                append(""","images":[""")
                images.forEachIndexed { index, img ->
                    if (index > 0) append(',')
                    append("""{"data":"""").append(escape(img.base64Data))
                    append("""","mimeType":"""").append(escape(img.mimeType))
                    append("""","name":"""").append(escape(img.name))
                    append(""""}""")
                }
                append(']')
            }
            append(""","metadata":""")
            append(metadataWithRefs)
            append('}')
        }
    }

    fun extractConversationId(json: String?, creating: Boolean = false): String? {
        if (json.isNullOrBlank()) return null
        val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
        val conversation = when {
            creating && root.has("conversations") -> return null
            root.has("conversation") -> root.optJSONObject("conversation")
            root.has("conversations") -> root.optJSONArray("conversations")?.optJSONObject(0)
            else -> root
        }
        return (conversation?.opt("id") as? String)?.takeIf(AlphaIpcContract::isConversationId)
    }

    fun buildNoteAskRequestBody(title: String, body: String, uncheckedItems: List<String>): String {
        val itemsJson = uncheckedItems.joinToString(",") { "\"${escape(it)}\"" }
        return """{"title":"${escape(title)}","body":"${escape(body)}","uncheckedItems":[$itemsJson],"source":"native-notes"}"""
    }

    fun extractStringField(json: String?, vararg keys: String): String? {
        if (json.isNullOrBlank()) return null
        for (key in keys) {
            val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val match = pattern.find(json) ?: continue
            val raw = match.groupValues.getOrNull(1) ?: continue
            val unescaped = unescape(raw).trim()
            if (unescaped.isNotEmpty()) return unescaped
        }
        return null
    }

    fun extractStringArrayField(json: String?, key: String): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        val keyPattern = Regex(""""${Regex.escape(key)}"\s*:\s*\[""")
        val match = keyPattern.find(json) ?: return emptyList()
        val start = match.range.last + 1
        var inString = false
        var escaped = false
        var depth = 1
        var end = -1
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '[' -> depth += 1
                ']' -> {
                    depth -= 1
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }
        if (end < start) return emptyList()
        val inner = json.substring(start, end)
        val itemPattern = Regex(""""((?:\\.|[^"\\])*)"""")
        return itemPattern.findAll(inner)
            .map { unescape(it.groupValues[1]).trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    fun unescape(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < raw.length) {
                            val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(next)
                                i += 2
                            }
                        } else {
                            sb.append(next)
                            i += 2
                        }
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return sb.toString()
    }
}

/**
 * Guardrail enforcing zero canned acknowledgement filler across local-first fallback responses.
 */
object AntiSlopGuard {
    private val forbiddenPrefixes = listOf(
        "on it",
        "one sec",
        "sure!",
        "of course!",
        "certainly!",
        "working on it",
        "let me help you with that",
        "i'd be happy to",
    )

    fun containsCannedAck(text: String): Boolean {
        val normalized = text.trim().lowercase()
        return forbiddenPrefixes.any { prefix ->
            normalized == prefix || normalized.startsWith("$prefix.") || normalized.startsWith("$prefix,") || normalized.startsWith("$prefix ")
        }
    }
}

// spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again"
enum class AssistantSendProblem(val explanation: String, val canReview: Boolean) {
    OFFLINE("Alpha Core is offline. Reconnect before sending.", true),
    UNAVAILABLE("Could not open this conversation. No message was sent to another chat.", true),
    REFUSED("Alpha could not accept this message. Review it before sending again.", true),
    BUSY("Alpha is busy. Wait a moment before trying again.", true),
    SIGN_IN("Sign in to Alpha to continue.", false),
    ACCOUNT("Cloud access is unavailable. Check your account in Alpha Settings.", false),
    NO_PROVIDER("Choose an AI provider in Alpha Settings.", false),
    CAPABILITY("The current AI engine does not support this request.", false),
    APPLIED("Done · reply cut off", false),
    UNKNOWN("Alpha couldn’t confirm the outcome. Check this chat before trying again.", false),
}

class AssistantSendFailure(
    val problem: AssistantSendProblem,
    val receipts: List<ToolCallReceipt> = emptyList(),
) : IllegalStateException(problem.explanation)

// spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
// spec/app/assistant/reply.md, "Story: Know what my agent changed"
class AssistantReplyEnvelope(private val root: JSONObject, private val status: Int = 200) {
    constructor(raw: String?, status: Int) : this(
        kotlin.runCatching { JSONObject(raw.orEmpty()) }.getOrElse { JSONObject() },
        status,
    )

    private val reply = root.optJSONObject("reply")

    private fun JSONObject.field(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }

    val text: String?
        get() = root.field("fullText") ?: reply?.field("fullText", "text", "content")
            ?: root.field("reply", "text", "message", "content")

    val problem: AssistantSendProblem?
        get() {
            if (root.opt("cutOffEffect") == "applied" || reply?.opt("cutOffEffect") == "applied") {
                return AssistantSendProblem.APPLIED
            }
            if (status == 404) return AssistantSendProblem.UNKNOWN
            val reports = listOfNotNull(root, reply, root.optJSONObject("error"), reply?.optJSONObject("error"))
            val codes = reports.flatMap { item ->
                val code = item.field("code")?.takeUnless { item.opt("ok") == true || item.opt("success") == true }
                listOfNotNull(item.field("failureKind"), item.field("cloudCode"), item.field("error"), code)
            }.map { it.lowercase() }
            return when {
                status == 402 || codes.any { it in account } || reports.any { it.field("planAction")?.lowercase() == "funding" } ->
                    AssistantSendProblem.ACCOUNT
                status == 401 || status == 403 || codes.any { it in auth } || reports.any { it.field("planAction")?.lowercase() == "sign-in" } ->
                    AssistantSendProblem.SIGN_IN
                codes.any { it in provider } -> AssistantSendProblem.NO_PROVIDER
                "missing_capability" in codes -> AssistantSendProblem.CAPABILITY
                status !in 200..299 || reports.any { it.failed() } -> AssistantSendProblem.UNKNOWN
                else -> null
            }
        }

    private fun JSONObject.failed(): Boolean =
        field("type")?.lowercase() == "error" || opt("ok") == false || opt("success") == false ||
            (!isNull("error") && opt("error") != false && opt("error") != "") ||
            failureKeys.any { !isNull(it) && opt(it) != "" }

    val refusal: AssistantSendProblem?
        get() {
            if (failureKeys.any { root.has(it) } || root.has("reply") || root.has("receipts") || root.has("messageId") ||
                root.has("effectReceipts") || root.has("actionResults")) return null
            return when {
                status == 429 || (status == 503 && root.opt("error") == "vision_busy") -> AssistantSendProblem.BUSY
                status == 400 || status == 413 || status == 422 -> AssistantSendProblem.REFUSED
                else -> null
            }
        }

    data class Receipt(
        val id: String?,
        val title: String,
        val summary: String,
        val tier: String?,
        val readback: Int?,
        val verified: Boolean,
    )

    fun receipts(onlyVerified: Boolean, trustFallbackFlag: Boolean = false): List<Receipt> = buildList {
        fun retain(item: JSONObject, fallbackFormat: Boolean) {
            val readback = (item.opt("readbackSnapId") as? Int)?.takeIf { it in 1 until Int.MAX_VALUE }
            val verified = item.opt("verified") == true &&
                (readback != null || trustFallbackFlag && fallbackFormat && !item.has("readbackSnapId"))
            if (onlyVerified && !verified) return
            val title = if (fallbackFormat) item.field("toolTitle", "actionTitle") else item.field("toolLabel", "title", "tool")
            val summary = if (fallbackFormat) item.field("toolSummary", "actionSummary") else item.field("detail", "summary")
            if (title == null && summary == null) return
            if (onlyVerified && (title == null || summary == null)) return
            add(Receipt(
                if (fallbackFormat) null else item.field("id"), title.orEmpty(), summary.orEmpty(),
                item.field("executionTier", "tier"), readback, verified,
            ))
        }
        val items = root.optJSONArray("receipts") ?: reply?.optJSONArray("receipts")
        if (items != null) {
            for (index in 0 until items.length()) items.optJSONObject(index)?.let { retain(it, false) }
        }
        if (isEmpty()) retain(root, true)
        if (isEmpty() && reply != null) retain(reply, true)
    }

    companion object {
        val headers: String = JSONObject().put("x-eliza-device-cut-off-effect", "applied").toString()
        private val failureKeys = listOf("failureKind", "cloudCode", "abortCause", "planAction", "cutOffEffect")
        private val account = setOf(
            "insufficient_credits", "allowance_exhausted", "out_of_funds", "credit_exhausted",
            "insufficient_quota", "billing_hard_limit_reached",
        )
        private val auth = setOf(
            "credential_invalid", "unauthenticated", "unauthorized", "authentication_error", "invalid_api_key",
            "auth_required", "cloud_unauthorized",
        )
        private val provider = setOf(
            "no_provider", "missing_api_key", "model_unavailable", "no_model", "provider_not_configured", "no_ai_provider",
        )
    }
}

// spec/app/platform/index.md, "Story: Talk to the resident agent"
private val noSignInHint = MutableStateFlow(false).asStateFlow()

interface ResidentConnection {
    val signInRequired: StateFlow<Boolean> get() = noSignInHint
    val ownerSession: StateFlow<ResidentSession?>
    val connectionState: StateFlow<AgentConnectionState>
    fun connect()
    fun disconnect()
}

// One retry per visible visit or owner request. Leave a connected broker observing startup.
suspend fun ResidentConnection.awaitConnectionAttempt(current: () -> Boolean) {
    delay(5_000)
    if (current() && retryWhileWaiting(onlyPending = true)) delay(5_000)
}

// Retire the pending bind and its status subscription. Never replay the app's requests.
internal fun ResidentConnection.retryWhileWaiting(onlyPending: Boolean = false): Boolean {
    if (ownerSession.value != null || (onlyPending && connectionState.value.mode == TransportMode.BINDER_LIVE)) return false
    disconnect()
    connect()
    return true
}

/**
 * Pure-Kotlin interface for all flagship apps to speak independently to the background Alpha agent.
 */
interface AlphaAgentTransport : ResidentConnection {
    fun retireChatTurn() = Unit

    override val ownerSession: StateFlow<ResidentSession?>
        get() = ResidentSession.unavailable

    /** The resident agent's conversation this app's turns join, once one is resolved; Ask Alpha continues it. */
    val conversationId: String?
        get() = null

    suspend fun refreshRuntimeStatus()
    suspend fun sendAssistantPrompt(prompt: String, threadId: String? = null): AssistantAgentReply
    suspend fun sendAssistantPrompt(
        prompt: String,
        threadId: String? = null,
        attachments: List<String>,
        images: List<ChatImageAttachment> = emptyList(),
    ): AssistantAgentReply = sendAssistantPrompt(prompt, threadId)
    suspend fun sendAssistantPromptFor(
        session: ResidentSession?,
        prompt: String,
        threadId: String?,
        images: List<ChatImageAttachment>,
        attachments: List<String> = emptyList(),
        route: ConversationRoute = ConversationRoute.Latest,
        replyChoice: Boolean = false,
        calendarRequest: (String) -> CalendarSubmission? = { null },
        admitDestination: (String?) -> Boolean = { true },
    ): AssistantAgentReply {
        check(ownerSession.value === session)
        return if (images.isEmpty() && attachments.isEmpty()) sendAssistantPrompt(prompt, threadId)
        else sendAssistantPrompt(prompt, threadId, attachments, images)
    }
    suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
    suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis
}

/**
 * Low-level Binder probe abstraction so Binder request/response framing & fallback are 100% JVM unit-testable.
 */
interface BinderBrokerProbe {
    val agentStartReview: StateFlow<String?>? get() = null
    val signInRequired: StateFlow<Boolean> get() = noSignInHint
    fun retireChatTurn(callId: String, leavePage: Boolean) = Unit

    val ownerSession: StateFlow<ResidentSession?>
        get() = ResidentSession.unavailable

    val isConnected: Boolean
        get() = false

    fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean
    fun unbind()

    suspend fun request(
        frame: BrokerRequestFrame,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): BrokerResponseFrame? = null
}

class LocalFirstAgentBackend(
    private val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
) {
    fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
        val effectiveTitle = title.ifBlank { "Untitled note" }
        val wordCount = body.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        val summary = when {
            uncheckedItems.isNotEmpty() -> "$effectiveTitle has ${uncheckedItems.size} open checklist item(s) ready to finish."
            wordCount > 0 -> "$effectiveTitle ($wordCount words) captured cleanly on device. Key details are structured and searchable."
            else -> "$effectiveTitle is empty. Add lines or a checklist to extract action items."
        }
        val items = if (uncheckedItems.isNotEmpty()) {
            uncheckedItems.take(3).map { "Complete: $it" }
        } else {
            body.lines()
                .map { it.trim().trimStart('-', '*', '•').trim() }
                .filter { it.length >= 6 }
                .take(3)
                .ifEmpty { listOf("Pin note for quick access if referenced today") }
        }
        return NoteAgentAnalysis(
            summary = summary,
            actionItems = items,
            modelLabel = modelLabel,
        )
    }
}

// spec/app/assistant/index.md, "Every message asked is posted exactly once, under a new ticket, whoever gave the text, with the screen showing and never a sensitive one"
class ChatTurnTickets(private val retire: (String, Boolean) -> Unit) {
    private var active: Any? = null
    private var issued: String? = null

    @Synchronized
    fun start(): () -> String {
        val token = Any()
        issued?.let { retire(it, false) }
        active = token
        return {
            val id = "msg-" + UUID.randomUUID()
            synchronized(this) {
                if (active === token) issued = id else retire(id, false)
            }
            id
        }
    }

    @Synchronized
    fun leave() {
        active = null
        val id = issued
        issued = null
        if (id != null) retire(id, true)
    }

    companion object {
        fun retire(binder: IBinder?, callId: String, leavePage: Boolean) {
            if (binder == null) return
            runCatching { IAlphaAgentBroker.Stub.asInterface(binder)?.retireChatTurn(callId, leavePage) }
        }
    }
}

class ResilientAlphaAgentTransport(
    private val probe: BinderBrokerProbe,
    private val localBackend: LocalFirstAgentBackend = LocalFirstAgentBackend(),
    private val askBeforeActingProvider: () -> Boolean = { false },
) : AlphaAgentTransport {
    private val _connectionState = MutableStateFlow(
        AgentConnectionState(
            mode = TransportMode.LOCAL_FALLBACK,
            modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
            detail = "On-device local runtime",
        ),
    )
    override val connectionState: StateFlow<AgentConnectionState> = _connectionState.asStateFlow()
    @Volatile
    private var cachedConversation: Pair<ResidentSession?, String>? = null
    private val controlRead = AtomicLong()
    private val chatTurns = ChatTurnTickets(probe::retireChatTurn)
    override fun retireChatTurn() = chatTurns.leave()

    override val signInRequired get() = probe.signInRequired
    override val ownerSession: StateFlow<ResidentSession?>
        get() = probe.ownerSession
    override val conversationId: String?
        get() = cachedConversation?.takeIf { it.first === ownerSession.value }?.second

    override fun connect() {
        val bound = runCatching {
            probe.tryBind(
                onConnected = { statusJson ->
                    val parsedModel = parseModelFromStatusJson(statusJson)
                        ?: AlphaBinderContract.DEFAULT_LOCAL_MODEL
                    controlRead.incrementAndGet()
                    _connectionState.value = AgentConnectionState(
                        mode = TransportMode.BINDER_LIVE,
                        modelLabel = parsedModel,
                        detail = "Binder IPC · ${AlphaBinderContract.CORE_PACKAGE}",
                    )
                },
                onDisconnected = {
                    controlRead.incrementAndGet()
                    cachedConversation = null
                    _connectionState.value = AgentConnectionState(
                        mode = TransportMode.LOCAL_FALLBACK,
                        modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
                        detail = "On-device local runtime",
                    )
                },
            )
        }.getOrDefault(false)

        if (!bound) {
            _connectionState.value = AgentConnectionState(
                mode = TransportMode.LOCAL_FALLBACK,
                modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
                detail = "On-device local runtime",
            )
        }
    }

    override fun disconnect() {
        controlRead.incrementAndGet()
        retireChatTurn()
        cachedConversation = null
        runCatching { probe.unbind() }
        _connectionState.value = AgentConnectionState(
            mode = TransportMode.LOCAL_FALLBACK,
            modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
            detail = "On-device local runtime",
        )
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    override suspend fun refreshRuntimeStatus() {
        val previous = _connectionState.value
        if (previous.mode != TransportMode.BINDER_LIVE) return
        val read = controlRead.incrementAndGet()
        val sessions = ownerSession
        val current = sessions.value
        val displayed = previous.forResident(current)
        if (!_connectionState.compareAndSet(previous, displayed)) return
        val sender = when {
            current != null -> probe.forSession(current)
            sessions === ResidentSession.unavailable -> probe
            else -> return
        }
        val frame = BrokerRequestFrame(
            callId = nextCallId("ctrl"),
            method = "GET",
            path = AlphaBinderContract.PATH_CONTROL_STATE,
        )
        val reply = sender.request(frame)
        if (controlRead.get() != read || sessions.value !== current || reply?.isSuccess != true || reply.callId != frame.callId) return
        val summary = BinderJsonCodec.extractStringField(reply.bodyJson, "mode", "state", "status") ?: "Connected"
        _connectionState.compareAndSet(displayed, displayed.copy(controlBridgeStatus = summary, controlOwner = current))
    }

    override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
        return sendAssistantPrompt(prompt, threadId, emptyList(), emptyList())
    }

    override suspend fun sendAssistantPrompt(
        prompt: String,
        threadId: String?,
        attachments: List<String>,
        images: List<ChatImageAttachment>,
    ): AssistantAgentReply = sendAssistantPromptFor(ownerSession.value, prompt, threadId, images, attachments)

    override suspend fun sendAssistantPromptFor(
        session: ResidentSession?,
        prompt: String,
        threadId: String?,
        images: List<ChatImageAttachment>,
        attachments: List<String>,
        route: ConversationRoute,
        replyChoice: Boolean,
        calendarRequest: (String) -> CalendarSubmission?,
        admitDestination: (String?) -> Boolean,
    ): AssistantAgentReply {
        if (_connectionState.value.mode != TransportMode.BINDER_LIVE) throw AssistantSendFailure(AssistantSendProblem.OFFLINE)
        val sender = when {
            session != null -> probe.forSession(session)
            ownerSession === ResidentSession.unavailable -> probe
            else -> throw AssistantSendFailure(AssistantSendProblem.OFFLINE)
        }
        require(!replyChoice || (images.isEmpty() && attachments.isEmpty()))
        val call = chatTurns.start()
        val askBeforeActing = replyChoice || askBeforeActingProvider()
        val convId = when (route) {
            ConversationRoute.Latest -> resolveConversationId(sender, admitDestination)
            is ConversationRoute.New -> createConversation(sender)
            is ConversationRoute.Existing -> route.id.takeIf(AlphaIpcContract::isConversationId)
        } ?: throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        if (!admitDestination(convId)) throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        cachedConversation = session to convId
        val history = if (replyChoice) "" else (route as? ConversationRoute.New)?.earlierTurns.orEmpty()
        val wirePrompt = if (history.isBlank()) prompt else "Earlier in this chat:\n$history\n\n$prompt"
        val encodedId = java.net.URLEncoder.encode(convId, "UTF-8").replace("+", "%20")
        val calendar = if (!replyChoice && session != null && session === ownerSession.value) calendarRequest(convId) else null
        val clientMessageId = calendar?.clientMessageId
        val frame = BrokerRequestFrame(
            callId = call(),
            method = "POST",
            path = "${AlphaBinderContract.PATH_CONVERSATIONS}/$encodedId/messages",
            headersJson = when {
                replyChoice -> JSONObject(AssistantReplyEnvelope.headers).put(AlphaIpcContract.REPLY_CHOICE_HEADER, "1").toString()
                calendar == null -> AssistantReplyEnvelope.headers
                else -> JSONObject(AssistantReplyEnvelope.headers).apply {
                    put("X-Alpha-Calendar-Completion", "1")
                    if (calendar.ownerInput && !askBeforeActing && history.isBlank() && attachments.isEmpty() && images.isEmpty()) {
                        put("X-Alpha-Calendar-Owner", "1")
                    }
                }.toString()
            },
            bodyJson = BinderJsonCodec.buildConversationMessageBody(
                wirePrompt, threadId, attachments, images, askBeforeActing, clientMessageId,
            ),
        )
        val response = sender.request(frame, AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS)
        if (response == null) throw AssistantSendFailure(AssistantSendProblem.UNKNOWN)
        return requireLiveConversationReply(frame.callId, response, session, convId, clientMessageId)
    }

    private fun requireLiveConversationReply(
        callId: String,
        response: BrokerResponseFrame,
        session: ResidentSession?,
        conversationId: String,
        clientMessageId: String?,
    ): AssistantAgentReply = try {
        validatedConversationReply(callId, response, session, conversationId, clientMessageId)
    } catch (failure: Exception) {
        response.reviewedRead?.complete(null)
        throw failure
    }

    private fun validatedConversationReply(
        callId: String,
        response: BrokerResponseFrame,
        session: ResidentSession?,
        conversationId: String,
        clientMessageId: String?,
    ): AssistantAgentReply {
        if (response.errorCode != null || response.callId != callId) throw AssistantSendFailure(AssistantSendProblem.UNKNOWN)
        val terminal = runCatching { JSONObject(response.bodyJson) }.getOrElse { JSONObject() }
        val envelope = AssistantReplyEnvelope(terminal, response.status)
        val problem = envelope.problem
        val receipts = envelope.receipts(onlyVerified = problem != null, trustFallbackFlag = problem == null).mapIndexedNotNull { index, item ->
            if (item.title.isEmpty() || item.summary.isEmpty()) return@mapIndexedNotNull null
            ToolCallReceipt(
                id = item.id ?: "rcpt-live-$callId-$index",
                category = inferReceiptCategory(item.title),
                title = item.title,
                summary = item.summary,
                executionTier = item.tier ?: "Binder IPC",
                verified = item.verified,
            )
        }
        if (problem != null) {
            val reason = if (problem == AssistantSendProblem.UNKNOWN && receipts.isEmpty()) envelope.refusal ?: problem else problem
            throw AssistantSendFailure(reason, receipts)
        }
        val text = envelope.text
        if (text.isNullOrBlank() || AntiSlopGuard.containsCannedAck(text)) throw AssistantSendFailure(AssistantSendProblem.UNKNOWN)
        val origin = if (response.status == 200 && session != null && session === ownerSession.value && clientMessageId != null) {
            CalendarOrigin.confirmed(session, conversationId, clientMessageId, terminal)
        } else null
        return AssistantAgentReply(
            text = text, receipts = receipts, modelLabel = _connectionState.value.modelLabel, conversationId = conversationId,
            calendarOrigin = origin, messageId = origin?.let { terminal.getString("messageId") },
            reviewedRead = response.reviewedRead,
        )
    }

    private suspend fun resolveConversationId(
        sender: BinderBrokerProbe,
        admitDestination: (String?) -> Boolean,
    ): String {
        conversationId?.let { return it }
        val listResp = sender.request(
            BrokerRequestFrame(
                callId = nextCallId("conv-list"),
                method = "GET",
                path = AlphaBinderContract.PATH_CONVERSATIONS,
            ),
        ) ?: throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        if (!listResp.isSuccess) throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        val entries = runCatching { org.json.JSONObject(listResp.bodyJson.orEmpty()).getJSONArray("conversations") }.getOrNull()
            ?: throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        if (entries.length() == 0) {
            if (!admitDestination(null)) throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
            return createConversation(sender)
        }
        val existing = (entries.optJSONObject(0)?.opt("id") as? String)?.takeIf(AlphaIpcContract::isConversationId)
            ?: throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        return existing
    }

    private suspend fun createConversation(sender: BinderBrokerProbe): String {
        val createResp = sender.request(
            BrokerRequestFrame(
                callId = nextCallId("conv-new"),
                method = "POST",
                path = AlphaBinderContract.PATH_CONVERSATIONS,
                bodyJson = BinderJsonCodec.buildConversationCreateBody(),
            ),
        ) ?: throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        if (!createResp.isSuccess) throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        val created = BinderJsonCodec.extractConversationId(createResp.bodyJson, creating = true)
            ?: throw AssistantSendFailure(AssistantSendProblem.UNAVAILABLE)
        return created
    }

    override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null

    override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
        if (_connectionState.value.mode == TransportMode.BINDER_LIVE) {
            val frame = BrokerRequestFrame(
                callId = nextCallId("note"),
                method = "POST",
                path = AlphaBinderContract.PATH_NOTES_ASK,
                bodyJson = BinderJsonCodec.buildNoteAskRequestBody(title, body, uncheckedItems),
            )
            val session = ownerSession.value
            val sender = when {
                session != null -> probe.forSession(session)
                ownerSession === ResidentSession.unavailable -> probe
                else -> return localBackend.analyzeNote(title, body, uncheckedItems)
            }
            val response = try {
                sender.request(frame)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (response?.isSuccess == true) {
                val summary = BinderJsonCodec.extractStringField(response.bodyJson, "summary", "reply", "text")
                if (!summary.isNullOrBlank() && !AntiSlopGuard.containsCannedAck(summary)) {
                    val actions = BinderJsonCodec.extractStringArrayField(response.bodyJson, "actionItems")
                    return NoteAgentAnalysis(
                        summary = summary,
                        actionItems = actions,
                        modelLabel = _connectionState.value.modelLabel,
                    )
                }
            }
        }
        return localBackend.analyzeNote(title, body, uncheckedItems)
    }

    private fun inferReceiptCategory(title: String): ToolReceiptCategory {
        val lower = title.lowercase()
        return when {
            lower.contains("calendar") -> ToolReceiptCategory.CALENDAR
            lower.contains("message") || lower.contains("sms") -> ToolReceiptCategory.MESSAGES
            lower.contains("note") -> ToolReceiptCategory.NOTES
            lower.contains("phone") && !lower.contains("phone use") -> ToolReceiptCategory.CONTACTS
            else -> ToolReceiptCategory.PHONE_USE
        }
    }

    private fun nextCallId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"

    companion object {
        internal fun parseModelFromStatusJson(statusJson: String?): String? {
            return BinderJsonCodec.extractStringField(statusJson, "model", "localModel")
        }
    }
}

/**
 * Android Binder implementation binding to `ai.alphacompute.ipc.ACTION_AGENT_BROKER` on `AlphaCore`.
 * Implements both `getStatusJson()` and async `request(...)` with oneway `IAlphaRequestCallback`
 * handling inline bodies and `ParcelFileDescriptor` transfers. Falls back cleanly if `AlphaCore`
 * is absent or denies binding.
 */
class AndroidBinderBrokerProbe(private val context: Context) : BinderBrokerProbe {
    private var sessions: ResidentSessions? = null

    private fun watch(): ResidentSessions = synchronized(bindLock) {
        sessions ?: ResidentSessions().also {
            sessions = it
            it.bind(remoteBinder)
        }
    }

    override val signInRequired get() = watch().signInRequired
    override val agentStartReview get() = watch().agentStartReview
    override val ownerSession: StateFlow<ResidentSession?>
        get() = watch().session
    val firstOwner get() = watch().firstOwner
    val alertSession: StateFlow<AlertSession?>
        get() = watch().alertSession

    private val bindLock = Any()
    private var connection: ServiceConnection? = null
    @Volatile
    private var remoteBinder: IBinder? = null
    @Volatile
    private var isBound: Boolean = false
    @Volatile
    private var wantsBinding: Boolean = false
    @Volatile
    private var onConnectedCallback: ((String?) -> Unit)? = null
    @Volatile
    private var onDisconnectedCallback: (() -> Unit)? = null
    private var connectSignal: CompletableDeferred<IBinder?> = CompletableDeferred()

    override val isConnected: Boolean
        get() = isBound && remoteBinder?.isBinderAlive == true

    override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
        synchronized(bindLock) {
            wantsBinding = true
            onConnectedCallback = onConnected
            onDisconnectedCallback = onDisconnected
            if (isBound && connection != null && remoteBinder?.isBinderAlive == true) {
                return true
            }
            if (isBound && connection != null && remoteBinder == null) {
                return true
            }
            if (isBound && connection != null && remoteBinder?.isBinderAlive == false) {
                releaseDeadBindingLocked()
            }
            return bindInternalLocked()
        }
    }

    private fun bindInternalLocked(): Boolean {
        if (!AlphaCrossAppIntents.hasTrustedCore(context)) return false
        if (connectSignal.isCompleted) {
            connectSignal = CompletableDeferred()
        }
        val intent = Intent(AlphaBinderContract.ACTION_AGENT_BROKER).apply {
            setPackage(AlphaBinderContract.CORE_PACKAGE)
        }
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val callback: ((String?) -> Unit)?
                synchronized(bindLock) {
                    if (!isBound || connection !== this) {
                        return
                    }
                    remoteBinder = service
                    sessions?.bind(service)
                    callback = onConnectedCallback
                    if (!connectSignal.isCompleted) {
                        connectSignal.complete(service)
                    }
                }
                val statusJson = service?.let { queryStatusJson(it) }
                synchronized(bindLock) {
                    if (connection === this && remoteBinder === service && callback === onConnectedCallback) {
                        callback?.invoke(statusJson)
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                val callback: (() -> Unit)?
                synchronized(bindLock) {
                    if (connection !== this) return
                    remoteBinder = null
                    sessions?.bind(null)
                    connectSignal = CompletableDeferred()
                    callback = onDisconnectedCallback
                }
                callback?.invoke()
            }

            override fun onBindingDied(name: ComponentName?) {
                val callback: (() -> Unit)?
                val shouldRebind: Boolean
                synchronized(bindLock) {
                    if (connection !== this) return
                    releaseDeadBindingLocked()
                    callback = onDisconnectedCallback
                    shouldRebind = wantsBinding
                }
                callback?.invoke()
                if (shouldRebind) {
                    synchronized(bindLock) {
                        if (wantsBinding && !isBound) {
                            bindInternalLocked()
                        }
                    }
                }
            }

            override fun onNullBinding(name: ComponentName?) {
                val callback: (() -> Unit)?
                synchronized(bindLock) {
                    if (connection !== this) return
                    releaseDeadBindingLocked()
                    if (!connectSignal.isCompleted) {
                        connectSignal.complete(null)
                    }
                    callback = onDisconnectedCallback
                }
                callback?.invoke()
            }
        }
        return try {
            val bound = context.applicationContext.bindService(
                intent,
                serviceConnection,
                AlphaBinderContract.agentBrokerBindFlags(),
            )
            if (bound) {
                connection = serviceConnection
                isBound = true
            } else {
                runCatching { context.applicationContext.unbindService(serviceConnection) }
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(null)
                }
            }
            bound
        } catch (_: SecurityException) {
            if (!connectSignal.isCompleted) {
                connectSignal.complete(null)
            }
            false
        } catch (_: IllegalArgumentException) {
            if (!connectSignal.isCompleted) {
                connectSignal.complete(null)
            }
            false
        }
    }

    private fun releaseDeadBindingLocked() {
        sessions?.bind(null)
        val conn = connection
        connection = null
        isBound = false
        remoteBinder = null
        if (conn != null) {
            runCatching { context.applicationContext.unbindService(conn) }
        }
        connectSignal.complete(null)
        connectSignal = CompletableDeferred()
    }

    private suspend fun awaitLiveBinder(waitTimeoutMs: Long = 2_000L): IBinder? {
        val current = remoteBinder
        if (current != null && current.isBinderAlive) {
            return current
        }
        val signal: CompletableDeferred<IBinder?>?
        val callback: (() -> Unit)?
        synchronized(bindLock) {
            val fresh = remoteBinder
            if (fresh != null && fresh.isBinderAlive) {
                return fresh
            }
            if (fresh != null && !fresh.isBinderAlive) {
                releaseDeadBindingLocked()
                callback = onDisconnectedCallback
            } else {
                callback = null
            }
            if (!wantsBinding) {
                signal = null
            } else {
                if (!isBound && !bindInternalLocked()) {
                    signal = null
                } else {
                    signal = connectSignal
                }
            }
        }
        callback?.invoke()
        val pending = signal ?: return null
        val boundBinder = withTimeoutOrNull(waitTimeoutMs) { pending.await() }
        return boundBinder?.takeIf { it.isBinderAlive }
    }

    private fun recoverDeadBinder(deadBinder: IBinder) {
        val callback: (() -> Unit)?
        val shouldRebind: Boolean
        synchronized(bindLock) {
            if (remoteBinder !== deadBinder) return
            releaseDeadBindingLocked()
            callback = onDisconnectedCallback
            shouldRebind = wantsBinding
        }
        callback?.invoke()
        if (shouldRebind) {
            synchronized(bindLock) {
                if (wantsBinding && !isBound) {
                    bindInternalLocked()
                }
            }
        }
    }

    override fun unbind() {
        synchronized(bindLock) {
            wantsBinding = false
            onConnectedCallback = null
            onDisconnectedCallback = null
            releaseDeadBindingLocked()
        }
    }

    override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
        val binder = awaitLiveBinder(minOf(timeoutMs, 2_000L)) ?: return null
        val firstAttempt = executeTransact(binder, frame, timeoutMs)
        if (firstAttempt != null || !wantsBinding) {
            return firstAttempt
        }
        if (binder.isBinderAlive) {
            return null
        }
        val rebound = awaitLiveBinder(minOf(timeoutMs, 2_000L)) ?: return null
        return executeTransact(rebound, frame, timeoutMs)
    }

    override fun retireChatTurn(callId: String, leavePage: Boolean) =
        ChatTurnTickets.retire(remoteBinder, callId, leavePage)

    suspend fun collectCalendarCompletion(
        session: ResidentSession,
        origin: CalendarOrigin,
        current: () -> Boolean,
        persist: suspend (CalendarCompletion) -> Boolean,
    ): Boolean {
        if (!origin.matches(session)) return false
        val binder = remoteBinder ?: return false
        val broker = IAlphaAgentBroker.Stub.asInterface(binder) ?: return false
        return pullCalendarCompletion(broker, origin, {
            remoteBinder === binder && ownerSession.value === session && current() && AlphaCrossAppIntents.isUnlocked(context)
        }, persist)
    }

    internal suspend fun requestInSession(
        session: ResidentSession,
        frame: BrokerRequestFrame,
        timeoutMs: Long,
    ): BrokerResponseFrame? {
        val binder = remoteBinder ?: return null
        val chat = if (context.packageName == "ai.alphacompute.native.assistant" && frame.method == "POST" &&
            frame.callId.startsWith("msg-")) {
            Regex("/api/conversations/([a-zA-Z0-9._:-]{1,256})/messages").matchEntire(frame.path)?.groupValues?.get(1)
        } else null
        if (chat == null || frame.bodyJson == null) return executeTransact(binder, frame, timeoutMs, session)

        // Only this exact message request can receive the late result. Leave the unary callback single-use.
        val (sub, scoped) = frame.withReadSubscription()
        val broker = IAlphaAgentBroker.Stub.asInterface(binder) ?: return null
        val result = CompletableDeferred<String?>()
        val callback = object : IAlphaEventCallback.Stub() {
            override fun onEvent(subId: String, index: Long, eventJson: String?) {
                if (subId != sub || index != 1L || result.isCompleted) return
                result.complete(if (remoteBinder === binder && session === ownerSession.value &&
                    AlphaCrossAppIntents.isUnlocked(context)) {
                    val data = runCatching { org.json.JSONObject(eventJson ?: "") }.getOrNull()
                    if (data?.opt("conversationId") == chat) (data.opt("text") as? String)?.takeIf { it.isNotBlank() } else null
                } else null)
            }

            override fun onEnd(subId: String, kind: String?, failCode: String?) {
                if (subId == sub) result.complete(null)
            }
        }
        var retained = false
        try {
            // Cancellation can win the return dispatch after Core has registered the callback.
            result.invokeOnCompletion {
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
                    runCatching { broker.unsubscribeEvents(sub) }
                })
            }
            try {
                withContext(Dispatchers.IO) { broker.subscribeEvents(sub, "assistant-read", frame.callId, callback) }
            } catch (_: DeadObjectException) {
                recoverDeadBinder(binder)
                return null
            } catch (_: RemoteException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
            val response = executeTransact(binder, scoped, timeoutMs, session)
            if (response?.isSuccess == true && runCatching {
                    val actions = org.json.JSONObject(response.bodyJson).optJSONArray("actionResults")
                    actions != null && (0 until actions.length()).any {
                        actions.optJSONObject(it)?.opt("action") == "PROPOSE_DEVICE_ACTION"
                    }
                }.getOrDefault(false)) {
                response.reviewedRead = result
                retained = true
            }
            return response
        } finally {
            if (!retained) result.complete(null)
        }
    }

    private suspend fun executeTransact(
        binder: IBinder,
        frame: BrokerRequestFrame,
        timeoutMs: Long,
        session: ResidentSession? = null,
    ): BrokerResponseFrame? {
        if (!binder.isBinderAlive) {
            recoverDeadBinder(binder)
            return null
        }

        val broker = IAlphaAgentBroker.Stub.asInterface(binder) ?: return null
        return try {
            frame.exchangeAgentFrame(
                timeoutMs, ownerSession, session,
                bindingCurrent = { session == null || remoteBinder === binder },
                abort = { broker.abort(it) },
            ) { payload, callback ->
                if (AlphaBinderContract.requiresInteractiveScreen(frame.path) && !AlphaCrossAppIntents.isUnlocked(context)) {
                    throw IOException("Screen locked")
                }
                broker.request(
                    frame.callId, frame.method, frame.path, payload.inlineBody(),
                    payload.bodyFd(), frame.headersJson, callback,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DeadObjectException) {
            recoverDeadBinder(binder)
            null
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun queryStatusJson(binder: IBinder): String? = try {
        IAlphaAgentBroker.Stub.asInterface(binder)?.getStatusJson()
    } catch (_: RemoteException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

/**
 * Convenience factory used by each standalone flagship app to create its independent agent transport.
 */
object AlphaAgentTransportFactory {
    fun create(context: Context): AlphaAgentTransport {
        val appContext = context.applicationContext
        return ResilientAlphaAgentTransport(
            probe = AndroidBinderBrokerProbe(appContext),
            localBackend = LocalFirstAgentBackend(),
            askBeforeActingProvider = { AlphaShareChoices.readAskBeforeActing(appContext) },
        )
    }
}

/**
 * Safe cross-app intent helpers (never throws ActivityNotFoundException on stock emulators).
 */
object AlphaCrossAppIntents {
    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    class VoiceEntry {
        private var requestedAt: Long? = null

        fun request(now: Long, unlocked: Boolean) {
            requestedAt = now.takeIf { unlocked }
        }

        fun retire() {
            requestedAt = null
        }

        fun take(now: Long, unlocked: Boolean): Boolean {
            val started = requestedAt ?: return false
            retire()
            return unlocked && now - started in 0L..5_000L
        }
    }

    private const val OVERLAY_PACKAGE = "ai.alphacompute.os.overlay"

    fun trustedAskTarget(packageName: String) = ComponentName(packageName, "$packageName.AlphaTrustedAsk")

    fun hasTrustedCore(context: Context): Boolean = sameSigner(context, AlphaBinderContract.CORE_PACKAGE)

    internal fun openAlphaSettings(context: Context, account: Boolean = false): Boolean = runCatching {
        val settings = AlphaThemeContract.SETTINGS_PACKAGE
        if (!isUnlocked(context) || !hasTrustedCore(context) || !sameSigner(context, settings)) return false
        val intent = Intent("$settings.OPEN").setPackage(settings).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (account) intent.putExtra("$settings.EXTRA_ROUTE", "account")
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun isTrustedAsk(context: Context, intent: Intent): Boolean =
        intent.component == trustedAskTarget(context.packageName) && hasTrustedCore(context)

    private fun sameSigner(context: Context, otherPackage: String): Boolean =
        context.packageManager.checkSignatures(context.packageName, otherPackage) ==
            android.content.pm.PackageManager.SIGNATURE_MATCH

    fun onScreenOff(context: Context, action: () -> Unit): AutoCloseable {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) action()
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return AutoCloseable { context.unregisterReceiver(receiver) }
    }

    fun isUnlocked(context: Context): Boolean = AlphaIpcContract.isInteractiveAndUnlocked(context)

    suspend fun canResolve(context: Context, action: String): Boolean = withContext(Dispatchers.Default) {
        val intent = Intent(action)
        context.packageManager.resolveActivity(intent, 0) != null
    }

    data class AskAlphaLaunchSpec(
        val action: String,
        val initialPrompt: String?,
        val startVoice: Boolean,
        val webUri: String? = null,
        val webTitle: String? = null,
        val sourcePackage: String? = null,
        val attachmentUriStrings: List<String> = emptyList(),
        val attachmentMimeType: String? = null,
    )

    fun buildAskAlphaLaunchSpecs(
        initialPrompt: String? = null,
        startVoice: Boolean = false,
        webUri: String? = null,
        webTitle: String? = null,
        sourcePackage: String? = null,
        attachmentUriStrings: List<String> = emptyList(),
        attachmentMimeType: String? = null,
    ): List<AskAlphaLaunchSpec> {
        val cleaned = initialPrompt?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebUri = webUri?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebTitle = webTitle?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPkg = sourcePackage?.trim()?.takeIf { it.isNotEmpty() }
        val cleanUris = attachmentUriStrings.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanMime = attachmentMimeType?.trim()?.takeIf { it.isNotEmpty() }
        val voice = cleaned == null && cleanWebUri == null && cleanUris.isEmpty() && startVoice
        return listOf(
            AskAlphaLaunchSpec(
                action = AlphaBinderContract.ACTION_ASK_ALPHA,
                initialPrompt = cleaned,
                startVoice = voice,
                webUri = cleanWebUri,
                webTitle = cleanWebTitle,
                sourcePackage = cleanPkg,
                attachmentUriStrings = cleanUris,
                attachmentMimeType = cleanMime,
            ),
            AskAlphaLaunchSpec(
                action = AlphaBinderContract.ACTION_TEXT_ASK,
                initialPrompt = cleaned,
                startVoice = voice,
                webUri = cleanWebUri,
                webTitle = cleanWebTitle,
                sourcePackage = cleanPkg,
                attachmentUriStrings = cleanUris,
                attachmentMimeType = cleanMime,
            ),
        )
    }

    /** The intent that asks Core's floating overlay to open Ask Alpha over this app, the same sheet its pill opens. */
    fun buildCoreAskAlphaIntent(
        initialPrompt: String? = null,
        startVoice: Boolean = false,
        webUri: String? = null,
        webTitle: String? = null,
        sourcePackage: String? = null,
    ): Intent {
        val cleaned = initialPrompt?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebUri = webUri?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebTitle = webTitle?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPkg = sourcePackage?.trim()?.takeIf { it.isNotEmpty() }
        return Intent(AlphaBinderContract.ACTION_CORE_ASK_ALPHA)
            .setClassName(AlphaBinderContract.CORE_PACKAGE, AlphaBinderContract.CORE_OVERLAY_SERVICE)
            .putExtra("requested_elapsed_ms", android.os.SystemClock.elapsedRealtime())
            .apply {
                if (cleaned != null) putExtra(AlphaBinderContract.EXTRA_PROMPT, cleaned)
                if (cleaned == null && cleanWebUri == null && startVoice) putExtra(AlphaBinderContract.EXTRA_START_VOICE, true)
                if (cleanWebUri != null) putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_URI, cleanWebUri)
                if (cleanWebTitle != null) putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_TITLE, cleanWebTitle)
                if (cleanPkg != null) putExtra(AlphaBinderContract.EXTRA_ASSIST_PACKAGE, cleanPkg)
            }
    }

    fun launchAskAlpha(
        context: Context,
        initialPrompt: String? = null,
        startVoice: Boolean = false,
        webUri: String? = null,
        webTitle: String? = null,
        sourcePackage: String? = null,
        attachmentUris: List<android.net.Uri> = emptyList(),
        attachmentMimeType: String? = null,
    ): Boolean {
        val resolvedPkg = sourcePackage?.trim()?.takeIf { it.isNotEmpty() } ?: context.packageName
        if (attachmentUris.isEmpty() && webUri.isNullOrBlank() && sameSigner(context, AlphaBinderContract.CORE_PACKAGE)) {
            val core = runCatching {
                context.startService(
                    buildCoreAskAlphaIntent(
                        initialPrompt = initialPrompt,
                        startVoice = startVoice,
                        webUri = webUri,
                        webTitle = webTitle,
                        sourcePackage = resolvedPkg,
                    ),
                ) != null
            }.getOrDefault(false)
            if (core) return true
        }
        if (!sameSigner(context, OVERLAY_PACKAGE)) return false
        val uriStrings = attachmentUris.map { it.toString() }
        for (spec in buildAskAlphaLaunchSpecs(
            initialPrompt = initialPrompt,
            startVoice = startVoice,
            webUri = webUri,
            webTitle = webTitle,
            sourcePackage = resolvedPkg,
            attachmentUriStrings = uriStrings,
            attachmentMimeType = attachmentMimeType,
        )) {
            val intent = Intent(spec.action).apply {
                component = trustedAskTarget(OVERLAY_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (spec.initialPrompt != null) {
                    putExtra(AlphaBinderContract.EXTRA_PROMPT, spec.initialPrompt)
                }
                if (spec.startVoice) {
                    putExtra(AlphaBinderContract.EXTRA_START_VOICE, true)
                }
                if (spec.webUri != null) {
                    putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_URI, spec.webUri)
                }
                if (spec.webTitle != null) {
                    putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_TITLE, spec.webTitle)
                }
                if (spec.sourcePackage != null) {
                    putExtra(AlphaBinderContract.EXTRA_ASSIST_PACKAGE, spec.sourcePackage)
                }
                if (attachmentUris.isNotEmpty()) {
                    if (spec.attachmentMimeType != null) {
                        type = spec.attachmentMimeType
                    }
                    if (attachmentUris.size == 1) {
                        putExtra(Intent.EXTRA_STREAM, attachmentUris.first())
                    } else {
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(attachmentUris))
                    }
                    AlphaIntentUriGrants.attachReadUris(this, attachmentUris)
                }
            }
            val started = runCatching {
                if (context.packageManager.resolveActivity(intent, 0) != null) {
                    context.startActivity(intent)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (started) return true
        }
        return false
    }
}
