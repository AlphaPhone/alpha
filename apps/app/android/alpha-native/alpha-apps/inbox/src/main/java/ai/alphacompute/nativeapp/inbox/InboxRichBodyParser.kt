package ai.alphacompute.nativeapp.inbox

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale

sealed interface MailImageSource {
    data class DataUri(
        val mimeType: String,
        val base64Payload: String,
    ) : MailImageSource

    data class RemoteHttps(
        val url: String,
    ) : MailImageSource
}

data class MailInlineSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val code: Boolean = false,
    val linkUrl: String? = null,
)

sealed interface MailRichBlock {
    data class Heading(val level: Int, val spans: List<MailInlineSpan>) : MailRichBlock
    data class Paragraph(val spans: List<MailInlineSpan>) : MailRichBlock
    data class Bullet(val spans: List<MailInlineSpan>) : MailRichBlock
    data class Quote(val spans: List<MailInlineSpan>) : MailRichBlock
    data class InlineImage(val source: MailImageSource, val altText: String = "") : MailRichBlock
    data object Divider : MailRichBlock
}

data class ParsedRichEmail(
    val blocks: List<MailRichBlock>,
    val remoteImageCount: Int,
    val inlineDataImageCount: Int,
)

object InboxRichBodyParser {
    const val MAX_HTML_BYTES: Int = 512 * 1024
    const val MAX_INLINE_REMOTE_IMAGES: Int = 16
    const val MAX_INLINE_DATA_IMAGES: Int = 8

