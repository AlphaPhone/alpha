package ai.alphacompute.nativeapp.browser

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
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

    private val SCHEME_PREFIX = Regex("^([A-Za-z][A-Za-z0-9+.-]*):(.*)$")
    private val HOST_PATTERN = Regex(
        "^(localhost|\\[[0-9a-fA-F:.]+\\]|(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,63}|(?:\\d{1,3}\\.){3}\\d{1,3})(?::\\d{1,5})?(?:[/?#].*)?$",
    )
    private val EMAIL_PATTERN = Regex("^[^\\s/@:?#%]+@[^\\s/@:?#%]+\\.[^\\s/@:?#%]+$")
    private val ALLOWED_EXTERNAL_SCHEMES = setOf("mailto", "tel", "sms", "geo")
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

        val schemeMatch = SCHEME_PREFIX.matchEntire(trimmed)
        if (schemeMatch != null) {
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

        val hasWhitespace = trimmed.any { it.isWhitespace() }
        if (!hasWhitespace && !EMAIL_PATTERN.matches(trimmed) && HOST_PATTERN.matches(trimmed)) {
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
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!parsed.rawUserInfo.isNullOrEmpty()) return null
        val authority = parsed.rawAuthority.orEmpty()
        if (authority.isEmpty() || authority.contains('@')) return null
        val host = parsed.host?.trim().orEmpty()
        if (host.isEmpty()) return null
        if (parsed.port != -1 && (parsed.port < 1 || parsed.port > 65_535)) return null
        return parsed.toASCIIString()
    }

    fun classifyNavigationUrl(rawUrl: String?): WebNavigationPolicy {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return WebNavigationPolicy.BLOCK
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return WebNavigationPolicy.BLOCK
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return WebNavigationPolicy.BLOCK
        return when {
            scheme == "http" || scheme == "https" -> {
                if (sanitizeWebUrl(trimmed) != null) {
                    WebNavigationPolicy.ALLOW_IN_WEBVIEW
                } else {
                    WebNavigationPolicy.BLOCK
                }
            }
            scheme in ALLOWED_EXTERNAL_SCHEMES -> WebNavigationPolicy.EXTERNAL_HANDOFF
            else -> WebNavigationPolicy.BLOCK
        }
    }

    fun isSecureUrl(rawUrl: String?): Boolean {
        val clean = sanitizeWebUrl(rawUrl) ?: return false
        return clean.startsWith("https://", ignoreCase = true)
    }

    fun displayHost(rawUrl: String?): String {
        val clean = sanitizeWebUrl(rawUrl) ?: return ""
        val host = runCatching { URI(clean).host }.getOrNull().orEmpty()
        return host.removePrefix("www.")
    }

    fun buildAskAlphaPrompt(title: String, url: String): String {
        val cleanUrl = sanitizeWebUrl(url) ?: url.trim()
        val cleanTitle = title.trim()
        return if (cleanTitle.isNotEmpty() && cleanTitle != cleanUrl) {
            "Summarize and answer questions about this web page:\nTitle: $cleanTitle\nURL: $cleanUrl"
        } else {
            "Summarize and answer questions about this web page:\nURL: $cleanUrl"
        }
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
