package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.PhoneUseHudState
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

    /** Resident agent HTTP-over-Binder endpoints for chat, control, and notifications. */
    const val PATH_CHAT: String = "/api/chat"
    const val PATH_CONTROL_STATE: String = "/api/alpha/control/state"
    const val PATH_CONTROL_LEASE: String = "/api/alpha/control/lease"
    const val PATH_CONTROL_STOP: String = "/api/alpha/control/stop"
    const val PATH_CONTROL_INTERRUPT: String = "/api/alpha-control/interrupt"
    const val PATH_NOTIFICATIONS_STATUS: String = "/api/alpha/notifications/status"

    const val DEFAULT_STOP_REASON: String = "kill_switch"
    const val INLINE_BODY_LIMIT_BYTES: Int = 65_536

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
        val packageName: String,
        val usedOps: Int,
        val maxOps: Int,
        val surface: ExecutionSurface,
        val displayId: Int,
        val tier: ControlLadderTier,
        val takeoverPaused: Boolean,
        val takeoverTrigger: TakeoverTrigger,
        val needsReconcile: Boolean = false,
    )

    /** Parsed `/api/alpha/notifications/status` live health snapshot from the resident agent. */
    data class BrokerNotificationsStatus(
        val llmMode: String,
        val localReady: Boolean,
        val freeRamMb: Int,
        val digestCount: Int,
        val redactedCount: Int,
    )

    /** Parsed `/api/chat` live reply from the resident agent. */
    data class BrokerChatReply(
        val text: String,
        val receipts: List<AssistToolReceipt>,
    )

    /** Honest outcome for a live `/api/chat` request over `IAlphaAgentBroker`. */
    sealed interface BrokerChatOutcome {
        data class Success(val reply: BrokerChatReply) : BrokerChatOutcome
        data class Unavailable(val reason: String) : BrokerChatOutcome
        data class Failed(val status: Int, val message: String) : BrokerChatOutcome
    }

    /** Normalized Share Sheet payload extracted from `ACTION_SEND` / `ACTION_SEND_MULTIPLE`. */
    data class SharedPromptPayload(
        val draftPrompt: String,
        val attachments: List<String>,
        val context: ActiveAppContext,
    )

    /** Builds a `POST /api/chat` Binder frame for Ask Alpha. */
    fun buildChatRequest(
        callId: String,
        prompt: String,
        activeContext: ActiveAppContext? = null,
        sharedAttachments: List<String> = emptyList(),
    ): BrokerRequestFrame {
        val root = JSONObject()
            .put("message", prompt.trim())
            .put("source", "os-overlay")
        if (activeContext != null) {
            if (activeContext.packageName.isNotBlank()) {
                root.put("contextPackage", activeContext.packageName)
            }
            if (activeContext.appName.isNotBlank()) {
                root.put("contextLabel", activeContext.appName)
            }
        }
        val cleanAttachments = sharedAttachments.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanAttachments.isNotEmpty()) {
            val array = JSONArray()
            cleanAttachments.forEach { array.put(it) }
            root.put("attachments", array)
        }
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CHAT,
            inlineBody = root.toString().toByteArray(StandardCharsets.UTF_8),
            headersJson = defaultHeadersJson(),
        )
    }

    /** Parses a live `/api/chat` JSON payload safely (returns null when empty or malformed). */
    fun parseChatResponse(rawJson: String, nextSnapId: Int = 1): BrokerChatReply? = runCatching {
        val root = JSONObject(rawJson)
        val rawReply = firstNonBlank(
            root.optString("reply", ""),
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
                    verified = item.optBoolean("verified", true),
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
                    verified = root.optBoolean("verified", true),
                )
            }
        }
        if (cleanReply.isEmpty() && receipts.isEmpty()) return null
        BrokerChatReply(text = cleanReply, receipts = receipts)
    }.getOrNull()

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
    fun buildControlResumeRequest(callId: String): BrokerRequestFrame {
        val payload = JSONObject().put("resumeTakeover", true).toString()
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CONTROL_LEASE,
            inlineBody = payload.toByteArray(StandardCharsets.UTF_8),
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

    /** Builds a companion `POST /api/alpha-control/interrupt` Binder frame. */
    fun buildControlInterruptRequest(
        callId: String,
        reason: String = DEFAULT_STOP_REASON,
    ): BrokerRequestFrame {
        val safeReason = reason.trim().ifEmpty { DEFAULT_STOP_REASON }
        val payload = JSONObject().put("reason", safeReason).toString()
        return BrokerRequestFrame(
            callId = callId,
            method = "POST",
            path = PATH_CONTROL_INTERRUPT,
            inlineBody = payload.toByteArray(StandardCharsets.UTF_8),
            headersJson = defaultHeadersJson(),
        )
    }

    /** Builds a `GET /api/alpha/notifications/status` Binder frame. */
    fun buildNotificationsStatusRequest(callId: String): BrokerRequestFrame = BrokerRequestFrame(
        callId = callId,
        method = "GET",
        path = PATH_NOTIFICATIONS_STATUS,
        inlineBody = null,
        headersJson = defaultHeadersJson(),
    )

    /** Parses `/api/alpha/control/state` JSON safely (returns null on malformed payloads). */
    fun parseControlStateResponse(rawJson: String): BrokerControlSnapshot? = runCatching {
        val root = JSONObject(rawJson)
        val lease = root.optJSONObject("lease")
        val status = lease?.optString("status", "").orEmpty()
        val leaseActive = status == "LeaseActive"
        val packageName = lease?.optString("packageName", "").orEmpty().trim()
        val usedOps = lease?.optInt("usedOps", 0) ?: 0
        val maxOps = (lease?.optInt("maxOps", 6) ?: 6).coerceAtLeast(1)
        val rawMode = lease?.optString("mode", "").orEmpty()
        val surface = if (rawMode.equals("ModeVirtualDisplay", ignoreCase = true) ||
            rawMode.equals("virtual_display", ignoreCase = true)
        ) {
            ExecutionSurface.VIRTUAL_DISPLAY
        } else {
            ExecutionSurface.FOREGROUND
        }
        val displayId = lease?.optInt(
            "displayId",
            if (surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID
            } else {
                PhoneUseHudState.FOREGROUND_DISPLAY_ID
            },
        ) ?: PhoneUseHudState.FOREGROUND_DISPLAY_ID

        val rawTier = root.optString("tier", "")
        val tier = when (rawTier) {
            "TierPrivileged" -> ControlLadderTier.CONTROL_BRIDGE_V2
            "TierAccessibility" -> ControlLadderTier.ACCESSIBILITY
            "AppFunctions" -> ControlLadderTier.APP_FUNCTIONS
            else -> if (surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                ControlLadderTier.CONTROL_BRIDGE_V2
            } else {
                ControlLadderTier.APP_FUNCTIONS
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
        val needsReconcile = root.optBoolean("needsReconcile", takeoverPaused)

        BrokerControlSnapshot(
            leaseActive = leaseActive,
            packageName = packageName,
            usedOps = usedOps.coerceIn(0, maxOps),
            maxOps = maxOps,
            surface = if (takeoverPaused) ExecutionSurface.FOREGROUND else surface,
            displayId = if (takeoverPaused) PhoneUseHudState.FOREGROUND_DISPLAY_ID else displayId,
            tier = tier,
            takeoverPaused = takeoverPaused,
            takeoverTrigger = takeoverTrigger,
            needsReconcile = needsReconcile,
        )
    }.getOrNull()

    /** Parses `/api/alpha/notifications/status` JSON safely (returns null on malformed payloads). */
    fun parseNotificationsStatusResponse(rawJson: String): BrokerNotificationsStatus? = runCatching {
        val root = JSONObject(rawJson)
        BrokerNotificationsStatus(
            llmMode = root.optString("llmMode", "local"),
            localReady = root.optBoolean("localReady", false),
            freeRamMb = root.optInt("freeRamMb", 0),
            digestCount = root.optInt("digestCount", 0),
            redactedCount = root.optInt("redactedCount", 0),
        )
    }.getOrNull()

    /** Applies a live resident-agent control snapshot cleanly onto [PhoneUseHudState]. */
    fun applyControlSnapshot(
        current: PhoneUseHudState,
        snapshot: BrokerControlSnapshot,
        resolvedAppLabel: String? = null,
    ): PhoneUseHudState {
        val targetAppName = resolvedAppLabel?.takeIf { it.isNotBlank() }
            ?: humanizePackageName(snapshot.packageName).ifEmpty { current.targetAppName }
        val targetPackage = snapshot.packageName.ifEmpty { current.targetPackage }

        val lifecycle = when {
            snapshot.takeoverPaused -> HudLifecycleState.PAUSED_FOR_TAKEOVER
            snapshot.leaseActive -> HudLifecycleState.RUNNING
            else -> HudLifecycleState.STOPPED
        }
        return current.copy(
            targetAppName = targetAppName,
            targetPackage = targetPackage,
            surface = snapshot.surface,
            displayId = snapshot.displayId,
            activeTier = snapshot.tier,
            lifecycle = lifecycle,
            usedOps = snapshot.usedOps,
            maxOps = snapshot.maxOps,
            reconciliationRequired = snapshot.needsReconcile,
            takeoverTrigger = if (snapshot.takeoverPaused) snapshot.takeoverTrigger else TakeoverTrigger.NONE,
            takeoverCardExpanded = snapshot.takeoverPaused,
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
    ): ActiveAppContext? {
        val cleanUri = webUri?.trim().orEmpty()
        if (cleanUri.isNotEmpty()) {
            val host = runCatching { URI(cleanUri).host?.removePrefix("www.") }.getOrNull().orEmpty()
            if (host.isNotEmpty()) {
                val pkg = packageName?.trim().orEmpty().ifEmpty { "android.intent.category.BROWSABLE" }
                return ActiveAppContext(
                    appName = host,
                    packageName = pkg,
                    pillLabel = "Reading page · $host",
                    availableAppFunctions = availableAppFunctions,
                    usesAppFunctions = availableAppFunctions > 0,
                )
            }
        }

        val cleanPkg = packageName?.trim().orEmpty()
        if (cleanPkg.isEmpty() || cleanPkg in IGNORED_CONTEXT_PACKAGES) return null

        val label = appLabel?.trim().orEmpty().ifEmpty { humanizePackageName(cleanPkg) }
        val usesFunctions = availableAppFunctions > 0
        val pillLabel = if (usesFunctions) {
            "AppFunctions · $label ($availableAppFunctions)"
        } else {
            "Reading screen · $label"
        }
        return ActiveAppContext(
            appName = label,
            packageName = cleanPkg,
            pillLabel = pillLabel,
            availableAppFunctions = availableAppFunctions,
            usesAppFunctions = usesFunctions,
        )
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

    private fun defaultHeadersJson(): String =
        JSONObject()
            .put("Content-Type", "application/json")
            .put("X-Alpha-Client", "alpha-overlay")
            .toString()
}
