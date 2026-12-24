package ai.alphacompute.nativeapp.browser

import ai.alphacompute.alphaphone.browser.BrowserDesktopSite
import ai.alphacompute.alphaphone.browser.TabNavigation
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.eliza.plugins.browsersurface.BrowserAutofillExtras
import ai.eliza.plugins.browsersurface.BrowserExternalHandoff
import ai.eliza.plugins.browsersurface.BrowserTabHostConfig
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class BrowserSearchEngine(
    val id: String,
    val label: String,
    val queryUrlPrefix: String,
) {
    GOOGLE("google", "Google", "https://www.google.com/search?q="),
    DUCKDUCKGO("ddg", "DuckDuckGo", "https://duckduckgo.com/?q="),
    ;

    fun buildSearchUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
        return "$queryUrlPrefix$encoded"
    }
}

sealed interface OmniboxResolution {
    data class Navigate(val url: String, val isSearch: Boolean) : OmniboxResolution
    data class Rejected(val reason: String) : OmniboxResolution
}

enum class WebNavigationPolicy {
    ALLOW_IN_WEBVIEW,
    EXTERNAL_HANDOFF,
    BLOCK,
}

data class ParsedBrowserIntent(
    val url: String?,
    val query: String?,
    val openInNewTab: Boolean = true,
)

object BrowserUrlEngine {
    const val MAX_INPUT_LENGTH = 8_192
    const val PERSISTENT_PROFILE = "alpha_native_browser_v1"
    const val PRIVATE_PROFILE_PREFIX = "alpha_private_"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
    const val MOBILE_FALLBACK_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"

    val HOST_CONFIG: BrowserTabHostConfig = BrowserTabHostConfig
        .builder(PERSISTENT_PROFILE, PRIVATE_PROFILE_PREFIX, "alpha-native-browser")
        .names("Alpha Browser", "Alpha", "Alpha Browser")
        .hostScheme("alpha")
        .hostScheme("alphaphone")
        .autofillExtras(
            BrowserAutofillExtras(
                "ai.alphacompute.autofill.FIELD_ORIGIN",
                "ai.alphacompute.autofill.TOP_ORIGIN",
            ),
        )
        .allowLoopback(false)
        .appLinks(true)
        .maxTabs(BrowserStore.MAX_POPUP_TABS)
        .logTag("AlphaNativeBrowser")
        .build()

    fun desktopUserAgent(mobileUserAgent: String?): String =
        BrowserDesktopSite.userAgent(sanitizeMobileUserAgent(mobileUserAgent))

    fun httpsUpgrade(url: String?, cleartextPermitted: Boolean): String? =
        TabNavigation.httpsUpgrade(url, cleartextPermitted, false)

    fun httpHost(url: String?): String? =
        TabNavigation.httpHost(url)

    fun intentFallbackUrl(rawUrl: String?): String? =
        BrowserExternalHandoff.fallback(rawUrl)?.let(::sanitizeWebUrl)

