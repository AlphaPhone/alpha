package ai.alphacompute.os.settings.vault

import android.os.SystemClock
import android.text.InputType
import android.view.View
import java.util.Locale

enum class AutofillFieldKind {
    USERNAME,
    EMAIL,
    PASSWORD,
    NEW_PASSWORD,
}

data class AutofillNodeSnapshot(
    val nodeId: String,
    val autofillHints: List<String> = emptyList(),
    val hint: String = "",
    val idEntry: String = "",
    val contentDescription: String = "",
    val className: String = "",
    val inputType: Int = 0,
    val autofillType: Int = View.AUTOFILL_TYPE_NONE,
    val textValue: String = "",
    val webDomain: String = "",
    val webScheme: String = "",
    val htmlTag: String = "",
    val htmlAttrs: Map<String, String> = emptyMap(),
    val isFocused: Boolean = false,
    val isVisible: Boolean = true,
    val isFocusable: Boolean = true,
)

data class ParsedAutofillForm(
    val packageName: String,
    val webDomain: String?,
    val webScheme: String?,
    val usernameNodeId: String?,
    val passwordNodeId: String?,
    val confirmPasswordNodeId: String?,
    val usernameValue: String,
    val passwordValue: String,
    val isSignUpForm: Boolean,
) {
    val hasCredentialFields: Boolean
        get() = passwordNodeId != null || usernameNodeId != null

    val autofillTargetNodeIds: List<String>
        get() = listOfNotNull(usernameNodeId, passwordNodeId, confirmPasswordNodeId).distinct()

    override fun toString(): String =
        "ParsedAutofillForm(packageName=$packageName, webDomain=$webDomain, hasUser=${usernameNodeId != null}, hasPass=${passwordNodeId != null}, isSignUp=$isSignUpForm)"
}

data class AutofillMatch(
    val record: VaultCredentialRecord,
    val score: Int,
    val matchedTarget: String,
)

sealed interface AutofillSaveDecision {
    data object Skip : AutofillSaveDecision
    data object Unchanged : AutofillSaveDecision
    data class Upsert(
        val draft: VaultCredentialDraft,
        val isUpdate: Boolean,
    ) : AutofillSaveDecision
}

sealed interface AutofillSaveOutcome {
    data object Skipped : AutofillSaveOutcome
    data class Upsert(
        val draft: VaultCredentialDraft,
        val isUpdate: Boolean,
    ) : AutofillSaveOutcome
    data class Failed(
        val reason: String,
    ) : AutofillSaveOutcome
}

object AlphaAutofillSession {
    const val UNLOCK_TTL_MS: Long = 120_000L

    private val lockObj = Any()

    @Volatile
    internal var monotonicClockMs: () -> Long = ::defaultMonotonicClockMs
    private var unlockedUntilMs: Long = 0L
    private var hasUnlockDeadline: Boolean = false

    internal fun defaultMonotonicClockMs(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Throwable) {
        System.nanoTime() / 1_000_000L
    }

    internal fun resetClockForTest() {
        synchronized(lockObj) {
            monotonicClockMs = ::defaultMonotonicClockMs
            unlockedUntilMs = 0L
            hasUnlockDeadline = false
        }
    }

    fun markUnlocked(nowMs: Long = monotonicClockMs(), ttlMs: Long = UNLOCK_TTL_MS) {
        synchronized(lockObj) {
            val clampedTtl = ttlMs.coerceAtLeast(0L)
            unlockedUntilMs = nowMs + clampedTtl
            hasUnlockDeadline = clampedTtl > 0L
        }
    }

    fun isUnlocked(nowMs: Long = monotonicClockMs()): Boolean =
        synchronized(lockObj) {
            hasUnlockDeadline && nowMs < unlockedUntilMs
        }

    fun lock() {
        synchronized(lockObj) {
            unlockedUntilMs = 0L
            hasUnlockDeadline = false
        }
    }
}

