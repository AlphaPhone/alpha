package ai.alphacompute.nativeapp.browser

import ai.eliza.plugins.browsersurface.BrowserEffectWatch
import ai.eliza.plugins.browsersurface.BrowserPageReading
import ai.eliza.plugins.browsersurface.BrowserWebOrigin
import android.content.Context
import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Result of evaluating a browser page control command or policy check. */
sealed interface PageControlOutcome {
    data class Success(val resultJson: String) : PageControlOutcome
    data class Failure(val errorCode: String, val detailJson: String? = null) : PageControlOutcome
}

internal data class ObservedPageControl(
    val nodeId: String,
    val selector: String,
    val tag: String,
    val type: String,
    val role: String,
    val label: String,
    val href: String,
    val sensitive: Boolean,
    val sensitiveKind: String = "",
    val scrollable: Boolean = false,
    val scrollDocument: Boolean = false,
    val consequence: String = "",
)

/**
 * Pure-JVM security, policy and HITL handoff classifier for isolated-world page control.
 *
 * Enforces:
 * - HTTPS origin pinning (no cleartext, no userInfo, no cross-origin drift)
 * - Fixed subaction allowlist (`snapshot`, `click`, `fill`, `select`, `scroll`, `follow`, `guide`)
 * - Never allows caller-supplied `taskPolicy`, `commitGrant`, or `answerBy`
 * - Blocks sensitive pages, password/OTP/card inputs, file uploads, and `COMMIT_CONTROL` buttons
 *   with structured HITL handoff codes (`NeedsPrivateSignIn`, `NeedsMFA`, `NeedsCaptcha`,
 *   `NeedsFileUpload`, `NeedsCommitApproval`, `NeedsUntrustedOriginApproval`)
 */
internal object BrowserPageControlPolicy {
    const val HANDOFF_PRIVATE_SIGN_IN = "NeedsPrivateSignIn"
    const val HANDOFF_MFA = "NeedsMFA"
    const val HANDOFF_CAPTCHA = "NeedsCaptcha"
    const val HANDOFF_FILE_UPLOAD = "NeedsFileUpload"
    const val HANDOFF_COMMIT_APPROVAL = "NeedsCommitApproval"
    const val HANDOFF_UNTRUSTED_ORIGIN = "NeedsUntrustedOriginApproval"

    private val ALLOWED_SUBACTIONS = setOf(
        "snapshot",
        "click",
        "fill",
        "select",
        "scroll",
        "follow",
        "guide",
    )
    private val EFFECT_SUBACTIONS = setOf("click", "fill", "select", "scroll", "follow")
    private val SCROLL_DIRECTIONS = setOf("up", "down", "left", "right")
    private val GUIDE_KINDS = setOf("show", "hide", "pause", "action-status")