    private val stripBlockedContainersRegex = Regex(
        """(?is)<(script|style|noscript|iframe|frame|frameset|object|embed|applet|audio|video|source|form|textarea|select|option|head|title|template|svg|math)\b[^>]*>.*?</\1\s*>""",
    )
    private val doctypeAndCommentsRegex = Regex("""(?is)<!doctype\b[^>]*>|<!--.*?-->|<\?.*?\?>""")
    private val tokenRegex = Regex("""(?is)<(/?)([a-zA-Z][a-zA-Z0-9:-]*)([^>]*?)(/?)>|([^<]+)""")
    private val attrRegex = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*(?:=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
    private val dataImageUriRegex = Regex(
        """^data:(image/(?:png|jpeg|jpg|gif|webp));base64,([A-Za-z0-9+/=\s]+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val hiddenStyleRegex = Regex("""(?i)\b(?:display\s*:\s*none|visibility\s*:\s*hidden)\b""")
    private val tinyDimStyleRegex = Regex("""(?i)(?:^|;)\s*(?:width|height)\s*:\s*(?:0|1)(?:\.0+)?\s*(?:px)?(?:\s*;|\s*$)""")
    private val linkTextHostRegex = Regex("""(?i)(?:[a-z][a-z0-9+.-]*://)?(?:[^\s/@]+@)?((?:[a-z0-9-]+\.)+[a-z]{2,})\b""")
    private val multiSpaceRegex = Regex("""[ \t\r\f]+""")

    private enum class BlockKind {
        PARAGRAPH,
        HEADING_1,
        HEADING_2,
        HEADING_3,
        BULLET,
        QUOTE,
    }

    fun parse(rawHtml: String?): ParsedRichEmail? {
        if (rawHtml.isNullOrBlank()) return null
        if (rawHtml.toByteArray(StandardCharsets.UTF_8).size > MAX_HTML_BYTES) return null

        val cleaned = rawHtml
            .replace(doctypeAndCommentsRegex, "")
            .replace(stripBlockedContainersRegex, "")

        val blocks = mutableListOf<MailRichBlock>()
        val pendingSpans = mutableListOf<MailInlineSpan>()
        var currentKind = BlockKind.PARAGRAPH
        var boldDepth = 0
        var italicDepth = 0
        var underlineDepth = 0
        var codeDepth = 0
        var quoteDepth = 0
        val linkStack = ArrayDeque<String?>()
        var remoteImageCount = 0
        var inlineDataImageCount = 0
        val seenRemoteImageUrls = LinkedHashSet<String>()

        fun flushCurrentBlock(resetToDefault: Boolean = true) {
            val normalized = normalizeSpans(pendingSpans)
            pendingSpans.clear()
            if (normalized.isNotEmpty()) {
                val effectiveKind = if (currentKind == BlockKind.PARAGRAPH && quoteDepth > 0) {
                    BlockKind.QUOTE
                } else {
                    currentKind
                }
                blocks += when (effectiveKind) {
                    BlockKind.HEADING_1 -> MailRichBlock.Heading(1, normalized)
                    BlockKind.HEADING_2 -> MailRichBlock.Heading(2, normalized)
                    BlockKind.HEADING_3 -> MailRichBlock.Heading(3, normalized)
                    BlockKind.BULLET -> MailRichBlock.Bullet(normalized)
                    BlockKind.QUOTE -> MailRichBlock.Quote(normalized)
                    BlockKind.PARAGRAPH -> MailRichBlock.Paragraph(normalized)
                }
            }
            if (resetToDefault) {
                currentKind = if (quoteDepth > 0) BlockKind.QUOTE else BlockKind.PARAGRAPH
            }
        }

        fun activeLink(): String? = linkStack.lastOrNull { !it.isNullOrBlank() }

        for (match in tokenRegex.findAll(cleaned)) {
            val rawText = match.groupValues[5]
            if (rawText.isNotEmpty()) {
                val decoded = MailTextUtils.decodeHtmlEntities(rawText)
                val normalizedText = if (codeDepth > 0) {
                    decoded.replace("\r\n", "\n").replace('\r', '\n')
                } else {
                    multiSpaceRegex.replace(decoded.replace('\n', ' '), " ")
                }
                if (normalizedText.isNotEmpty()) {
                    pendingSpans += MailInlineSpan(
                        text = normalizedText,
                        bold = boldDepth > 0,
                        italic = italicDepth > 0,
                        underline = underlineDepth > 0,
                        code = codeDepth > 0,
                        linkUrl = activeLink(),
                    )
                }
                continue
            }

            val isClosing = match.groupValues[1] == "/"
            val tag = match.groupValues[2].lowercase(Locale.ROOT)
            val rawAttrs = match.groupValues[3]

            when (tag) {
                "br" -> {
                    if (!isClosing) {
                        pendingSpans += MailInlineSpan(text = "\n")
                    }
                }
                "hr" -> {
                    if (!isClosing) {
                        flushCurrentBlock()
                        if (blocks.isNotEmpty() && blocks.last() !is MailRichBlock.Divider) {
                            blocks += MailRichBlock.Divider
                        }
                    }
                }
                "b", "strong" -> {
                    boldDepth = if (isClosing) (boldDepth - 1).coerceAtLeast(0) else boldDepth + 1
                }
                "i", "em" -> {
                    italicDepth = if (isClosing) (italicDepth - 1).coerceAtLeast(0) else italicDepth + 1
                }
                "u" -> {
                    underlineDepth = if (isClosing) (underlineDepth - 1).coerceAtLeast(0) else underlineDepth + 1
                }
                "code", "pre" -> {
                    if (tag == "pre") flushCurrentBlock()
                    codeDepth = if (isClosing) (codeDepth - 1).coerceAtLeast(0) else codeDepth + 1
                }
                "a" -> {
                    if (isClosing) {
                        if (linkStack.isNotEmpty()) linkStack.removeLast()
                    } else {
                        val attrs = parseAttributes(rawAttrs)
                        val href = attrs["href"]?.let(MailTextUtils::decodeHtmlEntities)
                        linkStack.addLast(sanitizeLinkHref(href))
                    }
                }
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    flushCurrentBlock()
                    if (!isClosing) {
                        currentKind = when (tag) {
                            "h1" -> BlockKind.HEADING_1
                            "h2" -> BlockKind.HEADING_2
                            else -> BlockKind.HEADING_3
                        }
                    }
                }
                "li" -> {
                    flushCurrentBlock()
                    if (!isClosing) {
                        currentKind = BlockKind.BULLET
                    }
                }
                "blockquote" -> {
                    flushCurrentBlock()
                    quoteDepth = if (isClosing) (quoteDepth - 1).coerceAtLeast(0) else quoteDepth + 1
                    currentKind = if (quoteDepth > 0) BlockKind.QUOTE else BlockKind.PARAGRAPH
                }
                "p", "div", "tr", "td", "th", "section", "article", "header", "footer", "ul", "ol", "table" -> {
                    flushCurrentBlock()
                }
                "img" -> {
                    if (isClosing) continue
                    val attrs = parseAttributes(rawAttrs)
                    val rawSrc = attrs["src"]?.let(MailTextUtils::decodeHtmlEntities)?.trim().orEmpty()
                    if (rawSrc.isEmpty() || isLikelyTrackingPixel(attrs)) continue
                    val alt = attrs["alt"]?.let(MailTextUtils::decodeHtmlEntities)?.trim().orEmpty()
                    val dataSource = parseSafeDataImageUri(rawSrc)
                    if (dataSource != null) {
                        if (inlineDataImageCount < MAX_INLINE_DATA_IMAGES) {
                            flushCurrentBlock(resetToDefault = false)
                            inlineDataImageCount += 1
                            blocks += MailRichBlock.InlineImage(source = dataSource, altText = alt)
                        }
                    } else if (MailRemoteImageParser.isSafeHttpsImageUrl(rawSrc)) {
                        if (remoteImageCount < MAX_INLINE_REMOTE_IMAGES && seenRemoteImageUrls.add(rawSrc)) {
                            flushCurrentBlock(resetToDefault = false)
                            remoteImageCount += 1
                            blocks += MailRichBlock.InlineImage(
                                source = MailImageSource.RemoteHttps(rawSrc),
                                altText = alt,
                            )
                        }
                    }
                }
            }
        }

        flushCurrentBlock()
        while (blocks.isNotEmpty() && blocks.last() is MailRichBlock.Divider) {
            blocks.removeAt(blocks.lastIndex)
        }
        if (blocks.isEmpty()) return null

        return ParsedRichEmail(
            blocks = blocks,
            remoteImageCount = remoteImageCount,
            inlineDataImageCount = inlineDataImageCount,
        )
    }

    fun parseSafeDataImageUri(raw: String?): MailImageSource.DataUri? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_HTML_BYTES) return null
        val match = dataImageUriRegex.matchEntire(trimmed) ?: return null
        val mime = match.groupValues[1].lowercase(Locale.ROOT)
        val payload = match.groupValues[2].replace(Regex("""\s+"""), "")
        if (payload.isEmpty()) return null
        return MailImageSource.DataUri(mimeType = mime, base64Payload = payload)
    }