object AlphaAutofillEngine {
    const val SELF_PACKAGE = "ai.alphacompute.os.settings"
    const val ANDROID_APP_SCHEME = "androidapp://"

    private val KNOWN_BROWSER_PACKAGES = setOf(
        "ai.alphacompute.native.browser",
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        "app.vanadium.browser",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "com.brave.browser",
        "com.duckduckgo.mobile.android",
        "com.microsoft.emmx",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.sec.android.app.sbrowser",
        "org.cromite.cromite",
    )

    private val TWO_PART_PUBLIC_SUFFIXES = setOf(
        "co.uk",
        "org.uk",
        "gov.uk",
        "ac.uk",
        "com.au",
        "net.au",
        "org.au",
        "co.jp",
        "ne.jp",
        "or.jp",
        "com.br",
        "net.br",
        "org.br",
        "co.nz",
        "co.in",
        "com.mx",
        "co.kr",
        "com.sg",
        "com.hk",
        "com.tw",
        "co.za",
        "com.tr",
    )

    private val GENERIC_PACKAGE_TOKENS = setOf(
        "com",
        "org",
        "net",
        "app",
        "apps",
        "android",
        "mobile",
        "client",
        "native",
        "nativeapp",
        "google",
        "alpha",
        "alphacompute",
        "main",
        "prod",
        "release",
        "debug",
        "beta",
        "dev",
        "free",
        "pro",
        "lite",
        "plus",
        "internal",
    )

    private val NON_CREDENTIAL_KEYWORDS = listOf(
        "search",
        "query",
        "filter",
        "otp",
        "one-time",
        "onetime",
        "totp",
        "2fa",
        "mfa",
        "verification_code",
        "verify_code",
        "sms_code",
        "credit",
        "cardnumber",
        "card_number",
        "cvv",
        "cvc",
        "expir",
        "postal",
        "zipcode",
        "zip_code",
        "street",
        "address1",
        "captcha",
        "comment",
        "message",
        "subject",
        "compose",
        "note_body",
        "coupon",
        "promo",
    )

    private val PASSWORD_TOKENS = listOf(
        "password",
        "passwd",
        "passcode",
        "passphrase",
        "pwd",
    )

    private val NEW_PASSWORD_TOKENS = listOf(
        "new_password",
        "newpassword",
        "new-password",
        "confirm_password",
        "confirmpassword",
        "confirm-password",
        "repeat_password",
        "repeatpassword",
        "create_password",
        "createpassword",
        "retype_password",
        "verify_password",
    )

    private val EMAIL_TOKENS = listOf(
        "email",
        "e-mail",
        "e_mail",
        "mail_address",
        "mailaddress",
    )

    private val USERNAME_TOKENS = listOf(
        "username",
        "user_name",
        "user-name",
        "userid",
        "user_id",
        "login",
        "account_name",
        "accountname",
        "signin",
        "sign_in",
        "identifier",
        "handle",
    )

    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    fun isBrowserPackage(packageName: String): Boolean {
        val clean = packageName.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        return clean in KNOWN_BROWSER_PACKAGES || clean.contains(".browser")
    }

    fun normalizeHost(raw: String): String {
        var value = raw.trim().lowercase(Locale.ROOT)
        if (value.isEmpty()) return ""
        if (value.startsWith(ANDROID_APP_SCHEME)) {
            return ""
        }
        val schemeIdx = value.indexOf("://")
        if (schemeIdx >= 0) {
            value = value.substring(schemeIdx + 3)
        }
        val atIdx = value.indexOf('@')
        if (atIdx >= 0 && (value.indexOf('/') < 0 || atIdx < value.indexOf('/'))) {
            value = value.substring(atIdx + 1)
        }
        val slashIdx = value.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (slashIdx >= 0) {
            value = value.substring(0, slashIdx)
        }
        val colonIdx = value.indexOf(':')
        if (colonIdx >= 0 && !value.startsWith("[")) {
            value = value.substring(0, colonIdx)
        }
        value = value.trimEnd('.')
        while (value.startsWith("www.")) {
            value = value.removePrefix("www.")
        }
        if (value.isEmpty() || value.contains(' ')) return ""
        return value
    }