    // Mirrors packages/os/browser/src/page-command.mjs COMMIT_CONTROL verbatim.
    private val COMMIT_CONTROL_PATTERN = Regex(
        """\b(?:pay|pays|paying|payments?|submit|confirm|sign\s*in|sign\s*on|log\s*in|log\s*on|sign\s*up|verify|send|delete|remove|cancel|close\s+account|authori[sz]e|agree|accept|save|continue|proceed|buy|purchase|place\s+(?:my\s+|your\s+|the\s+)?order|order\s+now|check\s*out|schedule|transfer|donate|subscribe|(?:complete|finali[sz]e|process|execute)\s+(?:order|transaction|booking|appointment)|book\s+(?:now|appointment|visit|booking)|reserve\s+now|create\s+(?:an?\s+)?account|register|post\s+(?:comment|reply|message|now)|publish|wire|enroll|start\s+(?:free\s+)?trial)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val MFA_PATTERN = Regex(
        """(?:^|[^a-z0-9])(?:otp|totp|mfa|2fa|two[\s_-]*factor|multi[\s_-]*factor|one[\s_-]*time|verification[\s_-]*code|security[\s_-]*code|auth(?:entication)?[\s_-]*code)(?:$|[^a-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    private val AUTH_PATH_PATTERN = Regex(
        """(?:^|[^a-z0-9])(?:signin|sign-in|login|log-in|oauth|oauth2|sso|authorize|accounts?|identity|passkey|password|passwords|vault|recovery|reset-password)(?:$|[^a-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    private val PAYMENT_PATTERN = Regex(
        """(?:^|[^a-z0-9])(?:checkout|payment|payments|billing|pay|bank|chase|wellsfargo|bofa|bankofamerica|citibank|capitalone|amex|paypal|venmo|stripe|coinbase|schwab|fidelity|vanguard|cc-number|cc-csc|cc-exp|card[\s_-]*number|cvv|cvc)(?:$|[^a-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    internal fun optNonNullString(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val raw = obj.opt(key) ?: return ""
        if (raw === JSONObject.NULL) return ""
        return raw.toString().trim()
    }

    internal fun isSensitiveValue(raw: Any?): Boolean = when (raw) {
        null, JSONObject.NULL -> false
        is Boolean -> raw
        is String -> {
            val trimmed = raw.trim().lowercase(Locale.ROOT)
            trimmed.isNotEmpty() && trimmed != "false" && trimmed != "null"
        }
        else -> false
    }

    internal fun handoffDetailJson(
        handoff: String,
        category: String? = null,
        label: String? = null,
        origin: String? = null,
    ): String = JSONObject().apply {
        put("handoff", handoff)
        if (!category.isNullOrBlank()) put("category", category)
        if (!label.isNullOrBlank()) put("label", label.trim().take(120))
        if (!origin.isNullOrBlank() && origin.startsWith("https://")) put("origin", origin)
    }.toString()

    fun urlHandoffDetailJson(handoff: String, url: String?): String? {
        if (handoff == "POLICY_BLOCKED") return null
        val origin = BrowserWebOrigin.of(url)?.takeIf { it.startsWith("https://") }
        val category = if (handoff == HANDOFF_COMMIT_APPROVAL) "payment" else null
        return handoffDetailJson(handoff = handoff, category = category, origin = origin)
    }

    fun classifyUrlHandoff(url: String?): String? {
        val clean = BrowserUrlEngine.sanitizeWebUrl(url) ?: return "POLICY_BLOCKED"
        val origin = BrowserWebOrigin.of(clean) ?: return "POLICY_BLOCKED"
        if (!origin.startsWith("https://")) return "POLICY_BLOCKED"
        val lower = clean.lowercase(Locale.ROOT)
        if (!BrowserUrlEngine.isSensitivePageUrl(clean) && !BrowserPageReading.sensitiveUrl(clean)) {
            return null
        }
        return when {
            MFA_PATTERN.containsMatchIn(lower) -> HANDOFF_MFA
            PAYMENT_PATTERN.containsMatchIn(lower) -> HANDOFF_COMMIT_APPROVAL
            AUTH_PATH_PATTERN.containsMatchIn(lower) -> HANDOFF_PRIVATE_SIGN_IN
            else -> HANDOFF_PRIVATE_SIGN_IN
        }
    }

    fun extractObservedControls(snapshotResult: JSONObject): Map<String, ObservedPageControl> {
        val out = LinkedHashMap<String, ObservedPageControl>()
        val elements = snapshotResult.optJSONArray("elements") ?: return out
        for (index in 0 until elements.length()) {
            val item = elements.optJSONObject(index) ?: continue
            val id = optNonNullString(item, "id").ifEmpty { optNonNullString(item, "nodeId") }
            if (id.isEmpty()) continue
            val type = optNonNullString(item, "type").lowercase(Locale.ROOT)
            val rawSensitive = if (item.isNull("sensitive")) null else item.opt("sensitive")
            val sensitive = isSensitiveValue(rawSensitive) || type == "password"
            val sensitiveKind = (rawSensitive as? String)?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() && it != "true" && it != "false" && it != "null" }
                .orEmpty()
            val label = listOf(
                optNonNullString(item, "label"),
                optNonNullString(item, "text"),
                optNonNullString(item, "ariaLabel"),
                optNonNullString(item, "fieldName"),
                optNonNullString(item, "name"),
                optNonNullString(item, "placeholder"),
                optNonNullString(item, "title"),
            ).filter { it.isNotBlank() }.distinct().joinToString(" ")
            val selector = optNonNullString(item, "targetSelector")
                .ifEmpty { optNonNullString(item, "selector") }
            val scrollObj = item.optJSONObject("scroll")
            val scrollable = scrollObj != null || item.optBoolean("scrollOnly", false)
            val scrollDocument = scrollObj?.optBoolean("document", false) == true
            out[id] = ObservedPageControl(
                nodeId = id,
                selector = selector,
                tag = optNonNullString(item, "tag").lowercase(Locale.ROOT),
                type = type,
                role = optNonNullString(item, "role").lowercase(Locale.ROOT),
                label = label,
                href = optNonNullString(item, "href"),
                sensitive = sensitive,
                sensitiveKind = sensitiveKind,
                scrollable = scrollable,
                scrollDocument = scrollDocument,
                consequence = optNonNullString(item, "consequence").lowercase(Locale.ROOT),
            )
        }
        return out
    }

    fun detectSnapshotBlockerHandoff(snapshotResult: JSONObject): String? {
        val blockers = snapshotResult.optJSONArray("blockers") ?: return null
        for (index in 0 until blockers.length()) {
            val blocker = blockers.optJSONObject(index) ?: continue
            val kind = optNonNullString(blocker, "kind").lowercase(Locale.ROOT)
            val covers = optNonNullString(blocker, "covers").lowercase(Locale.ROOT)
            if (kind == "captcha") return HANDOFF_CAPTCHA
            if (covers == "viewport" || blocker.optBoolean("overlay", false)) {
                when (kind) {
                    "login-wall", "auth-wall", "sign-in" -> return HANDOFF_PRIVATE_SIGN_IN
                    "mfa", "otp", "two-factor" -> return HANDOFF_MFA
                    "paywall", "checkout" -> return HANDOFF_COMMIT_APPROVAL
                }
            }
        }
        return null
    }

    sealed interface PreparedCommand {
        data class Ready(
            val subaction: String,
            val sanitizedCommand: JSONObject,
            val expectedDocumentId: String?,
        ) : PreparedCommand

        data class Rejected(val errorCode: String, val detailJson: String? = null) : PreparedCommand
    }

    fun prepareCommand(
        rawCommandJson: String,
        currentUrl: String?,
        tabId: String,
        currentDocumentId: String?,
        currentSnapshotId: String?,
        observedControls: Map<String, ObservedPageControl>,
        nowMs: Long,
        policyTtlMs: Long = 15_000L,
    ): PreparedCommand {
        if (rawCommandJson.isBlank() || rawCommandJson.length > 32_768) {
            return PreparedCommand.Rejected("INVALID_REQUEST")
        }
        val parsed = runCatching { JSONObject(rawCommandJson) }.getOrNull()
            ?: return PreparedCommand.Rejected("INVALID_REQUEST")
        val subaction = optNonNullString(parsed, "subaction")
        if (subaction !in ALLOWED_SUBACTIONS) {
            return PreparedCommand.Rejected("UNSUPPORTED")
        }

        val urlHandoff = classifyUrlHandoff(currentUrl)
        if (urlHandoff != null) {
            return PreparedCommand.Rejected(urlHandoff, urlHandoffDetailJson(urlHandoff, currentUrl))
        }
        val origin = BrowserWebOrigin.of(currentUrl) ?: return PreparedCommand.Rejected("POLICY_BLOCKED")

        val requestedDocument = optNonNullString(parsed, "documentId").takeIf { it.isNotEmpty() }
        val requestedSnapshot = optNonNullString(parsed, "snapshotId").takeIf { it.isNotEmpty() }
        val requestedNodeId = optNonNullString(parsed, "nodeId").takeIf { it.isNotEmpty() }

        val sanitized = JSONObject()
        sanitized.put("subaction", subaction)
        sanitized.put("answerBy", nowMs + policyTtlMs)

        when (subaction) {
            "snapshot" -> {
                if (parsed.has("structuredRegions")) {
                    val regions = parsed.opt("structuredRegions")
                    if (regions !is Boolean) return PreparedCommand.Rejected("INVALID_REQUEST")
                    sanitized.put("structuredRegions", regions)
                }
                return PreparedCommand.Ready(subaction, sanitized, requestedDocument)
            }
            "guide" -> {
                val guidance = parsed.optJSONObject("guidance")
                    ?: return PreparedCommand.Rejected("INVALID_REQUEST")
                val kind = optNonNullString(guidance, "kind")
                if (kind !in GUIDE_KINDS || guidance.has("answers") || guidance.has("answerKey") ||
                    optNonNullString(guidance, "tone") == "offer"
                ) {
                    return PreparedCommand.Rejected("INVALID_REQUEST")
                }
                sanitized.put("guidance", JSONObject(guidance.toString()))
                val guideDoc = requestedDocument ?: currentDocumentId
                return PreparedCommand.Ready(subaction, sanitized, guideDoc)
            }
        }

        // Effect subactions: click, fill, select, scroll, follow
        val activeDoc = currentDocumentId ?: return PreparedCommand.Rejected("UNAVAILABLE")
        val activeSnap = currentSnapshotId ?: return PreparedCommand.Rejected("STALE_REF")
        if (requestedDocument != null && requestedDocument != activeDoc) {
            return PreparedCommand.Rejected("STALE_REF")
        }
        if (requestedSnapshot != null && requestedSnapshot != activeSnap) {
            return PreparedCommand.Rejected("STALE_REF")
        }
        sanitized.put("snapshotId", activeSnap)

        val resolvedNodeId = if (subaction == "scroll" && requestedNodeId == null) {
            resolveDefaultScrollNodeId(observedControls)
                ?: return PreparedCommand.Rejected("INVALID_REQUEST")
        } else {
            requestedNodeId
        }
        if (resolvedNodeId == null) {
            return PreparedCommand.Rejected("INVALID_REQUEST")
        }
        // page-command.mjs keys state.nodes by String(nodes.size); always keep nodeId as a JSON string.
        sanitized.put("nodeId", resolvedNodeId)

        val observed = observedControls[resolvedNodeId]
        if (observed != null) {
            val controlHandoff = classifyControlHandoff(subaction, observed, origin)
            if (controlHandoff != null) {
                return PreparedCommand.Rejected(
                    controlHandoff,
                    controlHandoffDetailJson(controlHandoff, observed, origin),
                )
            }
        }

        when (subaction) {
            "fill", "select" -> {
                val text = parsed.opt("text") as? String
                    ?: return PreparedCommand.Rejected("INVALID_REQUEST")
                if (text.length > 4_096 || text.any { it.code < 0x20 && it != '\n' && it != '\t' }) {
                    return PreparedCommand.Rejected("INVALID_REQUEST")
                }
                if (BrowserPageTextSanitizer.sensitiveDraft(text)) {
                    return PreparedCommand.Rejected("POLICY_BLOCKED")
                }
                sanitized.put("text", text)
            }
            "scroll" -> {
                val direction = optNonNullString(parsed, "direction")
                if (direction !in SCROLL_DIRECTIONS) {
                    return PreparedCommand.Rejected("INVALID_REQUEST")
                }
                sanitized.put("direction", direction)
            }
        }

        val targetEntry = JSONObject().apply {
            val selector = observed?.selector.orEmpty()
            put("selector", selector)
            put("action", subaction)
            if (selector.isEmpty()) {
                put("nodeId", resolvedNodeId)
                put("snapshotId", activeSnap)
            }
        }
        val taskPolicy = JSONObject().apply {
            put("origin", origin)
            put("expiresAt", nowMs + policyTtlMs)
            put("maxConsequence", "stage")
            put("allowSameDocumentNavigation", true)
            put("allowSameOriginNavigation", true)
            put("allowSameOriginRequests", true)
            put("allowSameSiteSubdomains", false)
            put("allowNewTabFollow", false)
            put("guidanceScope", "$tabId:$activeDoc")
            if (observed != null && observed.selector.isNotEmpty()) {
                put("expectedSelector", observed.selector)
            }
            put("targets", JSONArray().put(targetEntry))
        }
        sanitized.put("taskPolicy", taskPolicy)
        return PreparedCommand.Ready(subaction, sanitized, activeDoc)
    }

    internal fun resolveDefaultScrollNodeId(observedControls: Map<String, ObservedPageControl>): String? =
        observedControls.values.firstOrNull { it.scrollDocument }?.nodeId
            ?: observedControls.values.firstOrNull { it.scrollable }?.nodeId

    internal fun isPaymentControl(control: ObservedPageControl): Boolean {
        if (control.sensitiveKind == "payment-card" || control.sensitiveKind == "bank-account") return true
        val lower = control.label.lowercase(Locale.ROOT)
        return PAYMENT_PATTERN.containsMatchIn(lower) ||
            Regex("""\b(?:pay|buy|purchase|checkout|check\s*out|place\s+(?:my\s+|your\s+|the\s+)?order|order\s+now)\b""").containsMatchIn(lower)
    }

    internal fun controlHandoffDetailJson(
        handoff: String,
        control: ObservedPageControl,
        pageOrigin: String,
    ): String {
        val safeLabel = if (control.sensitive) null else control.label.takeIf { it.isNotBlank() }
        val category = when (handoff) {
            HANDOFF_COMMIT_APPROVAL -> if (isPaymentControl(control)) "payment" else "commit"
            else -> null
        }
        val origin = if (handoff == HANDOFF_UNTRUSTED_ORIGIN) {
            BrowserWebOrigin.of(control.href)?.takeIf { it.startsWith("https://") } ?: pageOrigin
        } else {
            pageOrigin
        }
        return handoffDetailJson(handoff = handoff, category = category, label = safeLabel, origin = origin)
    }

    internal fun classifyControlHandoff(
        subaction: String,
        control: ObservedPageControl,
        pageOrigin: String,
    ): String? {
        if (control.type == "file") return HANDOFF_FILE_UPLOAD
        if (control.type == "password" || control.sensitiveKind == "password") return HANDOFF_PRIVATE_SIGN_IN
        if (control.sensitiveKind == "one-time-code" || MFA_PATTERN.containsMatchIn(control.label)) return HANDOFF_MFA
        if (control.sensitive) {
            return when {
                isPaymentControl(control) -> HANDOFF_COMMIT_APPROVAL
                MFA_PATTERN.containsMatchIn(control.label) -> HANDOFF_MFA
                else -> HANDOFF_PRIVATE_SIGN_IN
            }
        }
        if (PAYMENT_PATTERN.containsMatchIn(control.label) && subaction in setOf("click", "fill", "select")) {
            return HANDOFF_COMMIT_APPROVAL
        }
        if (subaction == "click" && (control.consequence == "commit" || COMMIT_CONTROL_PATTERN.containsMatchIn(control.label))) {
            return HANDOFF_COMMIT_APPROVAL
        }
        if (subaction == "follow" && control.href.isNotEmpty()) {
            val targetOrigin = BrowserWebOrigin.of(control.href)
            if (targetOrigin != null && targetOrigin != pageOrigin) {
                return HANDOFF_UNTRUSTED_ORIGIN
            }
        }
        return null
    }

    fun mapEngineErrorCode(rawKind: String?, message: String?): String {
        val kind = rawKind?.trim().orEmpty()
        val msg = message?.lowercase(Locale.ROOT).orEmpty()
        return when (kind) {
            "COMMIT_BLOCKED", "COMMIT_REQUIRED", HANDOFF_COMMIT_APPROVAL -> HANDOFF_COMMIT_APPROVAL
            "SENSITIVE_FIELD", "PASSWORD_FIELD", "AUTH_REQUIRED", HANDOFF_PRIVATE_SIGN_IN -> HANDOFF_PRIVATE_SIGN_IN
            "MFA_REQUIRED", "OTP_FIELD", HANDOFF_MFA -> HANDOFF_MFA
            "CAPTCHA", "CAPTCHA_DETECTED", HANDOFF_CAPTCHA -> HANDOFF_CAPTCHA
            "FILE_INPUT", "FILE_UPLOAD", HANDOFF_FILE_UPLOAD -> HANDOFF_FILE_UPLOAD
            "UNTRUSTED_ORIGIN", "CROSS_ORIGIN", HANDOFF_UNTRUSTED_ORIGIN -> HANDOFF_UNTRUSTED_ORIGIN
            "POLICY_BLOCKED" -> when {
                "captcha" in msg -> HANDOFF_CAPTCHA
                "password" in msg || "sign in" in msg || "login" in msg -> HANDOFF_PRIVATE_SIGN_IN
                "mfa" in msg || "otp" in msg || "verification code" in msg -> HANDOFF_MFA
                "file" in msg && "upload" in msg -> HANDOFF_FILE_UPLOAD
                "commit" in msg || "irreversible" in msg || "payment" in msg -> HANDOFF_COMMIT_APPROVAL
                "origin" in msg -> HANDOFF_UNTRUSTED_ORIGIN
                else -> "POLICY_BLOCKED"
            }
            "STALE_REF", "UNAVAILABLE", "BUSY", "INVALID_REQUEST", "UNSUPPORTED", "UNCERTAIN_OUTCOME" -> kind
            else -> "UNAVAILABLE"
        }
    }
}

/**
 * Capacitor-free isolated-world page control channel for standalone native Browser tabs.
 *
 * Uses AndroidX WebKit isolated execution world `eliza-surface-control-v1` + `control-channel.js`
 * (generated from Eliza's `native-control-channel.mjs` + `page-command.mjs` + `page-guidance.mjs`)
 * paired with `BrowserEffectWatch` network monitoring. Never runs in the page's JS world and
 * never attaches to private tabs.
 */
internal class BrowserPageControlChannel(
    private val webView: WebView,
    script: String,
    private val effects: BrowserEffectWatch,
) {
    private var documentId: String? = null
    private var documentOrigin: Uri? = null
    private var proxy: JavaScriptReplyProxy? = null
    private var snapshotId: String? = null
    private var observedControls: Map<String, ObservedPageControl> = emptyMap()
    private var sequence = 0L
    private var closed = false

    private data class Pending(
        val callback: (PageControlOutcome) -> Unit,
        val documentId: String,
        val sequence: Long,
        val effect: Boolean,
        val observation: Boolean,
        val isCurrent: () -> Boolean,
        val timeout: Runnable,
        val watchToken: Any?,
        val watchScope: String?,
    )

    private var pending: Pending? = null

    private data class WatchedEffect(val documentId: String, val sequence: Long, val scope: String)
    private var watchedEffect: WatchedEffect? = null

    val isReady: Boolean
        get() = !closed && documentId != null && proxy != null &&
            documentOrigin?.let { sameOrigin(it, webView.url) } == true

    init {
        if (supported() && script.isNotBlank()) {
            runCatching {
                val world = WebViewCompat.getExecutionWorld(webView, WORLD_NAME)
                WebViewCompat.addWebMessageListener(
                    webView,
                    CHANNEL_NAME,
                    setOf("*"),
                    world,
                ) { _, message, origin, mainFrame, reply ->
                    if (closed || !mainFrame || origin.scheme !in setOf("http", "https")) {
                        return@addWebMessageListener
                    }
                    val data = runCatching { JSONObject(message.data ?: return@addWebMessageListener) }.getOrNull()
                        ?: return@addWebMessageListener
                    val incomingDocument = data.optString("documentId")
                    if (incomingDocument.isBlank()) return@addWebMessageListener
                    if (data.optBoolean("ready")) {
                        if (documentId != incomingDocument) interrupt("The browser document changed")
                        documentId = incomingDocument
                        documentOrigin = origin
                        proxy = reply
                        return@addWebMessageListener
                    }
                    if (!sameOrigin(origin, webView.url)) return@addWebMessageListener
                    watchedEffect?.takeIf {
                        it.documentId == incomingDocument && it.sequence == data.optLong("sequence", -1)
                    }?.let { watched ->
                        watchedEffect = null
                        data.optJSONObject("result")?.let { result ->
                            result.optJSONObject("watchHandoff")?.let { handoff ->
                                val previous = result.optJSONObject("previousWatchHandoff")
                                effects.report(
                                    watched.scope,
                                    handoffOf(handoff),
                                    previous?.optString("scope"),
                                    previous?.let(::handoffOf),
                                )
                            }
                        }
                    }
                    val request = pending ?: return@addWebMessageListener
                    if (incomingDocument != request.documentId || data.optLong("sequence", -1) != request.sequence) {
                        return@addWebMessageListener
                    }
                    pending = null
                    webView.removeCallbacks(request.timeout)
                    if (!request.isCurrent()) {
                        request.callback(PageControlOutcome.Failure(outcomeCode(request.effect)))
                        return@addWebMessageListener
                    }
                    val result = data.optJSONObject("result")
                    if (result == null) {
                        request.callback(PageControlOutcome.Failure(outcomeCode(request.effect)))
                        return@addWebMessageListener
                    }
                    val error = result.optJSONObject("error")
                    val handoff = result.optJSONObject("watchHandoff")
                    result.remove("watchHandoff")
                    result.remove("previousWatchHandoff")
                    if (error != null) {
                        val mappedCode = BrowserPageControlPolicy.mapEngineErrorCode(
                            BrowserPageControlPolicy.optNonNullString(error, "kind"),
                            BrowserPageControlPolicy.optNonNullString(error, "message"),
                        )
                        if (mappedCode != "UNCERTAIN_OUTCOME") {
                            request.watchToken?.let(effects::cancel)
                        }
                        val detailJson = if (mappedCode in setOf(
                                BrowserPageControlPolicy.HANDOFF_PRIVATE_SIGN_IN,
                                BrowserPageControlPolicy.HANDOFF_MFA,
                                BrowserPageControlPolicy.HANDOFF_CAPTCHA,
                                BrowserPageControlPolicy.HANDOFF_FILE_UPLOAD,
                                BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL,
                                BrowserPageControlPolicy.HANDOFF_UNTRUSTED_ORIGIN,
                            )
                        ) {
                            val errMsg = BrowserPageControlPolicy.optNonNullString(error, "message").lowercase(Locale.ROOT)
                            val category = if (mappedCode == BrowserPageControlPolicy.HANDOFF_COMMIT_APPROVAL &&
                                ("pay" in errMsg || "checkout" in errMsg || "purchase" in errMsg || "order" in errMsg)
                            ) "payment" else null
                            BrowserPageControlPolicy.handoffDetailJson(
                                handoff = mappedCode,
                                category = category,
                                origin = BrowserWebOrigin.of(webView.url),
                            )
                        } else null
                        request.callback(PageControlOutcome.Failure(mappedCode, detailJson))
                    } else {
                        if (request.observation) {
                            request.watchScope?.let { scope -> reportWatch(result, scope, handoff) }
                            snapshotId = BrowserPageControlPolicy.optNonNullString(result, "snapshotId").takeIf { it.isNotBlank() }
                            observedControls = BrowserPageControlPolicy.extractObservedControls(result)
                            val blockerHandoff = BrowserPageControlPolicy.detectSnapshotBlockerHandoff(result)
                            if (blockerHandoff != null) {
                                result.put("handoff", blockerHandoff)
                            }
                        }
                        val envelope = JSONObject().apply {
                            put("documentId", incomingDocument)
                            put("frameScope", "main")
                            put("result", result)
                        }
                        request.callback(PageControlOutcome.Success(envelope.toString()))
                    }
                }
                WebViewCompat.addJavaScriptOnEvent(
                    webView,
                    script,
                    WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                    setOf("*"),
                    world,
                )
            }.onFailure { close() }
        }
    }

    fun execute(
        tabId: String,
        rawCommandJson: String,
        isCurrent: () -> Boolean,
        callback: (PageControlOutcome) -> Unit,
    ) {
        if (closed || !isCurrent()) {
            callback(PageControlOutcome.Failure("UNAVAILABLE"))
            return
        }
        val currentDocument = documentId
        val currentProxy = proxy
        if (currentDocument == null || currentProxy == null ||
            documentOrigin?.let { sameOrigin(it, webView.url) } != true
        ) {
            callback(PageControlOutcome.Failure("UNAVAILABLE"))
            return
        }
        if (pending != null) {
            callback(PageControlOutcome.Failure("BUSY"))
            return
        }

        val prepared = BrowserPageControlPolicy.prepareCommand(
            rawCommandJson = rawCommandJson,
            currentUrl = webView.url,
            tabId = tabId,
            currentDocumentId = currentDocument,
            currentSnapshotId = snapshotId,
            observedControls = observedControls,
            nowMs = System.currentTimeMillis(),
        )
        when (prepared) {
            is BrowserPageControlPolicy.PreparedCommand.Rejected -> {
                callback(PageControlOutcome.Failure(prepared.errorCode, prepared.detailJson))
                return
            }
            is BrowserPageControlPolicy.PreparedCommand.Ready -> {
                val command = prepared.sanitizedCommand
                val action = prepared.subaction
                val input = action in setOf("click", "fill", "select", "scroll", "follow")
                val effect = input && command.opt("validateOnly") != true
                val observation = action == "snapshot"
                if (prepared.expectedDocumentId != null && prepared.expectedDocumentId != currentDocument) {
                    callback(PageControlOutcome.Failure("STALE_REF"))
                    return
                }
                if (effect || observation) {
                    snapshotId = null
                    if (effect) observedControls = emptyMap()
                }
                val policy = command.optJSONObject("taskPolicy")
                val watchToken = if (policy != null && effect && action in setOf("click", "fill", "select", "scroll")) {
                    effects.arm(
                        policy.optString("origin"),
                        policy.optString("guidanceScope"),
                        action,
                        System.currentTimeMillis(),
                        policy.optLong("expiresAt"),
                        false,
                        null,
                        null,
                    )
                } else null
                val watchScope = if (observation) "$tabId:$currentDocument" else null
                sequence += 1
                watchedEffect = if (watchToken != null && policy != null) {
                    WatchedEffect(currentDocument, sequence, policy.optString("guidanceScope"))
                } else null
                val timeout = Runnable { interrupt("The page command timed out; observe before continuing") }
                pending = Pending(
                    callback = callback,
                    documentId = currentDocument,
                    sequence = sequence,
                    effect = effect,
                    observation = observation,
                    isCurrent = isCurrent,
                    timeout = timeout,
                    watchToken = watchToken,
                    watchScope = watchScope,
                )
                webView.postDelayed(timeout, COMMAND_TIMEOUT_MS)
                try {
                    currentProxy.postMessage(
                        JSONObject().apply {
                            put("documentId", currentDocument)
                            put("sequence", sequence)
                            put("command", command)
                        }.toString(),
                    )
                } catch (_: Exception) {
                    interrupt("The page command connection failed; observe before continuing")
                }
            }
        }
    }

    fun interrupt(message: String, navigation: Boolean = false) {
        snapshotId = null
        observedControls = emptyMap()
        val request = pending
        pending = null
        if (navigation) {
            documentId = null
            documentOrigin = null
            proxy = null
            effects.close(System.currentTimeMillis())
        }
        if (request != null) {
            webView.removeCallbacks(request.timeout)
            request.callback(PageControlOutcome.Failure(outcomeCode(request.effect)))
        }
    }

    fun close() {
        if (closed) return
        closed = true
        interrupt("The browser tab closed", navigation = true)
        runCatching {
            val world = WebViewCompat.getExecutionWorld(webView, WORLD_NAME)
            WebViewCompat.removeWebMessageListener(webView, world, CHANNEL_NAME)
        }
    }

    private fun handoffOf(handoff: JSONObject?): BrowserEffectWatch.Handoff {
        val presses = handoff?.optJSONArray("presses")
            ?.let { list -> LongArray(list.length()) { list.optLong(it) } } ?: LongArray(0)
        val activatedAt = (handoff?.opt("activatedAt") as? Number)?.toLong()
        val consented = handoff?.optJSONArray("consentedUrls")
            ?.let { list -> (0 until list.length()).map { list.optString(it) } } ?: emptyList()
        val expected = handoff?.optJSONObject("expected")
        return BrowserEffectWatch.Handoff(
            presses,
            activatedAt,
            consented,
            expected?.opt("url") as? String,
            expected?.opt("method") as? String,
            expected?.optBoolean("exact") == true,
        )
    }

    private fun reportWatch(result: JSONObject, scope: String, handoff: JSONObject?) {
        val violation = effects.read(scope, handoffOf(handoff))
        if (violation != null && !result.has("effectViolation")) result.put("effectViolation", violation)
        result.put(
            "effectWatch",
            JSONObject().apply {
                put("frames", "all")
                put("unseen", JSONArray(BrowserEffectWatch.UNSEEN))
            },
        )
    }

    companion object {
        private const val WORLD_NAME = "eliza-surface-control-v1"
        private const val CHANNEL_NAME = "elizaSurfaceControl"
        private const val COMMAND_TIMEOUT_MS = 5_000L

        @Volatile
        private var cachedScript: String? = null

        fun loadScript(context: Context): String? {
            cachedScript?.let { return it }
            return runCatching {
                context.assets.open("control-channel.js").bufferedReader().use { it.readText() }
            }.getOrNull()?.takeIf { it.isNotBlank() }?.also { cachedScript = it }
        }

        fun supported(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }.getOrDefault(false)

        private fun outcomeCode(effect: Boolean): String = if (effect) "UNCERTAIN_OUTCOME" else "STALE_REF"

        private fun sameOrigin(origin: Uri, address: String?): Boolean {
            val current = address?.let(Uri::parse) ?: return false
            fun port(uri: Uri) = if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80
            return origin.scheme in setOf("http", "https") &&
                origin.scheme == current.scheme &&
                origin.host == current.host &&
                port(origin) == port(current)
        }
    }
}
