package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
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

    /** Resident agent HTTP-over-Binder endpoints for control and notifications. */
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

    private fun defaultHeadersJson(): String =
        JSONObject()
            .put("Content-Type", "application/json")
            .put("X-Alpha-Client", "alpha-overlay")
            .toString()
}