    fun extractAndroidAppPackage(rawWebsite: String): String? {
        val trimmed = rawWebsite.trim().lowercase(Locale.ROOT)
        if (trimmed.startsWith(ANDROID_APP_SCHEME)) {
            return trimmed.removePrefix(ANDROID_APP_SCHEME)
                .substringBefore('/')
                .trim()
                .takeIf { it.isNotEmpty() }
        }
        return null
    }

    fun registrableDomain(host: String): String {
        val normalized = normalizeHost(host)
        if (normalized.isEmpty()) return ""
        if (normalized == "localhost" || IPV4_REGEX.matches(normalized) || !normalized.contains('.')) {
            return normalized
        }
        val parts = normalized.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (lastTwo in TWO_PART_PUBLIC_SUFFIXES && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    fun classifyNode(node: AutofillNodeSnapshot): AutofillFieldKind? {
        val hintsLower = node.autofillHints.map { it.trim().lowercase(Locale.ROOT) }
        val autoComplete = node.htmlAttrs["autocomplete"].orEmpty().trim().lowercase(Locale.ROOT)
        val combinedHints = buildList {
            addAll(hintsLower)
            if (autoComplete.isNotEmpty()) {
                addAll(autoComplete.split(Regex("""\s+""")))
            }
        }
        for (h in combinedHints) {
            when (h) {
                "new-password", "newpassword" -> return AutofillFieldKind.NEW_PASSWORD
                "password", "current-password" -> return AutofillFieldKind.PASSWORD
                "email", "emailaddress", "email-address", "email_address" -> return AutofillFieldKind.EMAIL
                "username", "new-username", "user-name" -> return AutofillFieldKind.USERNAME
                "one-time-code", "off", "cc-number", "cc-csc", "cc-exp", "postal-code", "street-address" -> return null
            }
        }

        val htmlType = node.htmlAttrs["type"].orEmpty().trim().lowercase(Locale.ROOT)
        if (htmlType in setOf("hidden", "submit", "button", "checkbox", "radio", "file", "search", "date", "number", "tel")) {
            return null
        }

        val metadata = listOf(
            node.idEntry,
            node.hint,
            node.contentDescription,
            node.htmlAttrs["name"].orEmpty(),
            node.htmlAttrs["id"].orEmpty(),
            node.htmlAttrs["placeholder"].orEmpty(),
            node.htmlAttrs["aria-label"].orEmpty(),
        ).joinToString(" ").lowercase(Locale.ROOT)

        val isPasswordInputType = isPasswordInputType(node.inputType)
        if (htmlType == "password" || isPasswordInputType) {
            return if (NEW_PASSWORD_TOKENS.any { metadata.contains(it) }) {
                AutofillFieldKind.NEW_PASSWORD
            } else {
                AutofillFieldKind.PASSWORD
            }
        }

        if (htmlType == "email" || isEmailInputType(node.inputType)) {
            if (NON_CREDENTIAL_KEYWORDS.any { metadata.contains(it) }) return null
            return AutofillFieldKind.EMAIL
        }

        if (!isEditableField(node)) {
            return null
        }

        if (NON_CREDENTIAL_KEYWORDS.any { metadata.contains(it) }) {
            return null
        }

        if (NEW_PASSWORD_TOKENS.any { metadata.contains(it) }) {
            return AutofillFieldKind.NEW_PASSWORD
        }
        if (PASSWORD_TOKENS.any { matchesToken(metadata, it) }) {
            return AutofillFieldKind.PASSWORD
        }
        if (EMAIL_TOKENS.any { matchesToken(metadata, it) }) {
            return AutofillFieldKind.EMAIL
        }
        if (USERNAME_TOKENS.any { matchesToken(metadata, it) }) {
            return AutofillFieldKind.USERNAME
        }
        return null
    }

    fun parseForm(
        packageName: String,
        nodes: List<AutofillNodeSnapshot>,
    ): ParsedAutofillForm {
        val cleanPkg = packageName.trim()
        if (cleanPkg.equals(SELF_PACKAGE, ignoreCase = true)) {
            return ParsedAutofillForm(
                packageName = cleanPkg,
                webDomain = null,
                webScheme = null,
                usernameNodeId = null,
                passwordNodeId = null,
                confirmPasswordNodeId = null,
                usernameValue = "",
                passwordValue = "",
                isSignUpForm = false,
            )
        }

        var webDomain: String? = null
        var webScheme: String? = null
        for (node in nodes) {
            if (webDomain == null && node.webDomain.isNotBlank()) {
                val normalized = normalizeHost(node.webDomain)
                if (normalized.isNotEmpty()) {
                    webDomain = normalized
                    val rawDomainLower = node.webDomain.trim().lowercase(Locale.ROOT)
                    webScheme = node.webScheme.trim().lowercase(Locale.ROOT).ifEmpty {
                        when {
                            rawDomainLower.startsWith("http://") -> "http"
                            rawDomainLower.startsWith("https://") -> "https"
                            else -> "https"
                        }
                    }
                }
            }
        }

        data class Candidate(
            val index: Int,
            val node: AutofillNodeSnapshot,
            val kind: AutofillFieldKind,
            val explicitHint: Boolean,
        )

        val candidates = mutableListOf<Candidate>()
        nodes.forEachIndexed { idx, node ->
            val kind = classifyNode(node) ?: return@forEachIndexed
            val explicit = node.autofillHints.isNotEmpty() || !node.htmlAttrs["autocomplete"].isNullOrBlank()
            candidates.add(Candidate(idx, node, kind, explicit))
        }

        val passwordCandidates = candidates.filter {
            it.kind == AutofillFieldKind.PASSWORD || it.kind == AutofillFieldKind.NEW_PASSWORD
        }
        val visiblePasswords = passwordCandidates.filter { it.node.isVisible }.ifEmpty { passwordCandidates }
        val primaryPassword = visiblePasswords.firstOrNull { it.node.isFocused }
            ?: visiblePasswords.firstOrNull()
        val confirmPassword = visiblePasswords.firstOrNull {
            primaryPassword != null && it.node.nodeId != primaryPassword.node.nodeId
        }

        val userCandidates = candidates.filter {
            it.kind == AutofillFieldKind.EMAIL || it.kind == AutofillFieldKind.USERNAME
        }
        val visibleUsers = userCandidates.filter { it.node.isVisible }.ifEmpty { userCandidates }
        val primaryUser = when {
            visibleUsers.isEmpty() -> null
            primaryPassword != null -> {
                val preceding = visibleUsers.filter { it.index < primaryPassword.index }
                preceding.lastOrNull { it.explicitHint }
                    ?: preceding.lastOrNull()
                    ?: visibleUsers.firstOrNull { it.node.isFocused }
                    ?: visibleUsers.firstOrNull()
            }
            else -> {
                visibleUsers.firstOrNull { it.node.isFocused }
                    ?: visibleUsers.firstOrNull { it.explicitHint }
                    ?: visibleUsers.firstOrNull()
            }
        }

        val isSignUp = primaryPassword?.kind == AutofillFieldKind.NEW_PASSWORD ||
            confirmPassword != null

        return ParsedAutofillForm(
            packageName = cleanPkg,
            webDomain = webDomain,
            webScheme = webScheme,
            usernameNodeId = primaryUser?.node?.nodeId,
            passwordNodeId = primaryPassword?.node?.nodeId,
            confirmPasswordNodeId = confirmPassword?.node?.nodeId,
            usernameValue = primaryUser?.node?.textValue?.trim().orEmpty(),
            passwordValue = primaryPassword?.node?.textValue.orEmpty(),
            isSignUpForm = isSignUp,
        )
    }

    fun matchCredentials(
        form: ParsedAutofillForm,
        records: List<VaultCredentialRecord>,
    ): List<AutofillMatch> {
        if (!form.hasCredentialFields || records.isEmpty()) return emptyList()
        if (form.packageName.equals(SELF_PACKAGE, ignoreCase = true)) return emptyList()

        val targetWebHost = form.webDomain?.let(::normalizeHost)?.takeIf { it.isNotEmpty() }
        val targetPackage = form.packageName.trim().lowercase(Locale.ROOT)
        val isBrowser = isBrowserPackage(targetPackage)

        if (isBrowser && targetWebHost == null) {
            return emptyList()
        }

        val targetRegistrable = targetWebHost?.let(::registrableDomain).orEmpty()
        val reversedPackageHosts = if (!isBrowser && targetPackage.isNotEmpty()) {
            deriveCandidateHostsFromPackage(targetPackage)
        } else {
            emptySet()
        }
        val meaningfulPackageTokens = if (!isBrowser && targetPackage.isNotEmpty()) {
            extractPackageTokens(targetPackage)
        } else {
            emptySet()
        }

        val matches = mutableListOf<AutofillMatch>()
        for (record in records) {
            if (record.password.isEmpty()) continue
            val recordAppPkg = extractAndroidAppPackage(record.website)
            val recordHost = normalizeHost(record.website)
            val recordRegistrable = registrableDomain(recordHost)

            var bestScore = 0
            var matchedTarget = ""

            if (targetWebHost != null && recordHost.isNotEmpty() && isWebSchemeAllowed(form.webScheme, record.website)) {
                when {
                    recordHost == targetWebHost -> {
                        bestScore = 100
                        matchedTarget = targetWebHost
                    }
                    targetRegistrable.isNotEmpty() && recordRegistrable == targetRegistrable -> {
                        bestScore = 85
                        matchedTarget = targetRegistrable
                    }
                }
            }

            if (bestScore == 0 && !isBrowser && targetPackage.isNotEmpty()) {
                when {
                    recordAppPkg != null && recordAppPkg == targetPackage -> {
                        bestScore = 95
                        matchedTarget = targetPackage
                    }
                    recordHost.isNotEmpty() && recordHost == targetPackage -> {
                        bestScore = 95
                        matchedTarget = targetPackage
                    }
                    recordRegistrable.isNotEmpty() && recordRegistrable in reversedPackageHosts -> {
                        bestScore = 75
                        matchedTarget = recordRegistrable
                    }
                    else -> {
                        val normalizedLabel = normalizeLabelToken(record.label)
                        if (normalizedLabel.length >= 3 && normalizedLabel in meaningfulPackageTokens) {
                            bestScore = 60
                            matchedTarget = targetPackage
                        }
                    }
                }
            }

            if (bestScore > 0) {
                matches.add(AutofillMatch(record = record, score = bestScore, matchedTarget = matchedTarget))
            }
        }

        return matches.sortedWith(
            compareByDescending<AutofillMatch> { it.score }
                .thenByDescending { it.record.updatedAtMs }
                .thenBy { it.record.label.lowercase(Locale.ROOT) }
                .thenBy { it.record.username.lowercase(Locale.ROOT) },
        )
    }

    internal fun isWebSchemeAllowed(formScheme: String?, recordWebsite: String): Boolean {
        val targetScheme = formScheme?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (targetScheme.isEmpty() || targetScheme == "https") return true
        if (targetScheme == "http") {
            return recordWebsite.trim().lowercase(Locale.ROOT).startsWith("http://")
        }
        return false
    }

    fun mergeSaveContexts(forms: List<ParsedAutofillForm>): ParsedAutofillForm? {
        val latest = forms.lastOrNull() ?: return null
        if (latest.usernameValue.isNotBlank() || forms.size < 2) {
            return latest
        }
        val latestPkg = latest.packageName.trim().lowercase(Locale.ROOT)
        val latestHost = latest.webDomain?.let(::normalizeHost)?.takeIf { it.isNotEmpty() }
        val latestRegistrable = latestHost?.let(::registrableDomain).orEmpty()
        val latestIsBrowser = isBrowserPackage(latestPkg)
        if (latestIsBrowser && latestHost == null) {
            return latest
        }

        for (idx in forms.lastIndex - 1 downTo 0) {
            val earlier = forms[idx]
            val candidateUser = earlier.usernameValue.trim()
            if (candidateUser.isEmpty()) continue
            if (!earlier.packageName.trim().equals(latestPkg, ignoreCase = true)) continue
            if (latestHost != null) {
                val earlierHost = earlier.webDomain?.let(::normalizeHost)?.takeIf { it.isNotEmpty() }
                if (earlierHost == null) continue
                val sameDomain = earlierHost == latestHost ||
                    (latestRegistrable.isNotEmpty() && registrableDomain(earlierHost) == latestRegistrable)
                if (!sameDomain) continue
            }
            return latest.copy(
                usernameNodeId = latest.usernameNodeId ?: earlier.usernameNodeId,
                usernameValue = candidateUser,
            )
        }
        return latest
    }

    fun evaluateSaveRequest(
        deviceSecure: Boolean,
        forms: List<ParsedAutofillForm>,
        loadExisting: () -> List<VaultCredentialRecord>,
        appDisplayName: String? = null,
    ): AutofillSaveOutcome {
        if (!deviceSecure) {
            return AutofillSaveOutcome.Failed("Set a screen lock before saving passwords to Alpha Password Vault.")
        }
        val form = mergeSaveContexts(forms) ?: return AutofillSaveOutcome.Skipped
        if (form.passwordValue.isEmpty()) {
            return AutofillSaveOutcome.Skipped
        }
        val existing = try {
            loadExisting()
        } catch (_: Throwable) {
            return AutofillSaveOutcome.Failed("Could not read Alpha Password Vault.")
        }
        return when (val decision = buildSaveDraft(form, existing, appDisplayName)) {
            AutofillSaveDecision.Skip,
            AutofillSaveDecision.Unchanged,
            -> AutofillSaveOutcome.Skipped
            is AutofillSaveDecision.Upsert -> AutofillSaveOutcome.Upsert(
                draft = decision.draft,
                isUpdate = decision.isUpdate,
            )
        }
    }

    fun buildSaveDraft(
        form: ParsedAutofillForm,
        existingRecords: List<VaultCredentialRecord>,
        appDisplayName: String? = null,
    ): AutofillSaveDecision {
        if (form.packageName.equals(SELF_PACKAGE, ignoreCase = true)) {
            return AutofillSaveDecision.Skip
        }
        val cleanPassword = form.passwordValue
        if (cleanPassword.isEmpty()) {
            return AutofillSaveDecision.Skip
        }
        val targetWebHost = form.webDomain?.let(::normalizeHost)?.takeIf { it.isNotEmpty() }
        val targetPkg = form.packageName.trim().lowercase(Locale.ROOT)
        if (isBrowserPackage(targetPkg) && targetWebHost == null) {
            return AutofillSaveDecision.Skip
        }
        val canonicalWebsite = when {
            targetWebHost != null && form.webScheme?.trim().equals("http", ignoreCase = true) -> "http://$targetWebHost"
            targetWebHost != null -> targetWebHost
            targetPkg.isNotEmpty() -> "$ANDROID_APP_SCHEME$targetPkg"
            else -> return AutofillSaveDecision.Skip
        }
        val cleanUser = form.usernameValue.trim()
        val targetRegistrable = targetWebHost?.let(::registrableDomain).orEmpty()

        val existing = existingRecords.firstOrNull { rec ->
            val sameSite = if (targetWebHost != null) {
                val recHost = normalizeHost(rec.website)
                recHost == targetWebHost ||
                    (targetRegistrable.isNotEmpty() && registrableDomain(recHost) == targetRegistrable)
            } else {
                val recPkg = extractAndroidAppPackage(rec.website)
                recPkg == targetPkg || rec.website.trim().equals(targetPkg, ignoreCase = true)
            }
            if (!sameSite) {
                false
            } else if (cleanUser.isNotEmpty()) {
                rec.username.trim().equals(cleanUser, ignoreCase = true)
            } else {
                rec.username.isBlank()
            }
        }

        if (existing != null) {
            if (existing.password == cleanPassword) {
                return AutofillSaveDecision.Unchanged
            }
            return AutofillSaveDecision.Upsert(
                draft = VaultCredentialDraft(
                    editingId = existing.id,
                    editingRevision = existing.revision,
                    label = existing.label,
                    username = existing.username.ifBlank { cleanUser },
                    password = cleanPassword,
                    website = existing.website.ifBlank { canonicalWebsite },
                    notes = existing.notes,
                ),
                isUpdate = true,
            )
        }

        val resolvedLabel = deriveDisplayLabel(
            webHost = targetWebHost,
            packageName = targetPkg,
            appDisplayName = appDisplayName,
        )
        return AutofillSaveDecision.Upsert(
            draft = VaultCredentialDraft(
                editingId = null,
                label = resolvedLabel,
                username = cleanUser,
                password = cleanPassword,
                website = canonicalWebsite,
            ),
            isUpdate = false,
        )
    }

    internal fun deriveDisplayLabel(
        webHost: String?,
        packageName: String,
        appDisplayName: String?,
    ): String {
        if (!webHost.isNullOrBlank()) {
            val reg = registrableDomain(webHost)
            val base = reg.substringBefore('.').ifBlank { webHost }
            return base.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
            }
        }
        val cleanApp = appDisplayName?.trim().orEmpty()
        if (cleanApp.isNotEmpty()) return cleanApp
        val token = extractPackageTokens(packageName).firstOrNull() ?: packageName.ifBlank { "Saved login" }
        return token.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    private fun isPasswordInputType(inputType: Int): Boolean {
        val typeClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (typeClass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun isEmailInputType(inputType: Int): Boolean {
        val typeClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return typeClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
    }

    private fun isEditableField(node: AutofillNodeSnapshot): Boolean {
        if (node.htmlTag.equals("input", ignoreCase = true)) return true
        if (node.className.contains("EditText", ignoreCase = true) ||
            node.className.contains("AutoCompleteTextView", ignoreCase = true)
        ) {
            return true
        }
        return node.autofillType == View.AUTOFILL_TYPE_TEXT && (node.isFocusable || node.inputType != 0)
    }

    private fun matchesToken(haystack: String, token: String): Boolean {
        if (!haystack.contains(token)) return false
        val idx = haystack.indexOf(token)
        if (idx < 0) return false
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetter()
        val afterIdx = idx + token.length
        val afterOk = afterIdx >= haystack.length || !haystack[afterIdx].isLetter()
        return beforeOk && afterOk
    }

    private fun deriveCandidateHostsFromPackage(packageName: String): Set<String> {
        val segments = packageName.split('.').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        if (segments.size < 2) return emptySet()
        val out = LinkedHashSet<String>()
        out.add("${segments[1]}.${segments[0]}")
        if (segments.size >= 3) {
            out.add("${segments[2]}.${segments[1]}")
            out.add(registrableDomain("${segments[2]}.${segments[1]}.${segments[0]}"))
        }
        return out
    }

    private fun extractPackageTokens(packageName: String): Set<String> =
        packageName
            .split('.')
            .map { normalizeLabelToken(it) }
            .filter { it.length >= 3 && it !in GENERIC_PACKAGE_TOKENS }
            .toSet()

    private fun normalizeLabelToken(raw: String): String =
        raw.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
}
