package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.ipc.AlphaSuitePolicy
import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy
import ai.alphacompute.nativeapp.common.ipc.ReviewedEmail
import ai.alphacompute.notifications.NotificationPrivacyFilter
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.DigestBundle
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.NotificationDigestEntry
import ai.alphacompute.os.overlay.model.NotificationPrivacyState
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.PhoneUseStep
import ai.alphacompute.os.overlay.model.StepReadbackStatus
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin wire contract & JSON payload framing matching `IAlphaAgentBroker.aidl`
 * and `AlphaIpcContract.java` for live Binder IPC between `alpha-overlay` and the resident
 * Alpha agent (`ai.alphacompute.ipc.ACTION_AGENT_BROKER`).
 */
object AlphaOverlayBrokerProtocol {
    const val ACTION_AGENT_BROKER: String = "ai.alphacompute.ipc.ACTION_AGENT_BROKER"
    const val CORE_PACKAGE: String = "ai.alphacompute.alphaphone"

    const val BROKER_DESCRIPTOR: String = "ai.alphacompute.ipc.IAlphaAgentBroker"
    const val REQUEST_CALLBACK_DESCRIPTOR: String = "ai.alphacompute.ipc.IAlphaRequestCallback"

    /** AIDL transaction codes matching declaration order in `IAlphaAgentBroker.aidl`. */
    const val TRANSACTION_GET_STATUS_JSON: Int = 1 // IBinder.FIRST_CALL_TRANSACTION + 0
    const val TRANSACTION_LIFECYCLE_COMMAND: Int = 2 // IBinder.FIRST_CALL_TRANSACTION + 1
    const val TRANSACTION_REQUEST: Int = 3 // IBinder.FIRST_CALL_TRANSACTION + 2
    const val TRANSACTION_REQUEST_STREAM: Int = 4 // IBinder.FIRST_CALL_TRANSACTION + 3
    const val TRANSACTION_ABORT: Int = 5 // IBinder.FIRST_CALL_TRANSACTION + 4

    /** AIDL callback codes matching `IAlphaRequestCallback.aidl`. */
    const val CALLBACK_ON_RESPONSE: Int = 1 // IBinder.FIRST_CALL_TRANSACTION + 0
    const val CALLBACK_ON_ERROR: Int = 2 // IBinder.FIRST_CALL_TRANSACTION + 1

    /** Resident agent HTTP-over-Binder endpoints for conversations, chat, control, and notifications. */
    const val PATH_CONVERSATIONS: String = "/api/conversations"
    const val PATH_CHAT: String = "/api/chat"
    const val PATH_CONTROL_STATE: String = "/api/alpha/control/state"
    const val PATH_CONTROL_LEASE: String = "/api/alpha/control/lease"
    const val PATH_CONTROL_STOP: String = "/api/alpha/control/stop"
    const val DEFAULT_NOTIFICATIONS_LIMIT: Int = 32
    const val PATH_NOTIFICATIONS_FEED: String =
        "/api/notifications?nativeTransport=true&afterSequence=0&limit=$DEFAULT_NOTIFICATIONS_LIMIT"

    const val DEFAULT_STOP_REASON: String = "kill_switch"
    const val DEFAULT_TIMEOUT_MS: Long = 2_000L
    const val CHAT_TIMEOUT_MS: Long = 30_000L
    const val INLINE_BODY_LIMIT_BYTES: Int = 65_536
    const val MAX_PFD_BODY_BYTES: Int = 16 * 1024 * 1024
    const val MAX_METADATA_BYTES: Int = 64 * 1024
    const val NO_AI_ENGINE_MESSAGE: String =
        "No AI engine configured. Sign in to Alpha Cloud or add an API key in Alpha Settings."
    const val EMPTY_RESPONSE_MESSAGE: String = "Alpha Core returned an empty response."
    const val INSUFFICIENT_CREDITS_MESSAGE: String =
        "Cloud access is unavailable. Check your account in Alpha Settings."
    const val PROVIDER_ISSUE_MESSAGE: String =
        "The AI provider could not reply right now. Try again in a moment."
    const val OFFLINE_NETWORK_MESSAGE: String =
        "No internet connection. Connect to Wi-Fi or mobile data and try again."
    const val MISSING_CAPABILITY_MESSAGE: String =
        "The current AI engine does not support this request. Check your AI engine in Alpha Settings."

    private val FUNDING_CODES = setOf(
        "insufficient_credits", "allowance_exhausted", "out_of_funds", "credit_exhausted",
        "insufficient_quota", "billing_hard_limit_reached",
    )

    private val HIDDEN_FORMAT_CHARS_REGEX = Regex("\\p{Cf}")
    private val ASCII_CONTROL_CHARS_REGEX = Regex("[\\u0000-\\u001F\\u007F]")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val RAW_ERROR_TOKEN_REGEX = Regex("^[A-Z][A-Z0-9_]{2,}$")
    private const val MAX_DIGEST_SUMMARY_CHARS: Int = 220
    internal const val MAX_SCAN_NOTIFICATIONS: Int = 256
    internal const val MAX_DIGEST_ENTRIES: Int = 64

    /** System host / shell / self packages that should never be surfaced as foreground reading targets. */
    private val IGNORED_CONTEXT_PACKAGES: Set<String> = setOf(
        "ai.alphacompute.os.overlay",
        "com.android.shell",
        "com.android.systemui",
        "android",
    )

    /** One framed `IAlphaAgentBroker.request(...)` call payload. */
    data class BrokerRequestFrame(
        val callId: String,
        val method: String,
        val path: String,
        val inlineBody: ByteArray?,
        val headersJson: String,
    ) {
        val bodyUtf8: String
            get() = inlineBody?.toString(StandardCharsets.UTF_8).orEmpty()
    }

    /** Parsed `/api/alpha/control/state` live snapshot from the resident agent. */
    data class BrokerControlSnapshot(
        val leaseActive: Boolean,
        val leaseRevoked: Boolean = false,
        val killed: Boolean = false,
        val leaseId: Int = 0,
        val packageName: String,
        val usedOps: Int,
        val maxOps: Int,
        val latestSnapId: Int = 0,
        val surface: ExecutionSurface,
        val displayId: Int,
        val tier: ControlLadderTier,
        val takeoverPaused: Boolean,
        val takeoverTrigger: TakeoverTrigger,
        val needsReconcile: Boolean = false,
        val steps: List<PhoneUseStep> = emptyList(),
        val hasStepData: Boolean = false,
        val takeoverId: String? = null,
    )

    /** Honest outcome for live control stop / takeover resume actions over Binder. */
    sealed interface BrokerControlActionOutcome {
        data class Accepted(val snapshot: BrokerControlSnapshot? = null) : BrokerControlActionOutcome
        data class Unavailable(val reason: String) : BrokerControlActionOutcome
        data class Rejected(val status: Int, val message: String) : BrokerControlActionOutcome
    }

    /** Honest outcome for live `/api/notifications` digest fetches over Binder. */
    sealed interface BrokerNotificationsFeedOutcome {
        data class Loaded(val entries: List<NotificationDigestEntry>, val partial: Boolean = false) : BrokerNotificationsFeedOutcome
        data class Unavailable(val reason: String) : BrokerNotificationsFeedOutcome
        data class Failed(val status: Int, val message: String) : BrokerNotificationsFeedOutcome
    }

    /** Parsed `/api/chat` live reply from the resident agent. */
    data class BrokerChatReply(
        val text: String,
        val receipts: List<AssistToolReceipt>,
    )

    /** Recovery destination surfaced alongside calm error notices when Settings action helps. */
    enum class ChatFailureAction {
        NONE,
        OPEN_SETTINGS_ACCOUNT,
        OPEN_SETTINGS_AI,
    }

    /** Honest outcome for a live `/api/chat` request over `IAlphaAgentBroker`. */
    sealed interface BrokerChatOutcome {
        data class Success(val reply: BrokerChatReply) : BrokerChatOutcome
        data class Unavailable(val reason: String) : BrokerChatOutcome
        data class Failed(
            val status: Int,
            val message: String,
            val action: ChatFailureAction = ChatFailureAction.NONE,
        ) : BrokerChatOutcome
    }

    /** Normalized Share Sheet payload extracted from `ACTION_SEND` / `ACTION_SEND_MULTIPLE`. */
    data class SharedPromptPayload(
        val draftPrompt: String,
        val attachments: List<String>,
        val context: ActiveAppContext,
    )

