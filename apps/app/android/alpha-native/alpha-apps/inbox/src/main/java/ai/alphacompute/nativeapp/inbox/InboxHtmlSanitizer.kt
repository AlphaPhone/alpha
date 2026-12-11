package ai.alphacompute.nativeapp.inbox

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale

data class PreparedMailHtml(
    val documentHtml: String,
    val remoteImageCount: Int,
    val inlineDataImageCount: Int,
    val usesLightPaperSurface: Boolean,
)

object InboxHtmlSanitizer {
    const val MAX_HTML_BYTES: Int = 512 * 1024

    private val stripWithContentRegex = Regex(
        """(?is)<(script|noscript|iframe|frame|frameset|object|embed|applet|audio|video|source|form|textarea|select|option|head|title|template|svg|math)\b[^>]*>.*?</\1\s*>""",
    )
    private val stripStandaloneTagsRegex = Regex(
        """(?is)</?(?:script|noscript|iframe|frame|frameset|object|embed|applet|audio|video|source|form|input|button|textarea|select|option|meta|link|base|head|title|template|svg|math|html|body)\b[^>]*>""",
    )
    private val doctypeAndCommentsRegex = Regex("""(?is)<!doctype\b[^>]*>|<!--.*?-->|<\?.*?\?>""")
    private val styleBlockRegex = Regex("""(?is)<style\b[^>]*>(.*?)</style\s*>""")
    private val imgTagRegex = Regex("""(?is)<img\b([^>]*)>""")
    private val anchorOpenTagRegex = Regex("""(?is)<a\b([^>]*)>""")
    private val genericTagRegex = Regex("""(?is)<([a-zA-Z][a-zA-Z0-9:-]*)(\s[^>]*)?(/?)>""")
    private val attrRegex = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*(?:=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
    private val safeDataImageRegex = Regex(
        """^data:image/(?:png|jpeg|jpg|gif|webp);base64,[A-Za-z0-9+/=\s]+$""",
        RegexOption.IGNORE_CASE,
    )
    private val hiddenStyleRegex = Regex("""(?i)\b(?:display\s*:\s*none|visibility\s*:\s*hidden)\b""")
    private val tinyDimStyleRegex = Regex("""(?i)\b(?:width|height)\s*:\s*(?:0|1)(?:\.0+)?\s*(?:px)?(?:\s*;|\s*$)""")
    private val dangerousCssRegex = Regex(
        """(?i)(?:@import\b[^;]*;?|expression\s*\([^)]*\)|url\s*\([^)]*\)|-moz-binding\s*:[^;]*;?|behavior\s*:[^;]*;?|position\s*:\s*fixed\b)""",
    )
    private val lightCanvasHintRegex = Regex(
        """(?i)(?:bgcolor\s*=\s*["']?#?(?:fff|ffffff|f[0-9a-f]{5}|e[89a-f][0-9a-f]{4}|white)\b|background(?:-color)?\s*:\s*(?:#(?:fff|ffffff|f[0-9a-f]{5}|e[89a-f][0-9a-f]{4})\b|white\b|rgb\(\s*2[3-5]\d\s*,\s*2[3-5]\d\s*,\s*2[3-5]\d))""",
    )
    private val darkTextHintRegex = Regex(
        """(?i)(?:color\s*:\s*(?:#(?:000|111|222|333|444|[0-4][0-9a-f]{5})\b|black\b|rgb\(\s*[0-6]?\d\s*,\s*[0-6]?\d\s*,\s*[0-6]?\d))""",
    )
    private val blockedAttributeNames = setOf(
        "src",
        "srcset",
        "srcdoc",
        "href",
        "action",
        "formaction",
        "background",
        "ping",
        "target",
        "autofocus",
        "tabindex",
        "xlink:href",
        "xmlns",
        "http-equiv",
    )

    fun buildDocument(
        rawHtml: String?,
        loadRemoteImages: Boolean,
        darkTheme: Boolean,
    ): PreparedMailHtml? {
        if (rawHtml.isNullOrBlank()) return null
        if (rawHtml.toByteArray(StandardCharsets.UTF_8).size > MAX_HTML_BYTES) return null

        val withoutDangerousBlocks = rawHtml
            .replace(doctypeAndCommentsRegex, "")
            .replace(stripWithContentRegex, "")

        val extractedStyles = StringBuilder()
        val bodySource = styleBlockRegex.replace(withoutDangerousBlocks) { match ->
            val safeCss = sanitizeCss(match.groupValues[1])
            if (safeCss.isNotBlank()) {
                extractedStyles.append(safeCss).append('\n')
            }
            ""
        }.replace(stripStandaloneTagsRegex, "")

        var remoteImageCount = 0
        var inlineDataImageCount = 0

        val withProcessedImages = imgTagRegex.replace(bodySource) { match ->
            val attrs = parseAttributes(match.groupValues[1])
            val rawSrc = attrs["src"]?.let(MailTextUtils::decodeHtmlEntities)?.trim().orEmpty()
            if (rawSrc.isEmpty() || isLikelyTrackingPixel(attrs)) {
                return@replace ""
            }
            val safeAlt = attrs["alt"]?.let(MailTextUtils::decodeHtmlEntities)?.trim().orEmpty()
            when {
                isSafeDataImageUri(rawSrc) -> {
                    inlineDataImageCount += 1
                    buildSafeImgTag(rawSrc, safeAlt, attrs)
                }
                MailRemoteImageParser.isSafeHttpsImageUrl(rawSrc) -> {
                    remoteImageCount += 1
                    if (loadRemoteImages) {
                        buildSafeImgTag(rawSrc, safeAlt, attrs)
                    } else if (safeAlt.isNotEmpty()) {
                        """<span class="alpha-img-placeholder">[Image: ${escapeHtml(safeAlt)}]</span>"""
                    } else {
                        ""
                    }
                }
                else -> ""
            }
        }

        val withSafeAnchors = anchorOpenTagRegex.replace(withProcessedImages) { match ->
            val attrs = parseAttributes(match.groupValues[1])
            val rawHref = attrs["href"]?.let(MailTextUtils::decodeHtmlEntities)?.trim().orEmpty()
            val safeHref = sanitizeLinkHref(rawHref)
            val safeStyle = attrs["style"]?.let(::sanitizeCss).orEmpty()
            val classAttr = attrs["class"]?.takeIf { it.isNotBlank() }
            buildString {
                append("<a")
                if (safeHref != null) {
                    append(""" href="${escapeAttr(safeHref)}" rel="noopener noreferrer"""")
                }
                if (classAttr != null) {
                    append(""" class="${escapeAttr(classAttr)}"""")
                }
                if (safeStyle.isNotBlank()) {
                    append(""" style="${escapeAttr(safeStyle)}"""")
                }
                append('>')
            }
        }

        val sanitizedBody = genericTagRegex.replace(withSafeAnchors) { match ->
            val tag = match.groupValues[1]
            val lowerTag = tag.lowercase(Locale.ROOT)
            if (lowerTag == "img" || lowerTag == "a") {
                return@replace match.value
            }
            val rawAttrs = match.groupValues[2]
            val selfClose = match.groupValues[3]
            if (rawAttrs.isBlank()) {
                return@replace "<$tag$selfClose>"
            }
            val cleanedAttrs = rebuildSafeAttributes(rawAttrs)
            if (cleanedAttrs.isEmpty()) "<$tag$selfClose>" else "<$tag $cleanedAttrs$selfClose>"
        }.trim()

        if (sanitizedBody.isEmpty()) return null

        val usesLightPaper = darkTheme && shouldUseLightPaperCard(rawHtml)
        val csp = buildCsp(loadRemoteImages)
        val baseCss = buildBaseCss(darkTheme = darkTheme, usesLightPaper = usesLightPaper)
        val authorCss = extractedStyles.toString().trim()
        val bodyClass = if (usesLightPaper) "alpha-mail alpha-paper" else "alpha-mail"

        val document = buildString(sanitizedBody.length + 1024) {
            append("<!doctype html><html><head>")
            append("""<meta charset="utf-8">""")
            append("""<meta name="referrer" content="no-referrer">""")
            append("""<meta http-equiv="Content-Security-Policy" content="${escapeAttr(csp)}">""")
            append("""<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=2">""")
            append("""<meta name="color-scheme" content="${if (darkTheme && !usesLightPaper) "dark" else "light"}">""")
            if (authorCss.isNotEmpty()) {
                append("<style>").append(authorCss).append("</style>")
            }
            append("<style>").append(baseCss).append("</style>")
            append("</head><body class=\"").append(bodyClass).append("\">")
            append("<div class=\"alpha-mail-root\">")
            append(sanitizedBody)
            append("</div></body></html>")
        }

        return PreparedMailHtml(
            documentHtml = document,
            remoteImageCount = remoteImageCount,
            inlineDataImageCount = inlineDataImageCount,
            usesLightPaperSurface = usesLightPaper,
        )
    }

    fun buildCsp(loadRemoteImages: Boolean): String {
        val imgSrc = if (loadRemoteImages) "data: https:" else "data:"
        return "default-src 'none'; style-src 'unsafe-inline'; img-src $imgSrc; font-src data:; form-action 'none'; base-uri 'none'; frame-src 'none'; object-src 'none'"
    }

    fun isSafeDataImageUri(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_HTML_BYTES) return false
        return safeDataImageRegex.matches(trimmed)
    }

    fun sanitizeLinkHref(rawHref: String?): String? {
        val trimmed = rawHref?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 4_096) return null
        if (trimmed.any { it.isISOControl() }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        return when (scheme) {
            "https", "http" -> if (!uri.host.isNullOrBlank()) trimmed else null
            "mailto" -> if (!uri.schemeSpecificPart.isNullOrBlank()) trimmed else null
            else -> null
        }
    }

    internal fun shouldUseLightPaperCard(rawHtml: String): Boolean {
        val hasTableLayout = rawHtml.contains("<table", ignoreCase = true)
        val hasLightHint = lightCanvasHintRegex.containsMatchIn(rawHtml)
        val hasDarkTextHint = darkTextHintRegex.containsMatchIn(rawHtml)
        return (hasLightHint && (hasTableLayout || hasDarkTextHint)) ||
            (hasTableLayout && hasDarkTextHint)
    }

    private fun sanitizeCss(rawCss: String): String {
        if (rawCss.isBlank()) return ""
        return rawCss
            .replace(dangerousCssRegex, "")
            .replace("</style", "", ignoreCase = true)
            .trim()
    }

    private fun buildBaseCss(darkTheme: Boolean, usesLightPaper: Boolean): String {
        return if (darkTheme && !usesLightPaper) {
            """
            html,body{margin:0;padding:0;background:transparent!important;color:#F2F2F7;font:15px/1.6 -apple-system,Roboto,sans-serif;overflow-wrap:anywhere;word-break:break-word;-webkit-text-size-adjust:100%}
            .alpha-mail-root{max-width:100%;overflow-x:auto}
            img{max-width:100%!important;height:auto!important;border-radius:8px}
            table{max-width:100%!important;border-collapse:collapse}
            a{color:#8A93FF;text-decoration:underline}
            blockquote{margin:10px 0;padding-left:12px;border-left:2px solid #2C2C32;color:#A1A1AA}
            pre,code{background:#141418;color:#E4E4E7;border-radius:6px;padding:2px 5px;overflow-x:auto;font-family:monospace}
            hr{border:0;border-top:1px solid #26262B;margin:14px 0}
            .alpha-img-placeholder{display:inline-block;padding:2px 8px;margin:2px 0;border-radius:8px;background:#16161B;border:1px solid #2A2A32;color:#A1A1AA;font-size:12px}
            """.trimIndent()
        } else if (usesLightPaper) {
            """
            html,body{margin:0;padding:0;background:transparent!important;color:#111114;font:15px/1.55 -apple-system,Roboto,sans-serif;overflow-wrap:anywhere;word-break:break-word;-webkit-text-size-adjust:100%}
            .alpha-mail-root{background:#F5F5F7;color:#111114;border-radius:14px;padding:14px;max-width:100%;box-sizing:border-box;overflow-x:auto}
            img{max-width:100%!important;height:auto!important}
            table{max-width:100%!important}
            a{color:#1D4ED8;text-decoration:underline}
            .alpha-img-placeholder{display:inline-block;padding:2px 8px;margin:2px 0;border-radius:8px;background:#E8E8ED;color:#52525B;font-size:12px}
            """.trimIndent()
        } else {
            """
            html,body{margin:0;padding:0;background:transparent!important;color:#111114;font:15px/1.6 -apple-system,Roboto,sans-serif;overflow-wrap:anywhere;word-break:break-word;-webkit-text-size-adjust:100%}
            .alpha-mail-root{max-width:100%;overflow-x:auto}
            img{max-width:100%!important;height:auto!important;border-radius:8px}
            table{max-width:100%!important}
            a{color:#0000FF;text-decoration:underline}
            blockquote{margin:10px 0;padding-left:12px;border-left:2px solid #D4D4D8;color:#52525B}
            .alpha-img-placeholder{display:inline-block;padding:2px 8px;margin:2px 0;border-radius:8px;background:#F4F4F5;border:1px solid #E4E4E7;color:#52525B;font-size:12px}
            """.trimIndent()
        }
    }

    private fun buildSafeImgTag(src: String, alt: String, attrs: Map<String, String>): String {
        val safeStyle = attrs["style"]?.let(::sanitizeCss).orEmpty()
        val width = attrs["width"]?.trim()?.takeIf { it.matches(Regex("""^\d{1,4}%?$""")) }
        val height = attrs["height"]?.trim()?.takeIf { it.matches(Regex("""^\d{1,4}%?$""")) }
        return buildString {
            append("""<img src="${escapeAttr(src)}" referrerpolicy="no-referrer"""")
            if (alt.isNotEmpty()) {
                append(""" alt="${escapeAttr(alt)}"""")
            }
            if (width != null) {
                append(""" width="$width"""")
            }
            if (height != null) {
                append(""" height="$height"""")
            }
            if (safeStyle.isNotEmpty()) {
                append(""" style="${escapeAttr(safeStyle)}"""")
            }
            append(" />")
        }
    }

    private fun rebuildSafeAttributes(rawAttrs: String): String {
        val out = mutableListOf<String>()
        for (match in attrRegex.findAll(rawAttrs)) {
            val rawName = match.groupValues[1]
            val lower = rawName.lowercase(Locale.ROOT)
            if (lower.startsWith("on") || lower in blockedAttributeNames) continue
            val value = match.groupValues[2].ifEmpty {
                match.groupValues[3].ifEmpty { match.groupValues[4] }
            }
            if (lower == "style") {
                val safeStyle = sanitizeCss(MailTextUtils.decodeHtmlEntities(value))
                if (safeStyle.isNotEmpty()) {
                    out += """style="${escapeAttr(safeStyle)}""""
                }
            } else if (value.isNotEmpty()) {
                val decoded = MailTextUtils.decodeHtmlEntities(value)
                if (decoded.contains("javascript:", ignoreCase = true) ||
                    decoded.contains("vbscript:", ignoreCase = true)
                ) {
                    continue
                }
                out += """$lower="${escapeAttr(decoded)}""""
            }
        }
        return out.joinToString(" ")
    }

    private fun parseAttributes(rawAttrs: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (match in attrRegex.findAll(rawAttrs)) {
            val key = match.groupValues[1].lowercase(Locale.ROOT)
            val value = match.groupValues[2].ifEmpty {
                match.groupValues[3].ifEmpty { match.groupValues[4] }
            }
            map[key] = value
        }
        return map
    }

    private fun isLikelyTrackingPixel(attrs: Map<String, String>): Boolean {
        val width = parsePixelDimension(attrs["width"])
        val height = parsePixelDimension(attrs["height"])
        if ((width != null && width <= 1) || (height != null && height <= 1)) return true
        val style = attrs["style"].orEmpty()
        return style.isNotEmpty() &&
            (hiddenStyleRegex.containsMatchIn(style) || tinyDimStyleRegex.containsMatchIn(style))
    }

    private fun parsePixelDimension(raw: String?): Int? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.removeSuffix("px")?.trim().orEmpty()
        return cleaned.toIntOrNull()
    }

    private fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun escapeAttr(raw: String): String = escapeHtml(raw)
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