    private val SCHEME_PREFIX = Regex("^([A-Za-z][A-Za-z0-9+.-]*):(.*)$")
    private val WEBVIEW_WV_TOKEN_PATTERN = Regex(";\\s*wv(?=\\s*[;)])", RegexOption.IGNORE_CASE)
    private val WEBVIEW_VERSION_TOKEN_PATTERN = Regex("\\bVersion/\\d+(?:\\.\\d+)*\\s+(?=Chrome/)", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_PATTERN = Regex("\\s{2,}")
    private val HOST_PATTERN = Regex(
        "^(localhost|\\[[0-9a-fA-F:.]+\\]|(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,63}|(?:\\d{1,3}\\.){3}\\d{1,3})(?::\\d{1,5})?(?:[/?#].*)?$",
    )
    private val EMAIL_PATTERN = Regex("^[^\\s/@:?#%]+@[^\\s/@:?#%]+\\.[^\\s/@:?#%]+$")
    private val NUMERIC_PATTERN = Regex("^[\\d.:]+$")
    private val USER_INFO_PATTERN = Regex("^[^\\s/?#]+@[^\\s/?#]*(?:[/?#][\\s\\S]*)?$")
    private val WEB_URL_PARTS = Regex("^([Hh][Tt][Tt][Pp][Ss]?://[^/?#]*)([^?#]*)((?:\\?[^#]*)?)((?:#[\\s\\S]*)?)$")
    private val UNESCAPED_URL_CHARACTER = Regex("%(?![0-9A-Fa-f]{2})|[\"<>\\\\^`{|}]")
    private val UNDERSCORE_AUTHORITY = Regex("^((?:[A-Za-z0-9_-]+\\.)*[A-Za-z_][A-Za-z0-9_-]*\\.?)(?::(\\d{1,5}))?$")
    private val ALLOWED_EXTERNAL_SCHEMES = setOf("mailto", "tel", "sms", "geo", "alphaphone", "slack")
    private val ALPHA_APP_LINK_HOSTS = setOf(
        "cloud.alphaphone.dev",
        "cloud-staging.alphaphone.dev",
    )
    private val ALPHA_APP_LINK_CALLBACK_PATHS = setOf(
        "/alphaphone/auth/callback",
        "/alphaphone/connect/return",
        "/alphaphone/billing/return",
    )
    private val BLOCKED_SCHEMES = setOf(
        "file",
        "content",
        "javascript",
        "data",
        "vbscript",
        "blob",
        "about",
        "intent",
        "android-app",
    )
    private val SENSITIVE_HOST_TOKENS = listOf(
        "bank",
        "chase",
        "wellsfargo",
        "bofa",
        "bankofamerica",
        "citibank",
        "capitalone",
        "amex",
        "paypal",
        "venmo",
        "stripe",
        "coinbase",
        "schwab",
        "fidelity",
        "vanguard",
        "1password",
        "bitwarden",
        "lastpass",
        "dashlane",
        "keepass",
        "protonpass",
        "accounts.google",
        "login.microsoftonline",
        "appleid.apple",
        "okta",
        "auth0",
        "duosecurity",
        "authy",
        "passkey",
    )
    private val SENSITIVE_EXACT_DOMAINS = setOf(
        "citi.com",
    )
    private val SENSITIVE_SUBDOMAIN_LABELS = setOf(
        "auth",
        "login",
        "signin",
        "sso",
        "oauth",
        "accounts",
        "account",
        "identity",
        "vault",
        "passwords",
        "password",
        "checkout",
        "pay",
        "billing",
    )
    private val SENSITIVE_PATH_PATTERN = Regex(
        "(?:^|[^a-z0-9])(?:signin|sign-in|login|log-in|logout|log-out|signout|sign-out|oauth|oauth2|sso|authorize|password|passwords|passcode|passkey|2fa|mfa|totp|otp|recovery|reset-password|checkout|payment|payments|billing|vault|credentials)(?:$|[^a-z0-9])",
        RegexOption.IGNORE_CASE,
    )

    fun resolveOmniboxInput(
        rawInput: String,
        searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    ): OmniboxResolution {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return OmniboxResolution.Rejected("Enter a web address or search query.")
        }
        if (trimmed.length > MAX_INPUT_LENGTH) {
            return OmniboxResolution.Rejected("Address is too long.")
        }

        if (USER_INFO_PATTERN.matches(trimmed) && !EMAIL_PATTERN.matches(trimmed)) {
            return OmniboxResolution.Rejected("Address contains disallowed credentials or syntax.")
        }

        val hasWhitespace = trimmed.any { it.isWhitespace() }
        val schemeMatch = SCHEME_PREFIX.matchEntire(trimmed)
        if (schemeMatch != null && (!hasWhitespace || WEB_URL_PARTS.matches(trimmed))) {
            val scheme = schemeMatch.groupValues[1].lowercase(Locale.ROOT)
            val rest = schemeMatch.groupValues[2]
            if (scheme == "http" || scheme == "https") {
                if (!rest.startsWith("//")) {
                    return OmniboxResolution.Rejected("Invalid web address.")
                }
                val validated = sanitizeWebUrl(trimmed)
                    ?: return OmniboxResolution.Rejected("Address contains disallowed credentials or syntax.")
                return OmniboxResolution.Navigate(validated, isSearch = false)
            }
            if (scheme in BLOCKED_SCHEMES) {
                return OmniboxResolution.Rejected("Scheme '$scheme:' is blocked for security.")
            }
            if (rest.startsWith("//")) {
                return OmniboxResolution.Rejected("Only http and https web addresses are supported.")
            }
        }

        if (!hasWhitespace && !NUMERIC_PATTERN.matches(trimmed) && !EMAIL_PATTERN.matches(trimmed) &&
            HOST_PATTERN.matches(trimmed)
        ) {
            val candidate = "https://$trimmed"
            val validated = sanitizeWebUrl(candidate)
            if (validated != null) {
                return OmniboxResolution.Navigate(validated, isSearch = false)
            }
        }

        return OmniboxResolution.Navigate(
            url = searchEngine.buildSearchUrl(trimmed),
            isSearch = true,
        )
    }