    fun sanitizeLinkHref(rawHref: String?): String? {
        val trimmed = rawHref?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 4_096) return null
        if (trimmed.any { it.isISOControl() }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val secure = "https".equals(uri.scheme, ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null
        return if (secure) trimmed else null
    }

    fun linkTextNamesOtherDestination(linkText: String, href: String): Boolean {
        val hrefHost = runCatching { URI(href).host }.getOrNull() ?: return false
        val named = linkTextHostRegex.find(linkText)?.groupValues?.get(1) ?: return false
        return comparableHost(named) != comparableHost(hrefHost)
    }

    private fun comparableHost(host: String): String = host.lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")

    private fun normalizeSpans(raw: List<MailInlineSpan>): List<MailInlineSpan> {
        if (raw.isEmpty()) return emptyList()
        val merged = mutableListOf<MailInlineSpan>()
        for (span in raw) {
            if (span.text.isEmpty()) continue
            val prev = merged.lastOrNull()
            if (prev != null &&
                prev.bold == span.bold &&
                prev.italic == span.italic &&
                prev.underline == span.underline &&
                prev.code == span.code &&
                prev.linkUrl == span.linkUrl
            ) {
                val joined = if (prev.text.endsWith(" ") && span.text.startsWith(" ")) {
                    prev.text + span.text.drop(1)
                } else {
                    prev.text + span.text
                }
                merged[merged.lastIndex] = prev.copy(text = joined)
            } else {
                val adjusted = if (prev != null && prev.text.endsWith(" ") && span.text.startsWith(" ")) {
                    span.copy(text = span.text.drop(1))
                } else {
                    span
                }
                if (adjusted.text.isNotEmpty()) {
                    merged += adjusted
                }
            }
        }
        while (merged.isNotEmpty()) {
            val first = merged.first()
            val trimmed = first.text.trimStart()
            if (trimmed.isEmpty()) {
                merged.removeAt(0)
            } else {
                merged[0] = first.copy(text = trimmed)
                break
            }
        }
        while (merged.isNotEmpty()) {
            val last = merged.last()
            val trimmed = last.text.trimEnd()
            if (trimmed.isEmpty()) {
                merged.removeAt(merged.lastIndex)
            } else {
                merged[merged.lastIndex] = last.copy(text = trimmed)
                break
            }
        }
        return merged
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
}