    /** Unified image payload matching Alpha Photos-to-Chat `{ data, mimeType, name }` contract. */
    data class OverlayImageAttachment(
        val data: String,
        val mimeType: String,
        val name: String,
    )

    /** Builds a `GET /api/conversations` Binder frame to resolve the active Ask Alpha conversation. */
    fun buildConversationListRequest(callId: String): BrokerRequestFrame = BrokerRequestFrame(
        callId = callId,
        method = "GET",
        path = PATH_CONVERSATIONS,
        inlineBody = null,
        headersJson = defaultHeadersJson(),
    )

    /** Builds a `POST /api/conversations` Binder frame matching Core Ask Alpha conversation creation. */
    fun buildConversationCreateRequest(
        callId: String,
        title: String = "Ask Alpha",
    ): BrokerRequestFrame {
        val payload = JSONObject().put("title", title.trim().ifEmpty { "Ask Alpha" }).toString()
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CONVERSATIONS,
            inlineBody = payload.toByteArray(StandardCharsets.UTF_8),
            headersJson = defaultHeadersJson(),
        )
    }

    /**
     * Builds a unified `POST /api/conversations/{id}/messages` Binder frame matching Alpha's
     * Photos-to-Chat `{ text, images: [{ data, mimeType, name }], metadata }` vision contract.
     */
    fun buildConversationMessageRequest(
        callId: String,
        conversationId: String,
        prompt: String,
        activeContext: ActiveAppContext? = null,
        images: List<OverlayImageAttachment> = emptyList(),
        sharedAttachments: List<String> = emptyList(),
        askBeforeActing: Boolean = false,
        reviewedEmail: ReviewedEmail? = null,
    ): BrokerRequestFrame {
        require(reviewedEmail == null || (images.isEmpty() && sharedAttachments.isEmpty() && activeContext == null))
        val safeId = java.net.URLEncoder.encode(conversationId.trim(), "UTF-8").replace("+", "%20")
        val root = JSONObject().put("text", prompt.trim())
        val validImages = images.filter { it.data.isNotBlank() && it.mimeType.isNotBlank() && it.name.isNotBlank() }
        if (validImages.isNotEmpty()) {
            val imageArray = JSONArray()
            for (img in validImages) {
                imageArray.put(
                    JSONObject()
                        .put("data", img.data)
                        .put("mimeType", img.mimeType)
                        .put("name", img.name),
                )
            }
            root.put("images", imageArray)
        }
        val metadata = JSONObject().put("source", "os-overlay")
        if (reviewedEmail != null) metadata.put("reviewedEmail", JSONObject(reviewedEmail.json))
        if (askBeforeActing || reviewedEmail != null) {
            metadata.put("askBeforeActing", true)
        }
        if (activeContext != null) {
            if (activeContext.packageName.isNotBlank()) {
                metadata.put("contextPackage", activeContext.packageName)
            }
            if (activeContext.appName.isNotBlank()) {
                metadata.put("contextLabel", activeContext.appName)
            }
            if (!activeContext.webUri.isNullOrBlank()) {
                metadata.put("webUri", activeContext.webUri)
            }
        }
        val safeRefs = sharedAttachments
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
            .distinct()
        if (safeRefs.isNotEmpty()) {
            val array = JSONArray()
            safeRefs.forEach { array.put(it) }
            metadata.put("attachments", array)
            if (metadata.toString().toByteArray(StandardCharsets.UTF_8).size > MAX_METADATA_BYTES) {
                metadata.remove("attachments")
            }
        }
        root.put("metadata", metadata)
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = "$PATH_CONVERSATIONS/$safeId/messages",
            inlineBody = root.toString().toByteArray(StandardCharsets.UTF_8),
            headersJson = defaultHeadersJson(),
        )
    }

    /** Parses a conversation ID from `GET /api/conversations` or `POST /api/conversations` JSON. */
    fun parseConversationId(rawJson: String): String? = runCatching {
        val root = JSONObject(rawJson)
        val created = root.optJSONObject("conversation")?.optString("id", "")?.trim().orEmpty()
        if (created.isNotEmpty()) return@runCatching created
        val list = root.optJSONArray("conversations")
        if (list != null) {
            for (i in 0 until list.length()) {
                val id = list.optJSONObject(i)?.optString("id", "")?.trim().orEmpty()
                if (id.isNotEmpty()) return@runCatching id
            }
        }
        root.optString("id", "").trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** Builds a `POST /api/chat` Binder frame for Ask Alpha (legacy fallback + unified image fields). */
    fun buildChatRequest(
        callId: String,
        prompt: String,
        activeContext: ActiveAppContext? = null,
        sharedAttachments: List<String> = emptyList(),
        images: List<OverlayImageAttachment> = emptyList(),
        askBeforeActing: Boolean = false,
    ): BrokerRequestFrame {
        val root = JSONObject()
            .put("message", prompt.trim())
            .put("source", "os-overlay")
        if (askBeforeActing) {
            root.put("metadata", JSONObject().put("askBeforeActing", true))
        }
        if (activeContext != null) {
            if (activeContext.packageName.isNotBlank()) {
                root.put("contextPackage", activeContext.packageName)
            }
            if (activeContext.appName.isNotBlank()) {
                root.put("contextLabel", activeContext.appName)
            }
            if (!activeContext.webUri.isNullOrBlank()) {
                root.put("webUri", activeContext.webUri)
            }
        }
        val cleanAttachments = sharedAttachments.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanAttachments.isNotEmpty()) {
            val array = JSONArray()
            cleanAttachments.forEach { array.put(it) }
            root.put("attachments", array)
        }
        val validImages = images.filter { it.data.isNotBlank() && it.mimeType.isNotBlank() && it.name.isNotBlank() }
        if (validImages.isNotEmpty()) {
            val imageArray = JSONArray()
            for (img in validImages) {
                imageArray.put(
                    JSONObject()
                        .put("data", img.data)
                        .put("mimeType", img.mimeType)
                        .put("name", img.name),
                )
            }
            root.put("images", imageArray)
        }
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CHAT,
            inlineBody = root.toString().toByteArray(StandardCharsets.UTF_8),
            headersJson = defaultHeadersJson(),
        )
    }

    /** Converts internal `IAlphaAgentBroker` error codes/messages into clean user-facing copy. */
    fun formatBrokerErrorMessage(
        errorCode: String?,
        errorMessage: String?,
        fallback: String,
    ): String {
        val codeNorm = errorCode.orEmpty().trim().uppercase(Locale.ROOT)
        val msgRaw = errorMessage.orEmpty().trim()
        val msgNorm = msgRaw.uppercase(Locale.ROOT)
        val token = when {
            codeNorm.isNotEmpty() -> codeNorm
            else -> msgNorm
        }
        return when {
            token == "NOTREADY" || token == "NOT_READY" || msgNorm == "NOT_READY" || msgNorm == "NOTREADY" ->
                "Alpha is starting up."
            token == "BUSY" || msgNorm == "BUSY" ->
                "Alpha is busy. Try again shortly."
            token == "RESTARTED" || msgNorm == "RESTARTED" ->
                "Alpha restarted. Try again shortly."
            token == "ROUTEREFUSED" || token == "ROUTE_REFUSED" || msgNorm == "ROUTE_REFUSED" || msgNorm == "ROUTEREFUSED" ->
                "This action is not permitted by Alpha Core."
            token == "UNAUTHORIZED" || msgNorm == "UNAUTHORIZED" ->
                "Alpha overlay is not authorized to reach Alpha Core."
            token == "TOOLARGE" || token == "TOO_LARGE" || msgNorm == "TOO_LARGE" || msgNorm == "TOOLARGE" ->
                "Request payload was too large."
            token == "BROKEN" || msgNorm == "BROKEN" ->
                "Connection to Alpha Core was interrupted."
            msgRaw.isNotEmpty() && !RAW_ERROR_TOKEN_REGEX.matches(msgRaw) ->
                msgRaw
            else -> fallback
        }
    }

    /** Parses a live `/api/conversations/{id}/messages` or `/api/chat` JSON payload safely. */
    fun parseChatResponse(rawJson: String, nextSnapId: Int = 1): BrokerChatReply? = runCatching {
        val root = JSONObject(rawJson)
        val nestedReplyText = root.optJSONObject("reply")?.let { nested ->
            firstNonBlank(nested.optString("fullText", ""), nested.optString("text", ""), nested.optString("content", ""))
        }.orEmpty()
        val rawReply = firstNonBlank(
            root.optString("fullText", ""),
            nestedReplyText,
            if (root.opt("reply") is String) root.optString("reply", "") else "",
            root.optString("text", ""),
            root.optString("message", ""),
            root.optString("content", ""),
        )
        val cleanReply = AntiSlopPolicy.stripCannedAckPrefix(rawReply)
        val receipts = mutableListOf<AssistToolReceipt>()
        val receiptsArray = root.optJSONArray("receipts")
        var snapCursor = nextSnapId.coerceAtLeast(1)
        if (receiptsArray != null) {
            for (i in 0 until receiptsArray.length()) {
                val item = receiptsArray.optJSONObject(i) ?: continue
                val label = firstNonBlank(
                    item.optString("toolLabel", ""),
                    item.optString("title", ""),
                    item.optString("tool", ""),
                )
                val detail = firstNonBlank(
                    item.optString("detail", ""),
                    item.optString("summary", ""),
                )
                if (label.isEmpty() && detail.isEmpty()) continue
                val tier = parseLadderTier(
                    firstNonBlank(item.optString("tier", ""), item.optString("executionTier", "")),
                )
                val snapId = item.optInt("readbackSnapId", snapCursor).coerceAtLeast(1)
                snapCursor = maxOf(snapCursor, snapId) + 1
                receipts += AssistToolReceipt(
                    id = item.optString("id", "").ifBlank { "r-$snapId" },
                    tier = tier,
                    toolLabel = label.ifEmpty { tier.displayName },
                    detail = detail,
                    readbackSnapId = snapId,
                    verified = item.opt("verified") == true && item.optInt("readbackSnapId", 0) > 0,
                )
            }
        }
        if (receipts.isEmpty()) {
            val toolTitle = firstNonBlank(root.optString("toolTitle", ""), root.optString("actionTitle", ""))
            val toolSummary = firstNonBlank(root.optString("toolSummary", ""), root.optString("actionSummary", ""))
            if (toolTitle.isNotEmpty() || toolSummary.isNotEmpty()) {
                val tier = parseLadderTier(
                    firstNonBlank(root.optString("executionTier", ""), root.optString("tier", "")),
                )
                val snapId = root.optInt("readbackSnapId", snapCursor).coerceAtLeast(1)
                receipts += AssistToolReceipt(
                    id = "r-$snapId",
                    tier = tier,
                    toolLabel = toolTitle.ifEmpty { tier.displayName },
                    detail = toolSummary,
                    readbackSnapId = snapId,
                    verified = root.opt("verified") == true && root.optInt("readbackSnapId", 0) > 0,
                )
            }
        }
        if (cleanReply.isEmpty() && receipts.isEmpty()) return null
        BrokerChatReply(text = cleanReply, receipts = receipts)
    }.getOrNull()

    /**
     * Maps non-2xx chat responses or empty 2xx turns (e.g. `provider_issue` / `credential_invalid`
     * / unconfigured local model) into a clear, actionable user-facing message.
     */
    fun formatChatFailureMessage(httpStatus: Int, bodyUtf8: String): String {
        val parsed = runCatching { JSONObject(bodyUtf8) }.getOrNull()
        val failureKind = parsed?.optString("failureKind", "").orEmpty().trim().lowercase(Locale.ROOT)
        val planAction = parsed?.optString("planAction", "").orEmpty().trim().lowercase(Locale.ROOT)
        val cloudCode = parsed?.optString("cloudCode", "").orEmpty().trim().lowercase(Locale.ROOT)
        val nestedError = parsed?.optJSONObject("error")
        val code = firstNonBlank(
            parsed?.optString("code", "").orEmpty(),
            nestedError?.optString("code", "").orEmpty(),
            if (nestedError == null) parsed?.optString("error", "").orEmpty() else "",
        ).trim().lowercase(Locale.ROOT)
        val rawDetail = firstNonBlank(
            if (nestedError == null) parsed?.optString("error", "").orEmpty() else "",
            nestedError?.optString("message", "").orEmpty(),
            parsed?.optString("message", "").orEmpty(),
            parsed?.optString("reason", "").orEmpty(),
        )
        val detailLower = rawDetail.lowercase(Locale.ROOT)

        return when {
            isOfflineErrorText(detailLower) || isOfflineErrorText(code) ->
                OFFLINE_NETWORK_MESSAGE
            failureKind in FUNDING_CODES || code in FUNDING_CODES || cloudCode in FUNDING_CODES ||
                planAction == "funding" ||
                detailLower.contains("out of credits") ||
                detailLower.contains("insufficient_quota") ||
                detailLower.contains("billing_hard_limit_reached") ||
                detailLower.contains("exceeded your current quota") ||
                httpStatus == 402 ->
                INSUFFICIENT_CREDITS_MESSAGE
            failureKind == "rate_limited" || failureKind == "limit_reached" || httpStatus == 429 ->
                "AI provider is rate limited right now. Try again shortly."
            failureKind == "timeout" || failureKind == "timed_out" ->
                "Alpha timed out waiting for the AI provider. Try again."
            failureKind == "missing_capability" ->
                MISSING_CAPABILITY_MESSAGE
            failureKind == "aborted" ->
                "Request was canceled."
            failureKind in setOf(
                "credential_invalid",
                "no_provider",
                "unauthenticated",
                "authentication_error",
                "missing_api_key",
                "invalid_api_key",
                "model_unavailable",
            ) ||
                planAction == "sign-in" ||
                httpStatus == 401 ||
                httpStatus == 403 ||
                detailLower.contains("api key") ||
                detailLower.contains("authentication_error") ||
                detailLower.contains("no provider") ||
                detailLower.contains("libelizainference") ||
                detailLower.contains("unauthenticated") ||
                detailLower.contains("not configured") ||
                detailLower.contains("sign in") ->
                NO_AI_ENGINE_MESSAGE
            failureKind == "provider_issue" ||
                code == "provider_issue" ||
                isTransientTransportCode(code) ||
                isTransientTransportText(rawDetail) ->
                PROVIDER_ISSUE_MESSAGE
            httpStatus in 200..299 ->
                EMPTY_RESPONSE_MESSAGE
            httpStatus == 502 || httpStatus == 504 ->
                PROVIDER_ISSUE_MESSAGE
            rawDetail.isNotEmpty() &&
                !RAW_ERROR_TOKEN_REGEX.matches(rawDetail) &&
                !looksLikeRawTechnicalError(rawDetail) ->
                rawDetail
            httpStatus == 503 ->
                "Alpha Core is starting up. Try again in a moment."
            else ->
                "Alpha Core returned HTTP $httpStatus."
        }
    }

    private fun isOfflineErrorText(lower: String): Boolean {
        if (lower.isEmpty()) return false
        return lower.contains("no internet") ||
            lower.contains("network is unreachable") ||
            lower.contains("enetunreach") ||
            lower.contains("ehostunreach") ||
            lower.contains("no route to host") ||
            lower.contains("enotfound") ||
            lower.contains("eai_again") ||
            lower.contains("unknownhostexception") ||
            lower.contains("unable to resolve host") ||
            lower.contains("dns lookup failed") ||
            lower.contains("device is offline") ||
            lower == "offline"
    }

    private fun looksLikeRawTechnicalError(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.startsWith("{") ||
            trimmed.startsWith("[") ||
            trimmed.contains("\n\tat ") ||
            trimmed.contains("Exception:") ||
            trimmed.contains("TypeError:") ||
            trimmed.startsWith("Error:") ||
            trimmed.startsWith("FetchError:")
    }

    /**
     * Classifies whether a failed chat response is strictly safe for a single silent retry: the broker
     * refused it before the agent saw it (`NOT_READY`), or the agent itself answered with a transient
     * failure body. A bare gateway status or a lost/restarted call may follow actions the agent ran.
     * Never retries when partial output, tool receipts, actionResults, explicit `transient: false`,
     * or non-transient auth/billing/rate-limit/abort errors are present.
     */
    fun isRetryableTransientChatFailure(
        httpStatus: Int,
        bodyUtf8: String,
        errorCode: String? = null,
        errorMessage: String? = null,
    ): Boolean {
        val brokerCode = errorCode.orEmpty().trim().uppercase(Locale.ROOT)
        if (brokerCode.isNotEmpty()) {
            return brokerCode == "NOT_READY" || brokerCode == "NOTREADY"
        }
        if (httpStatus in setOf(400, 401, 402, 403, 404, 405, 409, 413, 422, 429)) {
            return false
        }
        val parsed = runCatching { JSONObject(bodyUtf8) }.getOrNull()
        if (parsed != null) {
            if (parsed.has("transient") && !parsed.optBoolean("transient", true)) {
                return false
            }
            val nestedError = parsed.optJSONObject("error")
            if (nestedError != null && nestedError.has("transient") && !nestedError.optBoolean("transient", true)) {
                return false
            }
            val receipts = parsed.optJSONArray("receipts")
            if (receipts != null && receipts.length() > 0) return false
            val actionResults = parsed.optJSONArray("actionResults")
            if (actionResults != null && actionResults.length() > 0) return false
            val nestedReplyText = parsed.optJSONObject("reply")?.let { nested ->
                firstNonBlank(nested.optString("fullText", ""), nested.optString("text", ""), nested.optString("content", ""))
            }.orEmpty()
            val producedText = firstNonBlank(
                parsed.optString("fullText", ""),
                nestedReplyText,
                if (parsed.opt("reply") is String) parsed.optString("reply", "") else "",
                parsed.optString("text", ""),
                parsed.optString("content", ""),
            )
            if (producedText.isNotEmpty()) return false

            val failureKind = parsed.optString("failureKind", "").trim().lowercase(Locale.ROOT)
            val planAction = parsed.optString("planAction", "").trim().lowercase(Locale.ROOT)
            val cloudCode = parsed.optString("cloudCode", "").trim().lowercase(Locale.ROOT)
            val code = firstNonBlank(
                parsed.optString("code", ""),
                nestedError?.optString("code", "").orEmpty(),
                if (nestedError == null) parsed.optString("error", "") else "",
            ).trim().lowercase(Locale.ROOT)
            val rawDetail = firstNonBlank(
                if (nestedError == null) parsed.optString("error", "") else "",
                nestedError?.optString("message", "").orEmpty(),
                parsed.optString("message", ""),
                parsed.optString("reason", ""),
                errorMessage.orEmpty(),
            )
            val detailLower = rawDetail.lowercase(Locale.ROOT)
            val primaryKey = failureKind.ifEmpty { code }
            val nonTransientKinds = setOf(
                "credential_invalid",
                "unauthorized",
                "unauthenticated",
                "auth_required",
                "missing_api_key",
                "invalid_api_key",
                "cloud_unauthorized",
                "no_provider",
                "no_model",
                "model_unavailable",
                "provider_not_configured",
                "no_ai_provider",
                "insufficient_credits",
                "allowance_exhausted",
                "out_of_funds",
                "rate_limited",
                "limit_reached",
                "aborted",
                "canceled",
                "cancelled",
                "missing_capability",
                "route_refused",
                "too_large",
            )
            if (primaryKey in nonTransientKinds ||
                code in nonTransientKinds ||
                cloudCode in nonTransientKinds ||
                planAction == "sign-in" ||
                planAction == "funding" ||
                detailLower.contains("api key") ||
                detailLower.contains("no provider") ||
                detailLower.contains("unauthorized") ||
                detailLower.contains("unauthenticated") ||
                detailLower.contains("not signed in") ||
                detailLower.contains("not configured") ||
                detailLower.contains("insufficient_credits") ||
                detailLower.contains("out of credits") ||
                detailLower.contains("libelizainference")
            ) {
                return false
            }
            if (primaryKey == "timeout" || primaryKey == "timed_out") return true
            if (primaryKey == "provider_issue" || code == "provider_issue") {
                return planAction == "retry" || planAction.isEmpty() ||
                    isTransientTransportCode(code) || isTransientTransportText(rawDetail)
            }
            if (isTransientTransportCode(code) || isTransientTransportText(rawDetail)) return true
        }
        return false
    }

    /** Maps a settled chat error to an optional Settings recovery destination. */
    fun classifyChatFailureAction(
        httpStatus: Int,
        bodyUtf8: String,
        formattedMessage: String = "",
    ): ChatFailureAction {
        val parsed = runCatching { JSONObject(bodyUtf8) }.getOrNull()
        val failureKind = parsed?.optString("failureKind", "").orEmpty().trim().lowercase(Locale.ROOT)
        val planAction = parsed?.optString("planAction", "").orEmpty().trim().lowercase(Locale.ROOT)
        val cloudCode = parsed?.optString("cloudCode", "").orEmpty().trim().lowercase(Locale.ROOT)
        if (failureKind in setOf("credential_invalid", "unauthenticated", "unauthorized") ||
            failureKind in FUNDING_CODES || cloudCode in FUNDING_CODES ||
            planAction == "sign-in" ||
            planAction == "funding" ||
            httpStatus == 401 ||
            httpStatus == 402 ||
            formattedMessage == INSUFFICIENT_CREDITS_MESSAGE
        ) {
            return ChatFailureAction.OPEN_SETTINGS_ACCOUNT
        }
        if (failureKind in setOf("no_provider", "no_model", "model_unavailable", "missing_api_key", "missing_capability") ||
            formattedMessage == NO_AI_ENGINE_MESSAGE ||
            formattedMessage == MISSING_CAPABILITY_MESSAGE
        ) {
            return ChatFailureAction.OPEN_SETTINGS_AI
        }
        return ChatFailureAction.NONE
    }

    private fun isTransientTransportCode(code: String): Boolean = code in setOf(
        "econnreset",
        "etimedout",
        "econnrefused",
        "epipe",
        "enotfound",
        "eai_again",
        "esockettimedout",
        "und_err_socket",
        "und_err_connect_timeout",
        "und_err_headers_timeout",
        "und_err_body_timeout",
        "socket_hang_up",
        "cloudnetwork",
        "cloud_network",
        "network_error",
        "upstream_timeout",
        "bad_gateway",
        "service_unavailable",
        "gateway_timeout",
        "restarted",
    )

    private fun isTransientTransportText(rawDetail: String): Boolean {
        if (rawDetail.isBlank()) return false
        val lower = rawDetail.lowercase(Locale.ROOT)
        return lower.contains("econnreset") ||
            lower.contains("socket hang up") ||
            lower.contains("cloudnetwork") ||
            lower.contains("fetch failed") ||
            lower.contains("connection reset") ||
            lower.contains("broken pipe") ||
            lower.contains("epipe") ||
            lower.contains("etimedout") ||
            lower.contains("upstream connect") ||
            lower.contains("bad gateway") ||
            lower.contains("service unavailable") ||
            lower.contains("gateway timeout")
    }

    /** Extracts a Share Sheet draft and attachment list from `ACTION_SEND` / `ACTION_SEND_MULTIPLE`. */
    fun extractSharedPrompt(
        action: String?,
        mimeType: String?,
        subject: String?,
        text: String?,
        streamUris: List<String>,
    ): SharedPromptPayload? {
        if (action != "android.intent.action.SEND" && action != "android.intent.action.SEND_MULTIPLE") {
            return null
        }
        val cleanSubject = subject?.trim().orEmpty()
        val cleanText = text?.trim().orEmpty()
        val cleanStreams = streamUris.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanSubject.isEmpty() && cleanText.isEmpty() && cleanStreams.isEmpty()) {
            return null
        }

        val combinedText = when {
            cleanSubject.isNotEmpty() && cleanText.isNotEmpty() && !cleanText.startsWith(cleanSubject) ->
                "$cleanSubject\n$cleanText"
            cleanText.isNotEmpty() -> cleanText
            else -> cleanSubject
        }

        val normalizedMime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isImage = normalizedMime.startsWith("image/")
        val streamSummary = when {
            cleanStreams.isEmpty() -> ""
            cleanStreams.size == 1 -> {
                val name = extractUriDisplayName(cleanStreams.first())
                if (isImage) "Shared image: $name" else "Shared item: $name"
            }
            else -> {
                val noun = if (isImage) "images" else "items"
                "Shared ${cleanStreams.size} $noun"
            }
        }

        val draft = when {
            combinedText.isNotEmpty() && streamSummary.isNotEmpty() -> "$combinedText\n$streamSummary"
            combinedText.isNotEmpty() -> combinedText
            else -> streamSummary
        }

        val pillLabel = when {
            cleanStreams.size > 1 -> if (isImage) "Shared ${cleanStreams.size} images" else "Shared ${cleanStreams.size} items"
            cleanStreams.size == 1 -> if (isImage) "Shared image" else "Shared file"
            else -> "Shared text"
        }

        return SharedPromptPayload(
            draftPrompt = draft,
            attachments = cleanStreams,
            context = ActiveAppContext(
                appName = pillLabel,
                packageName = "",
                pillLabel = pillLabel,
                availableAppFunctions = 0,
                usesAppFunctions = false,
            ),
        )
    }

    /** Builds a `GET /api/alpha/control/state` Binder frame. */
    fun buildControlStateRequest(callId: String): BrokerRequestFrame = BrokerRequestFrame(
        callId = callId,
        method = "GET",
        path = PATH_CONTROL_STATE,
        inlineBody = null,
        headersJson = defaultHeadersJson(),
    )

    /** Builds a `POST /api/alpha/control/lease` owner resume-after-takeover Binder frame. */
    fun buildControlResumeRequest(callId: String, takeoverId: String): BrokerRequestFrame {
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CONTROL_LEASE,
            inlineBody = AlphaSuitePolicy.controlResumeBody(takeoverId),
            headersJson = defaultHeadersJson(),
        )
    }

    /** Builds a `POST /api/alpha/control/stop` kill-switch Binder frame. */
    fun buildControlStopRequest(
        callId: String,
        reason: String = DEFAULT_STOP_REASON,
    ): BrokerRequestFrame {
        val safeReason = reason.trim().ifEmpty { DEFAULT_STOP_REASON }
        val payload = JSONObject().put("reason", safeReason).toString()
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CONTROL_STOP,
            inlineBody = payload.toByteArray(StandardCharsets.UTF_8),
            headersJson = defaultHeadersJson(),
        )
    }

    /** Builds a read-only `GET /api/notifications?nativeTransport=true&afterSequence=0&limit=...` frame. */
    fun buildNotificationsFeedRequest(
        callId: String,
        limit: Int = DEFAULT_NOTIFICATIONS_LIMIT,
    ): BrokerRequestFrame {
        val boundedLimit = limit.coerceIn(1, 128)
        return BrokerRequestFrame(
            callId = callId,
            method = "GET",
            path = "/api/notifications?nativeTransport=true&afterSequence=0&limit=$boundedLimit",
            inlineBody = null,
            headersJson = defaultHeadersJson(),
        )
    }

    /** Parses `/api/alpha/control/state` JSON safely (returns null on malformed payloads). */
    fun parseControlStateResponse(rawJson: String): BrokerControlSnapshot? = runCatching {
        val root = JSONObject(rawJson)
        val lease = root.optJSONObject("lease") ?: return null
        val status = lease.optString("status", "")
        val leaseActive = status == "LeaseActive"
        val leaseRevoked = status == "LeaseRevoked"
        if (!leaseActive && !leaseRevoked && status != "LeaseInactive") return null
        val killed = root.optBoolean("killed", false)
        val leaseId = lease.optInt("leaseId", 0).coerceAtLeast(0)
        val packageName = lease.optString("packageName", "").trim()
        val rawMaxOps = lease.optInt("maxOps", 0).coerceAtLeast(0)
        val rawUsedOps = lease.optInt("usedOps", 0).coerceAtLeast(0)
        if (leaseActive && (leaseId == 0 || packageName.isBlank() || rawMaxOps == 0)) return null
        val usedOps = if (rawMaxOps > 0) rawUsedOps.coerceIn(0, rawMaxOps) else rawUsedOps
        val rawMode = lease.optString("mode", "")
        val surface = if (rawMode.equals("ModeVirtualDisplay", ignoreCase = true) ||
            rawMode.equals("virtual_display", ignoreCase = true)
        ) {
            ExecutionSurface.VIRTUAL_DISPLAY
        } else {
            ExecutionSurface.FOREGROUND
        }
        val displayId = lease.optInt(
            "displayId",
            if (surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID
            } else {
                PhoneUseHudState.FOREGROUND_DISPLAY_ID
            },
        )

        val rawTier = root.optString("tier", "")
        val tier = when (rawTier) {
            "TierPrivileged" -> ControlLadderTier.CONTROL_BRIDGE_V2
            "TierAccessibility" -> ControlLadderTier.ACCESSIBILITY
            "AppFunctions" -> ControlLadderTier.APP_FUNCTIONS
            "TierNone" -> ControlLadderTier.DIRECT_OS
            else -> if (surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                ControlLadderTier.CONTROL_BRIDGE_V2
            } else {
                ControlLadderTier.DIRECT_OS
            }
        }

        val rawTakeover = root.opt("takeover")
        val takeoverPaused: Boolean
        val takeoverTrigger: TakeoverTrigger
        if (rawTakeover is JSONObject) {
            takeoverPaused = rawTakeover.optBoolean("paused", false)
            takeoverTrigger = parseTakeoverTrigger(rawTakeover.optString("reason", ""))
        } else {
            val takeoverStr = (rawTakeover as? String).orEmpty().trim()
            takeoverPaused = takeoverStr.isNotEmpty() && !takeoverStr.equals("TakeoverNone", ignoreCase = true)
            takeoverTrigger = parseTakeoverTrigger(takeoverStr)
        }
        val takeoverId = (root.opt("takeoverId") as? String)?.takeIf {
            !killed && takeoverPaused && takeoverTrigger != TakeoverTrigger.NONE &&
                leaseId > 0 && packageName.isNotEmpty() && (leaseActive || leaseRevoked) &&
                AlphaSuitePolicy.isTakeoverId(it)
        }
        val needsReconcile = root.optBoolean("needsReconcile", takeoverPaused)

        val foregroundSnapId = root.optJSONObject("foreground")?.optInt("snapId", 0) ?: 0
        val lastReadbackSnapId = root.optInt("lastReadbackSnapId", 0)
        val latestSnapId = maxOf(foregroundSnapId, lastReadbackSnapId).coerceAtLeast(0)

        val hasStepData = root.has("recentReceipts") || root.has("pending")
        val steps = parseControlSteps(root, leaseId, tier, takeoverPaused)

        BrokerControlSnapshot(
            leaseActive = leaseActive,
            leaseRevoked = leaseRevoked,
            killed = killed,
            leaseId = leaseId,
            packageName = packageName,
            usedOps = usedOps,
            maxOps = rawMaxOps,
            latestSnapId = latestSnapId,
            surface = if (takeoverPaused) ExecutionSurface.FOREGROUND else surface,
            displayId = if (takeoverPaused) PhoneUseHudState.FOREGROUND_DISPLAY_ID else displayId,
            tier = tier,
            takeoverPaused = takeoverPaused,
            takeoverTrigger = takeoverTrigger,
            needsReconcile = needsReconcile,
            steps = steps,
            hasStepData = hasStepData,
            takeoverId = takeoverId,
        )
    }.getOrNull()

    /**
     * Parses a live `GET /api/notifications?nativeTransport=true` payload and screens every unread
     * notification fail-closed through [NotificationPrivacyFilter] before producing digest cards.
     * Never exposes raw 2FA/OTP codes, credentials, financial alerts, or lockscreen-private text.
     */
    fun parseNotificationsFeedResponse(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis(),
        deviceLocked: Boolean = false,
        userUnlocked: Boolean = true,
        optedOutPackages: Set<String> = emptySet(),
    ): List<NotificationDigestEntry>? = runCatching {
        val root = JSONObject(rawJson)
        val serviceStatus = root.optString("serviceStatus", "").trim()
        if (serviceStatus.isNotEmpty() && !serviceStatus.equals("ready", ignoreCase = true)) {
            return null
        }
        val array = root.optJSONArray("notifications") ?: return null
        parseNotificationRows(array, nowMs, deviceLocked, userUnlocked) { packages ->
            val excluded = optedOutPackages.mapTo(mutableSetOf()) { it.trim() }
            NotificationDigestPolicy.Decision(BooleanArray(packages.size) { packages[it] !in excluded }, smartBundles = true)
        }
    }.getOrNull()

    internal fun parseNotificationRows(
        array: JSONArray,
        nowMs: Long,
        deviceLocked: Boolean,
        userUnlocked: Boolean,
        policy: (List<String>) -> NotificationDigestPolicy.Decision?,
    ): List<NotificationDigestEntry>? = runCatching {
        val clearGroups = LinkedHashMap<DigestGroupKey, MutableClearGroup>()
        val redactedEntries = mutableListOf<Pair<Long, NotificationDigestEntry>>()

        val scanCount = minOf(array.length(), MAX_SCAN_NOTIFICATIONS)
        val sources = mutableMapOf<Int, Set<String>>()
        for (index in 0 until scanCount) {
            val item = array.optJSONObject(index) ?: continue
            if (isNotificationRead(item)) continue
            val expiresAt = item.optLong("expiresAt", 0L)
            if (expiresAt > 0L && expiresAt <= nowMs) continue
            if (listOf("title", "body", "text", "summary", "bigText").none { item.optString(it, "").isNotBlank() }) continue
            sources[index] = digestSources(item)
        }
        if (sources.isEmpty()) return emptyList()
        val candidates = sources.values.flatten().distinct()
        if (!NotificationDigestPolicy.valid(candidates)) return null
        val decision = policy(candidates) ?: return null
        if (decision.allowed.size != candidates.size) return null
        val optedOutPackages = candidates.filterIndexed { index, _ -> !decision.allowed[index] }.toSet()
        for ((index, packages) in sources) {
            if (packages.any { it in optedOutPackages }) continue
            val item = array.getJSONObject(index)
            val id = item.optString("id", "").trim().ifEmpty { "notice-$index" }
            val data = item.optJSONObject("data")
            val rawTitle = item.optString("title", "").trim()
            val rawBody = firstNonBlank(
                item.optString("body", ""),
                item.optString("text", ""),
                item.optString("summary", ""),
            )
            val rawBigText = item.optString("bigText", "").trim()

            val category = item.optString("category", "general").trim().lowercase(Locale.ROOT)
            val packageName = packages.firstOrNull { it != CORE_PACKAGE }.orEmpty()
            val appName = firstNonBlank(
                item.optString("appName", ""),
                data?.optString("appName", "").orEmpty(),
                item.optString("source", ""),
                humanizePackageName(packageName),
                humanizeCategory(category),
            )
            val visibility = item.optInt("visibility", NotificationPrivacyFilter.VISIBILITY_PRIVATE)
            val createdAtMs = item.optLong("createdAt", item.optLong("timestamp", 0L))
            val sortKey = if (createdAtMs > 0L) createdAtMs else item.optLong("nativeSequence", index.toLong())
            val timestampLabel = formatRelativeTimestamp(createdAtMs, nowMs)

            val sensitivity = screenNotificationSensitivity(
                packageName = packageName,
                appName = appName,
                title = rawTitle,
                body = rawBody,
                bigText = rawBigText,
                category = category,
                visibility = visibility,
                deviceLocked = deviceLocked,
                userUnlocked = userUnlocked,
                optedOutPackages = optedOutPackages,
            )

            when (sensitivity) {
                NotificationPrivacyFilter.Sensitivity.OPTED_OUT -> continue
                NotificationPrivacyFilter.Sensitivity.OTP_CODE -> {
                    val safeApp = safeRedactedAppName(appName)
                    redactedEntries += sortKey to NotificationDigestEntry.redactedOtp(
                        id = id,
                        appName = safeApp,
                        senderTitle = "Verification alert",
                        timestampLabel = timestampLabel,
                    )
                }
                NotificationPrivacyFilter.Sensitivity.CREDENTIAL -> {
                    val safeApp = safeRedactedAppName(appName)
                    redactedEntries += sortKey to NotificationDigestEntry.redactedCredential(
                        id = id,
                        appName = safeApp,
                        senderTitle = "Credential alert",
                        timestampLabel = timestampLabel,
                    )
                }
                NotificationPrivacyFilter.Sensitivity.FINANCIAL -> {
                    val safeApp = safeRedactedAppName(appName)
                    redactedEntries += sortKey to NotificationDigestEntry.redactedFinancial(
                        id = id,
                        appName = safeApp,
                        senderTitle = "Financial alert",
                        timestampLabel = timestampLabel,
                    )
                }
                NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE -> {
                    redactedEntries += sortKey to NotificationDigestEntry.redactedLockscreenPrivate(
                        id = id,
                        appName = safeRedactedAppName(appName),
                        timestampLabel = timestampLabel,
                    )
                }
                NotificationPrivacyFilter.Sensitivity.CLEAR -> {
                    val bundle = mapCategoryToBundle(category)
                    val threadTitle = cleanDisplayText(rawTitle).ifEmpty { appName }
                    val summarySource = firstNonBlank(rawBody, rawBigText, rawTitle)
                    val cleanSummary = truncateText(
                        AntiSlopPolicy.stripCannedAckPrefix(cleanDisplayText(summarySource))
                            .ifEmpty { cleanDisplayText(summarySource) },
                        MAX_DIGEST_SUMMARY_CHARS,
                    )
                    val groupKey = if (decision.smartBundles) {
                        item.optString("groupKey", "").trim().ifEmpty { threadTitle.lowercase(Locale.ROOT) }
                    } else index.toString()
                    val dedupKey = DigestGroupKey(bundle, packageName, appName.lowercase(Locale.ROOT), groupKey)
                    val existing = clearGroups[dedupKey]
                    if (existing == null) {
                        clearGroups[dedupKey] = MutableClearGroup(
                            id = id,
                            appName = appName,
                            threadTitle = threadTitle,
                            bundle = bundle,
                            messageCount = 1,
                            latestSummary = cleanSummary,
                            latestTimestampLabel = timestampLabel,
                            latestSortKey = sortKey,
                        )
                    } else {
                        existing.messageCount += 1
                        if (sortKey >= existing.latestSortKey) {
                            existing.id = id
                            existing.latestSortKey = sortKey
                            existing.latestSummary = cleanSummary
                            existing.latestTimestampLabel = timestampLabel
                            if (threadTitle.isNotEmpty()) existing.threadTitle = threadTitle
                        }
                    }
                }
            }
        }

        val combined = mutableListOf<Pair<Long, NotificationDigestEntry>>()
        combined += redactedEntries
        for (group in clearGroups.values) {
            combined += group.latestSortKey to NotificationDigestEntry(
                id = group.id,
                appName = group.appName,
                threadTitle = group.threadTitle,
                bundle = group.bundle,
                messageCount = group.messageCount,
                summaryText = group.latestSummary,
                timestampLabel = group.latestTimestampLabel,
                privacyState = NotificationPrivacyState.ON_DEVICE_SUMMARY,
                sentToCloud = false,
            )
        }
        combined.sortByDescending { it.first }
        combined.take(MAX_DIGEST_ENTRIES).map { it.second }
    }.getOrNull()

    /** Applies a live resident-agent control snapshot cleanly onto [PhoneUseHudState]. */
    fun applyControlSnapshot(
        current: PhoneUseHudState,
        snapshot: BrokerControlSnapshot,
        resolvedAppLabel: String? = null,
    ): PhoneUseHudState {
        val lifecycle = when {
            snapshot.killed -> HudLifecycleState.STOPPED
            snapshot.takeoverPaused -> HudLifecycleState.PAUSED_FOR_TAKEOVER
            snapshot.leaseActive -> HudLifecycleState.RUNNING
            snapshot.leaseRevoked -> HudLifecycleState.STOPPED
            else -> HudLifecycleState.IDLE
        }
        val idle = lifecycle == HudLifecycleState.IDLE
        val paused = lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER
        val nextSessionId = if (idle) 0 else snapshot.leaseId
        val targetPackage = if (idle) "" else snapshot.packageName
        val targetAppName = if (targetPackage.isEmpty()) "" else {
            resolvedAppLabel?.takeIf { it.isNotBlank() } ?: humanizePackageName(targetPackage)
        }
        val sameLease = nextSessionId > 0 && nextSessionId == current.sessionId && targetPackage == current.targetPackage
        val samePause = paused && sameLease && snapshot.takeoverId != null &&
            snapshot.takeoverId == current.takeoverId && snapshot.takeoverTrigger == current.takeoverTrigger
        val nextSteps = when {
            idle -> emptyList()
            snapshot.hasStepData -> snapshot.steps
            sameLease -> current.steps
            else -> emptyList()
        }
        val nextSnapId = when {
            idle -> 0
            sameLease -> maxOf(current.latestSnapId, snapshot.latestSnapId)
            else -> snapshot.latestSnapId
        }

        return current.copy(
            sessionId = nextSessionId,
            targetAppName = targetAppName,
            targetPackage = targetPackage,
            surface = snapshot.surface,
            displayId = snapshot.displayId,
            activeTier = snapshot.tier,
            lifecycle = lifecycle,
            usedOps = snapshot.usedOps,
            maxOps = snapshot.maxOps,
            latestSnapId = nextSnapId,
            reconciliationRequired = lifecycle != HudLifecycleState.STOPPED && snapshot.needsReconcile,
            takeoverTrigger = if (paused) snapshot.takeoverTrigger else TakeoverTrigger.NONE,
            takeoverId = if (paused) snapshot.takeoverId else null,
            takeoverCardExpanded = paused && (!samePause || current.takeoverCardExpanded),
            ownerInControl = samePause && current.ownerInControl,
            steps = nextSteps,
            brokerConnected = true,
            actionError = null,
        )
    }

    /**
     * Extracts a subtle foreground [ActiveAppContext] from real Android `AssistContent.webUri`
     * or calling/referrer package metadata without adding noisy chrome.
     */
    fun extractAssistContext(
        webUri: String?,
        packageName: String?,
        appLabel: String? = null,
        availableAppFunctions: Int = 0,
        webTitle: String? = null,
    ): ActiveAppContext? {
        val cleanUri = webUri?.trim().orEmpty()
        val rawPkg = packageName?.trim().orEmpty()
        val sensitivePkg = rawPkg.isNotEmpty() &&
            NotificationPrivacyFilter.classifyPackage(rawPkg) != NotificationPrivacyFilter.Sensitivity.CLEAR
        if (cleanUri.isNotEmpty()) {
            val host = runCatching {
                URI(cleanUri).takeIf {
                    it.userInfo == null && (it.scheme.equals("https", true) || it.scheme.equals("http", true))
                }?.host?.removePrefix("www.")
            }.getOrNull().orEmpty()
            if (host.isNotEmpty()) {
                val pkg = rawPkg.ifEmpty { "android.intent.category.BROWSABLE" }
                val cleanTitle = webTitle?.trim().orEmpty()
                val displayName = if (cleanTitle.isNotEmpty() && !cleanTitle.equals(host, ignoreCase = true)) {
                    "$cleanTitle - $host"
                } else {
                    host
                }
                return ActiveAppContext(
                    appName = displayName,
                    packageName = pkg,
                    pillLabel = "Reading page - $host",
                    availableAppFunctions = availableAppFunctions,
                    usesAppFunctions = availableAppFunctions > 0,
                    webUri = cleanUri,
                    isSensitive = sensitivePkg,
                )
            }
        }

        val cleanPkg = rawPkg
        if (cleanPkg.isEmpty() || cleanPkg in IGNORED_CONTEXT_PACKAGES) return null

        val label = appLabel?.trim().orEmpty().ifEmpty { humanizePackageName(cleanPkg) }
        val usesFunctions = availableAppFunctions > 0
        val pillLabel = if (usesFunctions) {
            "AppFunctions - $label ($availableAppFunctions)"
        } else {
            "Reading screen - $label"
        }
        return ActiveAppContext(
            appName = label,
            packageName = cleanPkg,
            pillLabel = pillLabel,
            availableAppFunctions = availableAppFunctions,
            usesAppFunctions = usesFunctions,
            isSensitive = sensitivePkg,
        )
    }

    private data class DigestGroupKey(val bundle: DigestBundle, val source: String, val app: String, val thread: String)

    private data class MutableClearGroup(
        var id: String,
        val appName: String,
        var threadTitle: String,
        val bundle: DigestBundle,
        var messageCount: Int,
        var latestSummary: String,
        var latestTimestampLabel: String,
        var latestSortKey: Long,
    )

    private fun screenNotificationSensitivity(
        packageName: String,
        appName: String,
        title: String,
        body: String,
        bigText: String,
        category: String,
        visibility: Int,
        deviceLocked: Boolean,
        userUnlocked: Boolean,
        optedOutPackages: Set<String>,
    ): NotificationPrivacyFilter.Sensitivity {
        val effectivePackage = packageName.ifBlank { CORE_PACKAGE }
        val decision = NotificationPrivacyFilter.evaluate(
            NotificationPrivacyFilter.NotificationInput(
                effectivePackage,
                title,
                body,
                bigText,
                category,
                visibility,
                deviceLocked,
                userUnlocked,
            ),
            optedOutPackages,
        )
        if (!decision.allowed) {
            return decision.sensitivity
        }
        if (appName.isNotBlank()) {
            val appPkgSensitivity = NotificationPrivacyFilter.classifyPackage(appName)
            if (appPkgSensitivity != NotificationPrivacyFilter.Sensitivity.CLEAR) {
                return appPkgSensitivity
            }
        }
        val combined = listOf(appName, title, body, bigText)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (combined.isEmpty()) return NotificationPrivacyFilter.Sensitivity.CLEAR
        val stripped = stripHiddenChars(combined)
        val strippedSensitivity = NotificationPrivacyFilter.classifyText(stripped)
        if (strippedSensitivity != NotificationPrivacyFilter.Sensitivity.CLEAR) {
            return strippedSensitivity
        }
        val spaced = replaceHiddenCharsWithSpaces(combined)
        val spacedSensitivity = NotificationPrivacyFilter.classifyText(spaced)
        if (spacedSensitivity != NotificationPrivacyFilter.Sensitivity.CLEAR) {
            return spacedSensitivity
        }
        return NotificationPrivacyFilter.Sensitivity.CLEAR
    }

    private fun stripHiddenChars(value: String): String =
        HIDDEN_FORMAT_CHARS_REGEX.replace(ASCII_CONTROL_CHARS_REGEX.replace(value, " "), "")

    private fun replaceHiddenCharsWithSpaces(value: String): String =
        WHITESPACE_REGEX.replace(
            HIDDEN_FORMAT_CHARS_REGEX.replace(ASCII_CONTROL_CHARS_REGEX.replace(value, " "), " "),
            " ",
        ).trim()

    private fun cleanDisplayText(value: String): String =
        WHITESPACE_REGEX.replace(
            HIDDEN_FORMAT_CHARS_REGEX.replace(ASCII_CONTROL_CHARS_REGEX.replace(value, " "), ""),
            " ",
        ).trim()

    private fun safeRedactedAppName(appName: String): String {
        val cleaned = cleanDisplayText(appName)
        if (cleaned.isEmpty()) return "Protected app"
        if (NotificationPrivacyFilter.isSensitiveText(appName) ||
            NotificationPrivacyFilter.isSensitiveText(cleaned) ||
            AntiSlopPolicy.containsPotentialOtpCode(cleaned)
        ) {
            return "Protected app"
        }
        return cleaned
    }

    /** Native pages strip producer names. Use only known route and grouping hints for app attribution. */
    private fun digestSources(item: JSONObject): Set<String> = buildSet {
        add(CORE_PACKAGE)
        val data = item.optJSONObject("data")
        val explicit = listOfNotNull(item, data).flatMap { source ->
            listOf("packageName", "sourcePackage").mapNotNull { key ->
                if (source.isNull(key)) null else (source.get(key) as String).trim()
            }
        }.distinct()
        require(explicit.size <= 1)
        addAll(explicit)
        val route = item.optString("deepLink", "").removePrefix("/").substringBefore("/")
        val group = item.optString("groupKey", "").substringBefore(":")
        val owner = data?.optString("ownerType", "")
        val category = item.optString("category", "")
        for (hint in listOfNotNull(route, group, owner, category.takeIf { it == "workflow" || it == "agent" })) {
            val app = when (hint.lowercase(Locale.ROOT)) {
                "slack", "telegram", "signal", "calendar", "clock", "notes", "inbox", "reminders" -> hint.lowercase(Locale.ROOT)
                "workflow", "workflow-approval", "workflow-run", "automations" -> "workflows"
                "reminder" -> "reminders"
                "occurrence" -> "calendar"
                "gmail", "mail" -> "inbox"
                "chat", "agent", "assistant" -> "assistant"
                else -> continue
            }
            add("ai.alphacompute.native.$app")
        }
    }

    private fun isNotificationRead(item: JSONObject): Boolean {
        if (!item.has("readAt") || item.isNull("readAt")) return false
        val raw = item.opt("readAt")
        return when (raw) {
            is Number -> raw.toLong() > 0L
            is String -> raw.trim().isNotEmpty()
            is Boolean -> raw
            else -> true
        }
    }

    private fun mapCategoryToBundle(category: String): DigestBundle = when (category) {
        "message", "msg", "chat", "agent" -> DigestBundle.CONVERSATIONS
        "social" -> DigestBundle.SOCIAL
        "news" -> DigestBundle.NEWS
        "promo", "promotions" -> DigestBundle.PROMOTIONS
        else -> DigestBundle.UPDATES
    }

    private fun humanizeCategory(category: String): String = when (category) {
        "message", "msg" -> "Messages"
        "reminder" -> "Reminders"
        "workflow" -> "Workflows"
        "approval" -> "Approvals"
        "task" -> "Tasks"
        "health" -> "Health"
        "system" -> "System"
        else -> "Alpha"
    }

    private fun formatRelativeTimestamp(createdAtMs: Long, nowMs: Long): String {
        if (createdAtMs <= 0L) return "Recent"
        val deltaMs = (nowMs - createdAtMs).coerceAtLeast(0L)
        val minutes = deltaMs / 60_000L
        return when {
            minutes < 1L -> "Just now"
            minutes < 60L -> "${minutes}m"
            minutes < 1_440L -> "${minutes / 60L}h"
            else -> "${minutes / 1_440L}d"
        }
    }

    private fun truncateText(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        return value.take((maxChars - 3).coerceAtLeast(1)).trimEnd() + "..."
    }

    private fun parseControlSteps(
        root: JSONObject,
        leaseId: Int,
        defaultTier: ControlLadderTier,
        takeoverPaused: Boolean,
    ): List<PhoneUseStep> {
        val steps = mutableListOf<PhoneUseStep>()
        val receipts = root.optJSONArray("recentReceipts")
        if (receipts != null) {
            for (index in 0 until receipts.length()) {
                val item = receipts.optJSONObject(index) ?: continue
                if (leaseId <= 0 || item.optInt("leaseId", 0) != leaseId) continue
                val opId = item.optInt("opId", 0)
                val boundSnapId = item.optInt("snapshotId", -1)
                if (opId <= 0 || boundSnapId < 0) continue
                val postSnapId = if (item.has("postSnapshotId") && !item.isNull("postSnapshotId")) {
                    item.optInt("postSnapshotId", 0)
                } else {
                    null
                }
                val requiresSnapshot = boundSnapId > 0
                val outcome = item.optString("outcome", "").trim().lowercase(Locale.ROOT)
                val refusalCode = item.optString("refusalCode", "").trim()
                val resultObj = item.optJSONObject("result")
                val rawSummary = firstNonBlank(
                    resultObj?.optString("summary", "").orEmpty(),
                    resultObj?.optString("action", "").orEmpty(),
                    resultObj?.optString("functionId", "").orEmpty(),
                    if (refusalCode.isNotEmpty()) "Step #$opId refused ($refusalCode)" else "",
                    "Step #$opId (${outcome.ifEmpty { "completed" }})",
                )
                val summary = AntiSlopPolicy.stripCannedAckPrefix(rawSummary).ifEmpty { "Step #$opId" }
                val stepTier = if (resultObj != null && resultObj.optString("functionId", "").isNotBlank()) {
                    ControlLadderTier.APP_FUNCTIONS
                } else {
                    defaultTier
                }
                val stepStatus = when (outcome) {
                    "done" -> if (!requiresSnapshot || (postSnapId != null && postSnapId > boundSnapId)) {
                        StepReadbackStatus.VERIFIED
                    } else {
                        StepReadbackStatus.BLOCKED_STALE_READBACK
                    }
                    "preempted" -> StepReadbackStatus.PAUSED_FOR_TAKEOVER
                    "refused" -> StepReadbackStatus.BLOCKED_STALE_READBACK
                    else -> StepReadbackStatus.PENDING
                }
                steps += PhoneUseStep(
                    id = opId,
                    tier = stepTier,
                    summary = summary,
                    boundSnapId = boundSnapId,
                    readbackSnapId = postSnapId,
                    requiresSnapshot = requiresSnapshot,
                    status = stepStatus,
                )
            }
        }

        val pending = root.optJSONObject("pending")
        if (pending != null && leaseId > 0 && pending.optInt("leaseId", 0) == leaseId) {
            val opId = pending.optInt("opId", 0)
            if (opId <= 0) return steps
            val boundSnapId = pending.optInt("boundSnapId", 0).coerceAtLeast(0)
            val opObj = pending.optJSONObject("op")
            val opType = opObj?.optString("type", "").orEmpty()
            val stepTier = if (opType == "app_function_execute" || opType == "app_functions_discover") {
                ControlLadderTier.APP_FUNCTIONS
            } else {
                defaultTier
            }
            steps += PhoneUseStep(
                id = opId,
                tier = stepTier,
                summary = describePendingOp(opObj),
                boundSnapId = boundSnapId,
                readbackSnapId = null,
                requiresSnapshot = boundSnapId > 0,
                status = if (takeoverPaused) StepReadbackStatus.PAUSED_FOR_TAKEOVER else StepReadbackStatus.PENDING,
            )
        }
        return steps
    }

    private fun describePendingOp(opObj: JSONObject?): String {
        val type = opObj?.optString("type", "").orEmpty().trim()
        return when (type) {
            "ui_click" -> "Tap target control"
            "ui_set_text" -> "Enter text in active field"
            "ui_scroll" -> "Scroll ${opObj?.optString("direction", "screen").orEmpty().ifBlank { "screen" }}"
            "ui_key_event" -> "Send ${opObj?.optString("keyCode", "key").orEmpty().ifBlank { "key" }} key"
            "ui_gesture" -> "Perform ${opObj?.optString("kind", "touch").orEmpty().ifBlank { "touch" }} gesture"
            "ui_global_action" -> "Run ${opObj?.optString("action", "system").orEmpty().ifBlank { "system" }} action"
            "ui_read_tree" -> "Read screen hierarchy"
            "ui_capture_screen" -> "Capture screen readback"
            "app_launch_package" -> "Open ${humanizePackageName(opObj?.optString("packageName", "").orEmpty()).ifEmpty { "app" }}"
            "app_open_url" -> "Open link in app"
            "app_functions_discover" -> "Discover AppFunctions"
            "app_function_execute" -> "Run ${opObj?.optString("functionId", "AppFunction").orEmpty().ifBlank { "AppFunction" }}"
            "virtual_display_create" -> "Create VirtualDisplay session"
            "virtual_display_launch" -> "Launch app on VirtualDisplay"
            "virtual_display_release" -> "Release VirtualDisplay session"
            else -> "Pending control action"
        }
    }

    private fun parseTakeoverTrigger(raw: String): TakeoverTrigger =
        when (raw.trim().lowercase(Locale.ROOT)) {
            "takeoverauth", "sign_in", "signin", "auth" -> TakeoverTrigger.SIGN_IN
            "takeoverpayment", "payment", "billing" -> TakeoverTrigger.PAYMENT
            "takeoverpermission", "permission" -> TakeoverTrigger.PERMISSION
            "takeoverambiguous", "ambiguous", "protected_screen", "secure" -> TakeoverTrigger.PROTECTED_SCREEN
            else -> TakeoverTrigger.NONE
        }

    private fun humanizePackageName(packageName: String): String {
        val clean = packageName.trim()
        if (clean.isEmpty()) return ""
        val segment = clean.substringAfterLast('.')
        return segment.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    private fun firstNonBlank(vararg values: String): String =
        values.firstOrNull { it.trim().isNotEmpty() }?.trim().orEmpty()

    private fun parseLadderTier(raw: String): ControlLadderTier {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return when {
            lower.contains("appfunction") || lower.contains("app_function") -> ControlLadderTier.APP_FUNCTIONS
            lower.contains("access") -> ControlLadderTier.ACCESSIBILITY
            lower.contains("bridge") || lower.contains("virtual") || lower.contains("privileged") -> ControlLadderTier.CONTROL_BRIDGE_V2
            else -> ControlLadderTier.DIRECT_OS
        }
    }

    private fun extractUriDisplayName(rawUri: String): String {
        val stripped = rawUri.substringBefore('?').substringBefore('#').trimEnd('/')
        val segment = stripped.substringAfterLast('/').trim()
        return segment.ifEmpty { rawUri }
    }

    internal fun defaultHeadersJson(): String =
        JSONObject()
            .put("x-elizaos-client-id", "alpha-overlay")
            .toString()
}