    fun sanitizeWebUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_INPUT_LENGTH) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null
        val parsed = parseWebUrl(trimmed) ?: return null
        if (!parsed.rawUserInfo.isNullOrEmpty()) return null
        val authority = parsed.rawAuthority.orEmpty()
        if (authority.isEmpty() || authority.contains('@')) return null
        if (hostOf(parsed).isEmpty()) return null
        val port = portOf(parsed)
        if (port != -1 && (port < 1 || port > 65_535)) return null
        // The WebView and restored tabs both revalidate this encoded address before loading.
        return parsed.toASCIIString().takeIf { it.length <= MAX_INPUT_LENGTH }
    }

    /** The web address with every character Chromium leaves raw but [URI] refuses percent-encoded. */
    private fun parseWebUrl(url: String): URI? {
        val (origin, path, query, fragment) = WEB_URL_PARTS.matchEntire(url)?.destructured ?: return null
        val rest = path.replace("[", "%5B").replace("]", "%5D") + query +
            fragment.take(1) + fragment.drop(1).replace("#", "%23")
        val encoded = UNESCAPED_URL_CHARACTER.replace(rest) { "%%%02X".format(Locale.ROOT, it.value.single().code) }
        return runCatching { URI(origin + encoded) }.getOrNull()
    }

    /** The host of a parsed web address, also when it holds an underscore, for which [URI.host] is null. */
    internal fun hostOf(address: URI): String =
        address.host ?: UNDERSCORE_AUTHORITY.matchEntire(address.rawAuthority.orEmpty())?.groupValues?.get(1).orEmpty()

    /** The explicit port of a parsed web address, or -1. */
    internal fun portOf(address: URI): Int = if (address.host != null) address.port else
        UNDERSCORE_AUTHORITY.matchEntire(address.rawAuthority.orEmpty())?.groupValues?.get(2)?.toIntOrNull() ?: -1

    fun sanitizeMobileUserAgent(rawUserAgent: String?): String {
        val trimmed = rawUserAgent?.trim().orEmpty()
        if (trimmed.isEmpty()) return MOBILE_FALLBACK_USER_AGENT
        val withoutWv = WEBVIEW_WV_TOKEN_PATTERN.replace(trimmed, "")
        val withoutVersion = WEBVIEW_VERSION_TOKEN_PATTERN.replace(withoutWv, "")
        return MULTI_SPACE_PATTERN.replace(withoutVersion, " ").trim().ifEmpty { MOBILE_FALLBACK_USER_AGENT }
    }

    fun isAlphaAppLinkCallback(rawUrl: String?): Boolean {
        val clean = sanitizeWebUrl(rawUrl) ?: return false
        val parsed = runCatching { URI(clean) }.getOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true)) return false
        if (parsed.port != -1 && parsed.port != 443) return false
        val host = parsed.host?.lowercase(Locale.ROOT).orEmpty()
        if (host !in ALPHA_APP_LINK_HOSTS) return false
        val rawPath = parsed.rawPath.orEmpty()
        return rawPath in ALPHA_APP_LINK_CALLBACK_PATHS
    }

    fun targetPackageForExternalHandoff(rawUrl: String?): String? =
        if (isAlphaAppLinkCallback(rawUrl)) AlphaBinderContract.CORE_PACKAGE else null

    // A public asset link must reach Android before WebView follows GitHub's short-lived CDN redirect.
    private val releaseAsset = Regex(
        """https://github\.com/AlphaPhone/alpha/releases/download/""" +
            """(?:app-stable-alphacompute|(?:alpha|suite)-v[1-9][0-9]{0,9}|os-stable|alpha-os-alpha\.[1-9][0-9]{0,24}\.[1-9][0-9]{0,24})/""" +
            """(alpha-[A-Za-z0-9_.-]{1,112}\.(?:apk|zip))"""
    )

    fun releaseDownloadName(url: String): String? =
        releaseAsset.matchEntire(url)?.groupValues?.get(1)?.takeUnless { ".." in it }

    fun classifyNavigationUrl(rawUrl: String?): WebNavigationPolicy {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_INPUT_LENGTH) return WebNavigationPolicy.BLOCK
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return WebNavigationPolicy.BLOCK
        val clean = sanitizeWebUrl(trimmed)
        if (clean != null) {
            return if (isAlphaAppLinkCallback(clean)) WebNavigationPolicy.EXTERNAL_HANDOFF else WebNavigationPolicy.ALLOW_IN_WEBVIEW
        }
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return WebNavigationPolicy.BLOCK
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return WebNavigationPolicy.BLOCK
        return when {
            scheme in ALLOWED_EXTERNAL_SCHEMES -> {
                if (parsed.rawSchemeSpecificPart.isNullOrBlank()) return WebNavigationPolicy.BLOCK
                if ((scheme == "alphaphone" || scheme == "slack") && !parsed.rawUserInfo.isNullOrEmpty()) {
                    return WebNavigationPolicy.BLOCK
                }
                WebNavigationPolicy.EXTERNAL_HANDOFF
            }
            else -> WebNavigationPolicy.BLOCK
        }
    }

    fun isSecureUrl(rawUrl: String?): Boolean {
        val clean = sanitizeWebUrl(rawUrl) ?: return false
        return clean.startsWith("https://", ignoreCase = true)
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    fun sameOrigin(firstUrl: String?, secondUrl: String?): Boolean {
        val first = sanitizeWebUrl(firstUrl) ?: return false
        val second = sanitizeWebUrl(secondUrl) ?: return false
        val a = runCatching { URI(first) }.getOrNull() ?: return false
        val b = runCatching { URI(second) }.getOrNull() ?: return false
        val schemeA = a.scheme?.lowercase(Locale.ROOT) ?: return false
        val schemeB = b.scheme?.lowercase(Locale.ROOT) ?: return false
        if (schemeA != schemeB) return false
        val hostA = hostOf(a).lowercase(Locale.ROOT)
        val hostB = hostOf(b).lowercase(Locale.ROOT)
        if (hostA.isEmpty() || hostA != hostB) return false
        fun effectivePort(uri: URI, scheme: String): Int =
            portOf(uri).takeIf { it != -1 } ?: if (scheme == "https") 443 else 80
        return effectivePort(a, schemeA) == effectivePort(b, schemeB)
    }

    fun isSensitivePageUrl(rawUrl: String?): Boolean {
        val clean = sanitizeWebUrl(rawUrl) ?: return true
        if (isAlphaAppLinkCallback(clean)) return true
        val parsed = runCatching { URI(clean) }.getOrNull() ?: return true
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return true
        if (scheme != "http" && scheme != "https") return true
        val host = hostOf(parsed).lowercase(Locale.ROOT)
        if (host.isEmpty()) return true
        if (SENSITIVE_EXACT_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }) return true
        if (SENSITIVE_HOST_TOKENS.any { token -> host.contains(token) }) return true
        val labels = host.split('.')
        if (labels.size >= 3 && labels.dropLast(2).any { it in SENSITIVE_SUBDOMAIN_LABELS }) {
            return true
        }
        val pathAndQuery = buildString {
            append(parsed.path.orEmpty())
            if (!parsed.query.isNullOrEmpty()) {
                append('?')
                append(parsed.query)
            }
        }
        return SENSITIVE_PATH_PATTERN.containsMatchIn(pathAndQuery)
    }

    fun isEligibleForPageTextExtraction(rawUrl: String?): Boolean {
        val clean = sanitizeWebUrl(rawUrl) ?: return false
        return clean.startsWith("https://", ignoreCase = true) && !isSensitivePageUrl(clean) &&
            AlphaContextContract.publishableHttpUrl(clean) != null
    }

    fun displayHost(rawUrl: String?): String {
        val clean = sanitizeWebUrl(rawUrl) ?: return ""
        val host = runCatching { hostOf(URI(clean)) }.getOrDefault("")
        return host.removePrefix("www.")
    }

    fun publishableTitle(title: String, url: String): String? {
        if (title.length > AlphaContextContract.MAX_BROWSER_PAGE_TEXT_CHARS) return null
        val safe = BrowserPageTextSanitizer.sanitize(title)
        if (safe.sensitiveWithheld) return null
        if ('?' in url || '#' in url) return ""
        return AlphaContextContract.sanitizeSummary(safe.text, AlphaContextContract.MAX_BROWSER_PAGE_TITLE_CHARS)
    }
}

object BrowserIntentParser {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_WEB_SEARCH = "android.intent.action.WEB_SEARCH"
    const val EXTRA_QUERY = "query"

    fun parse(
        action: String?,
        dataUri: String?,
        searchQueryExtra: String?,
    ): ParsedBrowserIntent? {
        if (action == ACTION_VIEW) {
            val safe = BrowserUrlEngine.sanitizeWebUrl(dataUri) ?: return null
            return ParsedBrowserIntent(url = safe, query = null, openInNewTab = true)
        }
        if (action == ACTION_WEB_SEARCH) {
            val query = searchQueryExtra?.trim().orEmpty()
            if (query.isEmpty()) return null
            val resolved = BrowserUrlEngine.resolveOmniboxInput(query)
            return when (resolved) {
                is OmniboxResolution.Navigate -> ParsedBrowserIntent(
                    url = resolved.url,
                    query = if (resolved.isSearch) query else null,
                    openInNewTab = true,
                )
                is OmniboxResolution.Rejected -> null
            }
        }
        return null
    }
}
