package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.ipc.PlacePresentation
import ai.alphacompute.nativeapp.common.ipc.ReplyChoice
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class AssistantCardSpec(
    val tagName: String,
    val kind: String,
    val title: String,
    val lines: List<String>,
    val attribution: String = "",
    val actionLabel: String = "",
    val mapsQuery: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val isNavigation: Boolean = false,
    val webUri: String = "",
) {
    val isMapsCard: Boolean
        get() = tagName.equals("MAPSCARD", ignoreCase = true)
}

data class ParsedAssistantReply(
    val displayMarkdown: String,
    val plainText: String,
    val spokenText: String,
    val cards: List<AssistantCardSpec>,
    val choices: List<ReplyChoice> = emptyList(),
)

object AssistantRichTextParser {
    const val NATIVE_MAPS_PACKAGE: String = "ai.alphacompute.native.maps"

    private val FENCE_LINE = Regex("^[ \\t]{0,3}(`{3,}(?=[^`]*$)|~{3,}).*$")
    private val TURN_TAG = Regex("(?:\\[(?:answer|promise)\\](?!\\()|<(?:answer|promise)>)[ \\t]*")
    private val TURN_TAGS_AT_LINE_END = Regex("[ \\t]*(?:$TURN_TAG)+$")
    private val STREAMING_TURN_TAG_TAIL = Regex("(?:[\\[<](?:a(?:n(?:s(?:w(?:e(?:r)?)?)?)?)?|p(?:r(?:o(?:m(?:i(?:s(?:e)?)?)?)?)?)?)?|\\[(?:answer|promise)\\])$")
    private val INLINE_CODE_SPLIT = Regex("(`+[^`]*`+|`.*$)")
    private val TOOL_CALL_BLOCK = Regex("(?is)<tool_call>.*?</tool_call>|<function=[^>]*>.*?</function>(?:\\s*</tool_call>)?")
    private val STRAY_TOOL_CLOSE = Regex("(?im)^[ \\t]*(?:</function>|</tool_call>)[ \\t]*$")
    private val TOOL_CALL_OPEN = Regex("(?i)<tool_call>|<function=")
    private val PARTIAL_TOOL_TAIL = Regex("(?i)<(?:t(?:o(?:o(?:l(?:_(?:c(?:a(?:l(?:l)?)?)?)?)?)?)?)?|f(?:u(?:n(?:c(?:t(?:i(?:o(?:n)?)?)?)?)?)?)?)?$")
    private val FORM_BLOCK = Regex("(?is)\\[\\s*FORM\\s*\\].*?\\[\\s*/\\s*FORM\\s*\\]")
    private val FORM_OPEN = Regex("(?i)\\[\\s*FORM\\s*\\]")
    private val CHOICE_OPEN = Regex("(?i)\\[\\s*CHOICE(?::[^\\]\\n]*)?\\s*\\]")
    private val CARD_OPEN = Regex("\\[\\s*([A-Za-z][A-Za-z0-9_]*CARD)\\s*\\]")
    private val PARTIAL_CARD_TAIL = Regex("\\[\\s*[A-Za-z0-9_:\\-= ]{0,48}$")
    private val HEADING_LINE = Regex("^ {0,3}#{1,6}(?:[ \\t]+(.*?))?(?:[ \\t]+#+)?[ \\t]*$")
    private val UNORDERED_LIST_LINE = Regex("^ {0,3}[-*+][ \\t]+(.*)$")
    private val ORDERED_LIST_LINE = Regex("^ {0,3}(\\d{1,9})[.)][ \\t]+(.*)$")
    private val QUOTE_LINE = Regex("^ {0,3}>[ \\t]?(.*)$")
    private val RULE_LINE = Regex("^ {0,3}([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$")
    private val INLINE_LINK = Regex("^\\[([^\\]\\n]+)\\]\\(([^\\s()]+(?:\\([^\\s()]*\\)[^\\s()]*)*)\\)")
    private val BARE_HTTPS_LINK = Regex("^https://[^\\s<>()\\[\\]]+(?:\\([^\\s<>()]*\\)[^\\s<>()\\[\\]]*)*")
    private const val MAX_INLINE_DEPTH = 8

    fun parse(rawText: String?, streaming: Boolean = false): ParsedAssistantReply {
        if (rawText.isNullOrEmpty()) {
            return ParsedAssistantReply("", "", "", emptyList(), emptyList())
        }
        val cards = mutableListOf<AssistantCardSpec>()
        val placeResults = mutableSetOf<Map<String, Any?>>()
        val choices = mutableListOf<ReplyChoice>()
        val proseOut = StringBuilder(rawText.length)
        val rawLines = rawText.split("\n")
        val outsideChunk = StringBuilder()
        var openFenceMarker: String? = null

        for (i in rawLines.indices) {
            val line = rawLines[i].removeSuffix("\r")
            val fence = extractFenceMarker(line)
            if (openFenceMarker == null) {
                if (fence != null) {
                    if (outsideChunk.isNotEmpty()) {
                        appendProcessedProse(outsideChunk.toString(), streaming && i == rawLines.lastIndex, proseOut, cards, choices, placeResults)
                        outsideChunk.clear()
                    }
                    openFenceMarker = fence
                    if (proseOut.isNotEmpty() && proseOut.last() != '\n') {
                        proseOut.append('\n')
                    }
                    proseOut.append(line).append('\n')
                } else {
                    if (outsideChunk.isNotEmpty()) outsideChunk.append('\n')
                    outsideChunk.append(line)
                }
            } else {
                proseOut.append(line)
                if (i < rawLines.lastIndex) proseOut.append('\n')
                if (closesFence(line, openFenceMarker)) {
                    openFenceMarker = null
                }
            }
        }

        if (outsideChunk.isNotEmpty()) {
            appendProcessedProse(outsideChunk.toString(), streaming, proseOut, cards, choices, placeResults)
        }

        val displayMarkdown = normalizeBlankLines(proseOut.toString())
        val plainText = stripMarkdownToPlainText(displayMarkdown, spoken = false)
        var spokenText = stripMarkdownToPlainText(displayMarkdown, spoken = true)
        if (spokenText.isEmpty() && cards.isNotEmpty()) {
            spokenText = buildCardsSpokenFallback(cards)
        }
        return ParsedAssistantReply(
            displayMarkdown = displayMarkdown,
            plainText = plainText,
            spokenText = spokenText,
            cards = cards.toList(),
            choices = if (streaming) emptyList() else ReplyChoice.offered(choices),
        )
    }

    fun toPlainText(rawText: String?): String = parse(rawText, streaming = false).plainText

    fun toSpokenText(rawText: String?): String = parse(rawText, streaming = false).spokenText

    fun buildMapsUriString(card: AssistantCardSpec): String {
        val query = card.mapsQuery.trim()
        if (card.isNavigation && query.isNotEmpty()) {
            return "google.navigation:q=${urlEncode(query)}"
        }
        if (card.latitude != null && card.longitude != null) {
            val coords = String.format(Locale.US, "%.6f,%.6f", card.latitude, card.longitude)
            if (card.kind == "places" && query.isNotEmpty()) return "geo:$coords?q=${urlEncode(query)}"
            val label = query.ifEmpty { card.title.trim() }
            return if (label.isNotEmpty()) {
                "geo:$coords?q=${urlEncode("$coords($label)")}"
            } else {
                "geo:$coords"
            }
        }
        if (query.isNotEmpty()) {
            return "geo:0,0?q=${urlEncode(query)}"
        }
        val title = card.title.trim()
        if (title.isNotEmpty() && !title.equals("Location needed", ignoreCase = true)) {
            return "geo:0,0?q=${urlEncode(title)}"
        }
        return "geo:0,0"
    }

    fun launchCardAction(context: Context, card: AssistantCardSpec) {
        if (card.isMapsCard || card.mapsQuery.isNotBlank() || (card.latitude != null && card.longitude != null)) {
            val uri = buildMapsUriString(card).toUri()
            val targeted = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(NATIVE_MAPS_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val openedTargeted = runCatching {
                context.startActivity(targeted)
                true
            }.getOrDefault(false)
            if (!openedTargeted) {
                val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(fallback) }
            }
            return
        }
        val uriText = card.webUri.trim()
        if (uriText.startsWith("https://", ignoreCase = true)) {
            val webIntent = Intent(Intent.ACTION_VIEW, uriText.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(webIntent) }
        }
    }

    fun buildMarkdownAnnotatedString(
        markdown: String,
        codeBgColor: Color,
        codeTextColor: Color,
        mutedTextColor: Color,
        linkColor: Color,
    ): AnnotatedString {
        if (markdown.isEmpty()) return AnnotatedString("")
        return buildAnnotatedString {
            val lines = markdown.split("\n")
            var i = 0
            var needNewline = false

            while (i < lines.size) {
                val line = lines[i]
                if (line.trim().isEmpty()) {
                    if (length > 0 && !endsWithDoubleNewline(this)) {
                        append('\n')
                        needNewline = true
                    }
                    i++
                    continue
                }
                val fence = extractFenceMarker(line)
                if (fence != null) {
                    i++
                    val codeBuf = StringBuilder()
                    while (i < lines.size && !closesFence(lines[i], fence)) {
                        if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                        codeBuf.append(lines[i])
                        i++
                    }
                    if (i < lines.size) i++
                    if (needNewline && length > 0) append('\n')
                    val start = length
                    append(codeBuf.toString())
                    val end = length
                    if (end > start) {
                        addStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.5.sp,
                                color = codeTextColor,
                                background = codeBgColor,
                            ),
                            start,
                            end,
                        )
                    }
                    needNewline = true
                    continue
                }
                if (RULE_LINE.matches(line)) {
                    if (length > 0 && !endsWithDoubleNewline(this)) {
                        append('\n')
                        needNewline = true
                    }
                    i++
                    continue
                }
                if (needNewline && length > 0) append('\n')

                val heading = HEADING_LINE.matchEntire(line)
                if (heading != null) {
                    val content = heading.groupValues.getOrNull(1)?.trim().orEmpty()
                    val start = length
                    appendInlineMarkdown(content, codeBgColor, codeTextColor, linkColor, 0)
                    val end = length
                    if (end > start) {
                        addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp), start, end)
                    }
                    needNewline = true
                    i++
                    continue
                }

                val quote = QUOTE_LINE.matchEntire(line)
                if (quote != null) {
                    val content = quote.groupValues.getOrNull(1)?.trim().orEmpty()
                    val start = length
                    append("  ")
                    appendInlineMarkdown(content, codeBgColor, codeTextColor, linkColor, 0)
                    val end = length
                    if (end > start) {
                        addStyle(SpanStyle(color = mutedTextColor, fontStyle = FontStyle.Italic), start, end)
                    }
                    needNewline = true
                    i++
                    continue
                }

                val bullet = UNORDERED_LIST_LINE.matchEntire(line)
                if (bullet != null) {
                    val content = bullet.groupValues.getOrNull(1)?.trim().orEmpty()
                    append("\u2022 ")
                    appendInlineMarkdown(content, codeBgColor, codeTextColor, linkColor, 0)
                    needNewline = true
                    i++
                    continue
                }

                val ordered = ORDERED_LIST_LINE.matchEntire(line)
                if (ordered != null) {
                    val number = ordered.groupValues.getOrNull(1).orEmpty().ifEmpty { "1" }
                    val content = ordered.groupValues.getOrNull(2)?.trim().orEmpty()
                    append("$number. ")
                    appendInlineMarkdown(content, codeBgColor, codeTextColor, linkColor, 0)
                    needNewline = true
                    i++
                    continue
                }

                appendInlineMarkdown(line, codeBgColor, codeTextColor, linkColor, 0)
                needNewline = true
                i++
            }
        }
    }

    private fun AnnotatedString.Builder.appendInlineMarkdown(
        text: String,
        codeBgColor: Color,
        codeTextColor: Color,
        linkColor: Color,
        depth: Int,
    ) {
        if (text.isEmpty()) return
        if (depth >= MAX_INLINE_DEPTH) {
            append(text)
            return
        }
        val len = text.length
        var i = 0
        while (i < len) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < len && isEscapableAscii(text[i + 1])) {
                append(text[i + 1])
                i += 2
                continue
            }
            if (ch == '`') {
                val tickCount = countRun(text, i, '`')
                val delim = text.substring(i, i + tickCount)
                val close = text.indexOf(delim, i + tickCount)
                if (close > i + tickCount) {
                    var inner = text.substring(i + tickCount, close)
                    if (inner.length >= 2 && inner.startsWith(" ") && inner.endsWith(" ") && inner.trim().isNotEmpty()) {
                        inner = inner.substring(1, inner.length - 1)
                    }
                    val start = length
                    append(inner)
                    val end = length
                    if (end > start) {
                        addStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 14.sp,
                                color = codeTextColor,
                                background = codeBgColor,
                            ),
                            start,
                            end,
                        )
                    }
                    i = close + tickCount
                    continue
                }
            }
            if (ch == '[') {
                val link = INLINE_LINK.find(text.substring(i))
                if (link != null) {
                    val label = link.groupValues[1]
                    val href = link.groupValues[2]
                    val start = length
                    appendInlineMarkdown(label, codeBgColor, codeTextColor, linkColor, depth + 1)
                    val end = length
                    if (end > start && href.startsWith("https://", ignoreCase = true)) {
                        addStyle(
                            SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            start,
                            end,
                        )
                        addLink(LinkAnnotation.Url(href), start, end)
                    }
                    i += link.range.last + 1
                    continue
                }
            }
            if (ch == 'h' && (i == 0 || !text[i - 1].isLetterOrDigit())) {
                val bare = BARE_HTTPS_LINK.find(text.substring(i))
                if (bare != null) {
                    val found = trimTrailingLinkPunctuation(bare.value)
                    if (found.length > "https://".length) {
                        val start = length
                        append(found)
                        val end = length
                        addStyle(
                            SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            start,
                            end,
                        )
                        addLink(LinkAnnotation.Url(found), start, end)
                        i += found.length
                        continue
                    }
                }
            }
            if (ch == '~' && i + 1 < len && text[i + 1] == '~') {
                val close = findClosingDelimiter(text, i + 2, "~~")
                if (close > i + 2) {
                    val start = length
                    appendInlineMarkdown(text.substring(i + 2, close), codeBgColor, codeTextColor, linkColor, depth + 1)
                    val end = length
                    if (end > start) {
                        addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, end)
                    }
                    i = close + 2
                    continue
                }
            }
            if (ch == '*' || ch == '_') {
                val run = countRun(text, i, ch)
                val width = minOf(run, 3)
                val mark = text.substring(i, i + width)
                val before = if (i > 0) text[i - 1] else ' '
                val after = if (i + width < len) text[i + width] else ' '
                val canOpen = run <= 3 && !after.isWhitespace() && (ch == '*' || !before.isLetterOrDigit())
                val close = if (canOpen) findClosingDelimiter(text, i + width, mark) else -1
                if (close > i + width) {
                    val start = length
                    appendInlineMarkdown(text.substring(i + width, close), codeBgColor, codeTextColor, linkColor, depth + 1)
                    val end = length
                    if (end > start) {
                        val style = when (width) {
                            3 -> SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                            2 -> SpanStyle(fontWeight = FontWeight.Bold)
                            else -> SpanStyle(fontStyle = FontStyle.Italic)
                        }
                        addStyle(style, start, end)
                    }
                    i = close + width
                    continue
                }
            }
            append(ch)
            i++
        }
    }

    private fun appendProcessedProse(
        chunk: String,
        streaming: Boolean,
        proseOut: StringBuilder,
        cards: MutableList<AssistantCardSpec>,
        choices: MutableList<ReplyChoice>,
        placeResults: MutableSet<Map<String, Any?>>,
    ) {
        var cleaned = stripTurnTags(chunk, streaming)
        cleaned = stripToolCallsAndMetaBlocks(cleaned, streaming, choices)
        cleaned = extractStructuredCards(cleaned, streaming, cards, placeResults)
        if (cleaned.isNotEmpty()) {
            if (proseOut.isNotEmpty() && proseOut.last() != '\n' && cleaned.first() != '\n') {
                proseOut.append('\n')
            }
            proseOut.append(cleaned)
        }
    }

    private fun stripTurnTags(text: String, streaming: Boolean): String {
        val working = if (streaming) STREAMING_TURN_TAG_TAIL.replace(text, "") else text
        val lines = working.split("\n")
        val out = StringBuilder(working.length)
        for (i in lines.indices) {
            if (i > 0) out.append('\n')
            val line = lines[i]
            var lastEnd = 0
            for (match in INLINE_CODE_SPLIT.findAll(line)) {
                if (match.range.first > lastEnd) {
                    out.append(TURN_TAG.replace(line.substring(lastEnd, match.range.first), ""))
                }
                out.append(match.value)
                lastEnd = match.range.last + 1
            }
            if (lastEnd < line.length) {
                out.append(TURN_TAG.replace(TURN_TAGS_AT_LINE_END.replace(line.substring(lastEnd), ""), ""))
            }
        }
        return out.toString()
    }

    private fun stripToolCallsAndMetaBlocks(
        text: String,
        streaming: Boolean,
        outChoices: MutableList<ReplyChoice>,
    ): String {
        var out = STRAY_TOOL_CLOSE.replace(removeProseBlocks(text, TOOL_CALL_BLOCK), "")
        out = removeProseBlocks(out, FORM_BLOCK)
        out = ReplyChoice.extract(out, outChoices)
        if (streaming) {
            for (open in listOf(TOOL_CALL_OPEN, FORM_OPEN, CHOICE_OPEN)) {
                findInProse(out, open, 0)?.let { out = out.substring(0, it.range.first) }
            }
            out = PARTIAL_TOOL_TAIL.replace(out, "")
        }
        return out
    }

    private fun removeProseBlocks(text: String, block: Regex): String {
        val kept = StringBuilder(text.length)
        var cursor = 0
        while (true) {
            val match = findInProse(text, block, cursor) ?: break
            kept.append(text, cursor, match.range.first)
            cursor = match.range.last + 1
        }
        return kept.append(text, cursor, text.length).toString()
    }

    private fun findInProse(text: String, pattern: Regex, from: Int): MatchResult? {
        var match = pattern.find(text, from)
        while (match != null && isInsideInlineCode(text, match.range.first)) match = pattern.find(text, match.range.first + 1)
        return match
    }

    private fun extractStructuredCards(
        text: String,
        streaming: Boolean,
        outCards: MutableList<AssistantCardSpec>,
        placeResults: MutableSet<Map<String, Any?>>,
    ): String {
        val kept = StringBuilder(text.length)
        var cursor = 0
        while (cursor < text.length) {
            val openMatch = CARD_OPEN.find(text, cursor) ?: break
            val openStart = openMatch.range.first
            val openEnd = openMatch.range.last + 1
            val tagName = openMatch.groupValues[1]
            if (isInsideInlineCode(text, openStart)) {
                kept.append(text, cursor, openEnd)
                cursor = openEnd
                continue
            }
            val closeRegex = Regex("\\[\\s*/\\s*${Regex.escape(tagName)}\\s*\\]", RegexOption.IGNORE_CASE)
            val closeMatch = closeRegex.find(text, openEnd)
            if (closeMatch == null) {
                kept.append(text, cursor, openStart)
                if (streaming) return kept.toString()
                val remainder = text.substring(openEnd).trim()
                val recovered = parseCardPayload(tagName, remainder, placeResults)
                if (recovered != null) {
                    outCards += recovered
                } else if (!remainder.startsWith("{")) {
                    kept.append(remainder)
                }
                return kept.toString()
            }
            kept.append(text, cursor, openStart)
            val payload = text.substring(openEnd, closeMatch.range.first).trim()
            val card = parseCardPayload(tagName, payload, placeResults)
            if (card != null) {
                outCards += card
            } else if (payload.isNotEmpty() && !payload.startsWith("{")) {
                kept.append(payload)
            }
            cursor = closeMatch.range.last + 1
        }
        if (cursor < text.length) {
            var tail = text.substring(cursor)
            if (streaming) {
                val partial = PARTIAL_CARD_TAIL.find(tail)
                if (partial != null && !isInsideInlineCode(tail, partial.range.first)) {
                    tail = tail.substring(0, partial.range.first)
                }
            }
            kept.append(tail)
        }
        return kept.toString()
    }

    private fun isInsideInlineCode(text: String, index: Int): Boolean {
        val lineStart = text.lastIndexOf('\n', index - 1) + 1
        val lineEnd = text.indexOf('\n', index).let { if (it < 0) text.length else it }
        return INLINE_CODE_SPLIT.findAll(text.substring(lineStart, lineEnd)).any { index - lineStart in it.range }
    }

    private fun parseCardPayload(tagName: String, payload: String, placeResults: MutableSet<Map<String, Any?>>): AssistantCardSpec? {
        val trimmed = payload.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = PureJsonParser.parseObject(trimmed) ?: return null
        return if (tagName.equals("MAPSCARD", ignoreCase = true)) {
            val kind = obj.optString("kind").lowercase(Locale.ROOT)
            if ((kind == "place" || kind == "places") && !placeResults.add(obj)) return null
            parseMapsCardObject(obj, kind)
        } else {
            parseGenericCardObject(tagName, obj)
        }
    }

    private fun parseMapsCardObject(obj: Map<String, Any?>, kind: String): AssistantCardSpec {
        val attribution = obj.optString("attribution")
        return when (kind) {
            "place" -> {
                val place = obj.optObject("place") ?: obj
                val name = place.optString("name")
                val address = place.optString("formattedAddress", "address")
                val title = name.ifEmpty { address.ifEmpty { "Place" } }
                val lines = buildList {
                    if (address.isNotEmpty() && !address.equals(title, ignoreCase = true)) add(address)
                }
                AssistantCardSpec(
                    tagName = "MAPSCARD",
                    kind = "place",
                    title = title,
                    lines = lines,
                    attribution = attribution,
                    actionLabel = "Open in Maps",
                    mapsQuery = buildPlaceQuery(name, address),
                    latitude = place.optDouble("latitude", "lat"),
                    longitude = place.optDouble("longitude", "lng", "lon"),
                )
            }
            "places" -> {
                val query = obj.optString("query")
                val near = obj.optObject("near")
                val nearName = near?.optString("name").orEmpty()
                val title = PlacePresentation.searchTitle(query, nearName)
                val lines = obj.optArray("places").asSequence().distinct().mapNotNull { item ->
                    @Suppress("UNCHECKED_CAST")
                    val place = item as? Map<String, Any?> ?: return@mapNotNull null
                    val name = place.optString("name").ifBlank { return@mapNotNull null }
                    val address = PlacePresentation.shortAddress(name, place.optString("formattedAddress", "address"))
                    if (address.isBlank()) name else "$name · $address"
                }.take(5).toList()
                AssistantCardSpec(
                    tagName = "MAPSCARD",
                    kind = "places",
                    title = title,
                    lines = lines,
                    attribution = attribution,
                    actionLabel = "Open in Maps",
                    mapsQuery = query,
                    latitude = near?.optDouble("latitude", "lat")?.takeIf { it in -90.0..90.0 },
                    longitude = near?.optDouble("longitude", "lng", "lon")?.takeIf { it in -180.0..180.0 },
                )
            }
            "route" -> {
                val originName = obj.optObject("origin")?.optString("name").orEmpty()
                val destination = obj.optObject("destination")
                val destName = destination?.optString("name").orEmpty().ifEmpty { obj.optString("destinationName") }
                val destAddr = destination?.optString("formattedAddress", "address").orEmpty()
                val title = if (destName.isNotEmpty()) "Route to $destName" else "Directions"
                val lines = buildList {
                    if (originName.isNotEmpty()) add("From $originName")
                    val summaryParts = listOfNotNull(
                        formatTravelMode(obj.optString("travelMode")).takeIf { it.isNotEmpty() },
                        obj.optDouble("distanceMeters")?.let { formatDistance(it) }?.takeIf { it.isNotEmpty() },
                        obj.optDouble("durationSeconds")?.let { formatDuration(it) }?.takeIf { it.isNotEmpty() },
                    )
                    if (summaryParts.isNotEmpty()) add(summaryParts.joinToString(" \u2022 "))
                    obj.optArray("warnings").take(3).forEach { w ->
                        val s = w?.toString()?.trim().orEmpty()
                        if (s.isNotEmpty()) add(s)
                    }
                }
                AssistantCardSpec(
                    tagName = "MAPSCARD",
                    kind = "route",
                    title = title,
                    lines = lines,
                    attribution = attribution,
                    actionLabel = "Open in Maps",
                    mapsQuery = buildPlaceQuery(destName, destAddr),
                    latitude = destination?.optDouble("latitude", "lat"),
                    longitude = destination?.optDouble("longitude", "lng", "lon"),
                    isNavigation = true,
                )
            }
            "handoff" -> {
                val handoffKind = obj.optString("handoffKind").lowercase(Locale.ROOT)
                val place = obj.optObject("place")
                val placeName = place?.optString("name").orEmpty().ifEmpty { obj.optString("name") }
                val placeAddr = place?.optString("formattedAddress", "address").orEmpty()
                val webUri = obj.optString("webUri", "url")
                val isShare = handoffKind == "share"
                val title = if (isShare) {
                    if (placeName.isNotEmpty()) "Location link for $placeName" else "Location link"
                } else {
                    if (placeName.isNotEmpty()) "Directions to $placeName" else "Directions"
                }
                val lines = buildList {
                    if (placeAddr.isNotEmpty()) add(placeAddr)
                    if (webUri.isNotEmpty()) add(webUri)
                }
                AssistantCardSpec(
                    tagName = "MAPSCARD",
                    kind = "handoff",
                    title = title,
                    lines = lines,
                    attribution = attribution,
                    actionLabel = "Open in Maps",
                    mapsQuery = buildPlaceQuery(placeName, placeAddr),
                    latitude = place?.optDouble("latitude", "lat"),
                    longitude = place?.optDouble("longitude", "lng", "lon"),
                    isNavigation = !isShare,
                    webUri = webUri,
                )
            }
            "locate" -> {
                val intent = obj.optString("intent").lowercase(Locale.ROOT)
                val prompt = obj.optString("prompt")
                val query = obj.optString("query")
                val destination = obj.optObject("destination")
                val destName = destination?.optString("name").orEmpty()
                val destAddr = destination?.optString("formattedAddress", "address").orEmpty()
                val isRoute = intent == "route-origin"
                val title = when {
                    isRoute && destName.isNotEmpty() -> "Directions to $destName"
                    query.isNotEmpty() -> if (isRoute) "Directions to $query" else "\"$query\" near you"
                    else -> "Location needed"
                }
                val lines = if (prompt.isNotEmpty()) listOf(prompt) else emptyList()
                val openQuery = query.ifEmpty { buildPlaceQuery(destName, destAddr) }
                AssistantCardSpec(
                    tagName = "MAPSCARD",
                    kind = "locate",
                    title = title,
                    lines = lines,
                    attribution = attribution,
                    actionLabel = "Open in Maps",
                    mapsQuery = openQuery,
                    isNavigation = isRoute,
                )
            }
            else -> {
                val query = obj.optString("query", "location", "destination")
                val title = obj.optString("title", "name").ifEmpty { query.ifEmpty { "Maps" } }
                val prompt = obj.optString("prompt", "subtitle", "address", "formattedAddress", "summary")
                val lines = if (prompt.isNotEmpty() && !prompt.equals(title, ignoreCase = true)) listOf(prompt) else emptyList()
                AssistantCardSpec(
                    tagName = "MAPSCARD",
                    kind = kind.ifEmpty { "maps" },
                    title = title,
                    lines = lines,
                    attribution = attribution,
                    actionLabel = "Open in Maps",
                    mapsQuery = query,
                    latitude = obj.optDouble("latitude", "lat"),
                    longitude = obj.optDouble("longitude", "lng", "lon"),
                    webUri = obj.optString("webUri", "url"),
                )
            }
        }
    }

    private fun parseGenericCardObject(tagName: String, obj: Map<String, Any?>): AssistantCardSpec {
        val title = obj.optString("title", "name", "heading", "subject", "label")
            .ifEmpty { prettifyCardTag(tagName) }
        val lines = mutableListOf<String>()
        fun addUnique(value: String) {
            if (value.isNotBlank() && !value.equals(title, ignoreCase = true) && value !in lines) {
                lines += value
            }
        }
        addUnique(obj.optString("subtitle"))
        addUnique(obj.optString("prompt"))
        addUnique(obj.optString("summary"))
        addUnique(obj.optString("description"))
        addUnique(obj.optString("address", "formattedAddress", "location"))
        addUnique(obj.optString("message", "body"))
        obj.optArray("lines").take(5).forEach { addUnique(it?.toString()?.trim().orEmpty()) }
        if (lines.isEmpty()) {
            for ((key, value) in obj) {
                if (lines.size >= 4) break
                if (key.equals("kind", ignoreCase = true) || key.equals("title", ignoreCase = true) || key.equals("name", ignoreCase = true)) {
                    continue
                }
                if (value is String || value is Number || value is Boolean) {
                    val text = value.toString().trim()
                    if (text.isNotEmpty()) lines += "${capitalizeWord(key)}: $text"
                }
            }
        }
        return AssistantCardSpec(
            tagName = tagName.uppercase(Locale.ROOT),
            kind = obj.optString("kind"),
            title = title,
            lines = lines,
            attribution = obj.optString("attribution"),
            actionLabel = obj.optString("actionLabel"),
            mapsQuery = obj.optString("query"),
            latitude = obj.optDouble("latitude", "lat"),
            longitude = obj.optDouble("longitude", "lng", "lon"),
            webUri = obj.optString("webUri", "url"),
        )
    }

    private fun stripMarkdownToPlainText(markdown: String, spoken: Boolean): String {
        if (markdown.isEmpty()) return ""
        val lines = markdown.split("\n")
        val out = mutableListOf<String>()
        var afterBlank = false
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                afterBlank = out.isNotEmpty()
                i++
                continue
            }
            if (RULE_LINE.matches(line)) {
                i++
                continue
            }
            if (afterBlank) out += ""
            afterBlank = false
            i++
            val fence = extractFenceMarker(line)
            if (fence != null) {
                while (i < lines.size && !closesFence(lines[i], fence)) out += lines[i++]
                i++
                continue
            }
            fun plain(match: MatchResult, group: Int = 1) = stripInlineToPlain(match.groupValues[group].trim(), spoken, 0)
            val heading = HEADING_LINE.matchEntire(line)
            val quote = QUOTE_LINE.matchEntire(line)
            val bullet = UNORDERED_LIST_LINE.matchEntire(line)
            val ordered = ORDERED_LIST_LINE.matchEntire(line)
            out += when {
                heading != null -> plain(heading)
                quote != null -> plain(quote)
                bullet != null -> (if (spoken) "" else "\u2022 ") + plain(bullet)
                ordered != null -> ordered.groupValues[1] + ". " + plain(ordered, 2)
                else -> stripInlineToPlain(line, spoken, 0)
            }
        }
        return out.joinToString("\n").trimEnd()
    }

    private fun stripInlineToPlain(text: String, spoken: Boolean, depth: Int): String {
        if (text.isEmpty() || depth >= MAX_INLINE_DEPTH) return text
        val out = StringBuilder(text.length)
        val len = text.length
        var i = 0
        while (i < len) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < len && isEscapableAscii(text[i + 1])) {
                out.append(text[i + 1])
                i += 2
                continue
            }
            if (ch == '`') {
                val tickCount = countRun(text, i, '`')
                val delim = text.substring(i, i + tickCount)
                val close = text.indexOf(delim, i + tickCount)
                if (close > i + tickCount) {
                    out.append(text.substring(i + tickCount, close).trim())
                    i = close + tickCount
                    continue
                }
            }
            if (ch == '[') {
                val link = INLINE_LINK.find(text.substring(i))
                if (link != null) {
                    val label = stripInlineToPlain(link.groupValues[1], spoken, depth + 1)
                    val href = link.groupValues[2]
                    out.append(label)
                    if (!spoken && label != href && href.startsWith("https://", ignoreCase = true)) out.append(" (").append(href).append(')')
                    i += link.range.last + 1
                    continue
                }
            }
            if (ch == 'h' && (i == 0 || !text[i - 1].isLetterOrDigit())) {
                val bare = BARE_HTTPS_LINK.find(text.substring(i))
                if (bare != null) {
                    val found = trimTrailingLinkPunctuation(bare.value)
                    out.append(found)
                    i += found.length
                    continue
                }
            }
            if (ch == '~' && i + 1 < len && text[i + 1] == '~') {
                val close = findClosingDelimiter(text, i + 2, "~~")
                if (close > i + 2) {
                    out.append(stripInlineToPlain(text.substring(i + 2, close), spoken, depth + 1))
                    i = close + 2
                    continue
                }
            }
            if (ch == '*' || ch == '_') {
                val run = countRun(text, i, ch)
                val width = minOf(run, 3)
                val mark = text.substring(i, i + width)
                val before = if (i > 0) text[i - 1] else ' '
                val after = if (i + width < len) text[i + width] else ' '
                val canOpen = run <= 3 && !after.isWhitespace() && (ch == '*' || !before.isLetterOrDigit())
                val close = if (canOpen) findClosingDelimiter(text, i + width, mark) else -1
                if (close > i + width) {
                    out.append(stripInlineToPlain(text.substring(i + width, close), spoken, depth + 1))
                    i = close + width
                    continue
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun findClosingDelimiter(text: String, from: Int, mark: String): Int {
        val ch = mark[0]
        val markLen = mark.length
        val len = text.length
        var i = from
        while (i < len) {
            val cur = text[i]
            if (cur == '`') {
                val tickCount = countRun(text, i, '`')
                val end = text.indexOf(text.substring(i, i + tickCount), i + tickCount)
                if (end > i) i = end + tickCount - 1
                i++
                continue
            }
            if (cur == '\\') {
                i += 2
                continue
            }
            if (cur != ch) {
                i++
                continue
            }
            val run = countRun(text, i, ch)
            val before = if (i > 0) text[i - 1] else ' '
            val after = if (i + run < len) text[i + run] else ' '
            if (run == markLen && !before.isWhitespace() && (ch != '_' || !after.isLetterOrDigit())) {
                return i
            }
            i += run
        }
        return -1
    }

    private fun countRun(text: String, index: Int, ch: Char): Int {
        var count = 0
        while (index + count < text.length && text[index + count] == ch) count++
        return count
    }

    private fun isEscapableAscii(ch: Char): Boolean =
        ch in '!'..'/' || ch in ':'..'@' || ch in '['..'`' || ch in '{'..'~'

    private fun trimTrailingLinkPunctuation(raw: String): String {
        var end = raw.length
        while (end > 0 && raw[end - 1] in ".,!?;:'\"*_") end--
        return raw.substring(0, end)
    }

    private fun extractFenceMarker(line: String): String? =
        FENCE_LINE.matchEntire(line)?.groupValues?.getOrNull(1)

    private fun closesFence(line: String, openMarker: String): Boolean {
        val trimmed = line.trim()
        return trimmed.length >= openMarker.length && trimmed.all { it == openMarker[0] }
    }

    private fun endsWithDoubleNewline(builder: AnnotatedString.Builder): Boolean {
        val text = builder.toAnnotatedString().text
        return text.length >= 2 && text[text.length - 1] == '\n' && text[text.length - 2] == '\n'
    }

    private fun normalizeBlankLines(text: String): String {
        val out = StringBuilder(text.length)
        var fence: String? = null
        var afterBlank = false
        for (line in text.split("\n")) {
            if (fence == null && line.isEmpty()) {
                afterBlank = true
                continue
            }
            if (afterBlank) out.append('\n')
            afterBlank = false
            out.append(line).append('\n')
            if (fence == null) fence = extractFenceMarker(line) else if (closesFence(line, fence)) fence = null
        }
        return out.toString().trim()
    }

    private fun buildCardsSpokenFallback(cards: List<AssistantCardSpec>): String =
        cards.joinToString(". ") { card ->
            if (card.lines.isNotEmpty()) "${card.title}. ${card.lines.first()}" else card.title
        }.trim()

    private fun buildPlaceQuery(name: String, address: String): String {
        val n = name.trim()
        val a = address.trim()
        if (n.isEmpty() && a.isEmpty()) return ""
        if (a.isEmpty()) return n
        if (n.isEmpty() || a.contains(n, ignoreCase = true)) return a
        return "$n, $a"
    }

    private fun formatTravelMode(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
        "drive", "driving" -> "Drive"
        "walk", "walking" -> "Walk"
        "bicycle", "bike", "bicycling" -> "Bike"
        "transit" -> "Transit"
        else -> capitalizeWord(raw.trim())
    }

    private fun formatDistance(meters: Double): String {
        if (!meters.isFinite() || meters < 0.0) return ""
        return if (meters < 1000.0) "${meters.roundToInt()} m" else String.format(Locale.US, "%.1f km", meters / 1000.0)
    }

    private fun formatDuration(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0.0) return ""
        val mins = (seconds / 60.0).roundToLong().coerceAtLeast(1L)
        return if (mins < 60L) "$mins min" else "${mins / 60L} h ${mins % 60L} min"
    }

    private fun prettifyCardTag(tagName: String): String {
        val base = tagName.uppercase(Locale.ROOT).removeSuffix("CARD")
        return base.split('_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { capitalizeWord(it.lowercase(Locale.ROOT)) }
            .ifEmpty { "Details" }
    }

    private fun capitalizeWord(word: String): String =
        if (word.isEmpty()) "" else word.first().uppercaseChar() + word.substring(1)

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun Map<String, Any?>.optString(vararg keys: String): String {
        for (key in keys) {
            val raw = this[key] ?: continue
            val str = raw.toString().trim()
            if (str.isNotEmpty() && !str.equals("null", ignoreCase = true)) return str
        }
        return ""
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.optObject(key: String): Map<String, Any?>? =
        this[key] as? Map<String, Any?>

    private fun Map<String, Any?>.optArray(key: String): List<Any?> =
        (this[key] as? List<*>) ?: emptyList()

    private fun Map<String, Any?>.optDouble(vararg keys: String): Double? {
        for (key in keys) {
            val v = when (val raw = this[key]) {
                is Number -> raw.toDouble()
                is String -> raw.toDoubleOrNull()
                else -> null
            }
            if (v != null && v.isFinite()) return v
        }
        return null
    }
}

private object PureJsonParser {
    fun parseObject(input: String): Map<String, Any?>? {
        val reader = Reader(input)
        val value = runCatching { reader.parseValue() }.getOrNull() ?: return null
        reader.skipWhitespace()
        if (!reader.isEnd()) return null
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?>
    }

    private class Reader(private val src: String) {
        private var pos = 0

        fun isEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) error("eof")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { consumeLiteral("true"); true }
                'f' -> { consumeLiteral("false"); false }
                'n' -> { consumeLiteral("null"); null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                if (src[pos] != '"') error("expected key")
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') error("expected colon")
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < src.length && src[pos] == '}') {
                    pos++
                    return map
                }
                error("expected comma or brace")
            }
            error("unclosed object")
        }

        private fun parseArray(): List<Any?> {
            pos++
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list += parseValue()
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < src.length && src[pos] == ']') {
                    pos++
                    return list
                }
                error("expected comma or bracket")
            }
            error("unclosed array")
        }

        private fun parseString(): String {
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    if (pos >= src.length) error("bad escape")
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) error("bad unicode")
                            val code = src.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            error("unclosed string")
        }

        private fun consumeLiteral(lit: String) {
            if (!src.startsWith(lit, pos)) error("bad literal")
            pos += lit.length
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < src.length && src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            if (token.isEmpty()) error("bad number")
            return if (isFloat) token.toDouble() else token.toLongOrNull() ?: token.toDouble()
        }
    }
}

@Composable
internal fun AssistantStructuredCardView(
    card: AssistantCardSpec,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actionLabel = card.actionLabel.ifBlank { if (card.isMapsCard) "Open in Maps" else "" }
    val icon = when {
        card.isMapsCard && card.isNavigation -> Icons.Outlined.Directions
        card.isMapsCard -> Icons.Outlined.Place
        else -> Icons.Outlined.Description
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            card.lines.forEach { line ->
                if (line.isNotBlank()) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (card.attribution.isNotBlank()) {
                Text(
                    text = card.attribution,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                )
            }
            if (actionLabel.isNotEmpty()) {
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF0000FF),
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
internal fun AssistantShareChoiceRow(
    choice: ReplyChoice,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choice.options.forEachIndexed { index, option ->
            val primary = index == 0
            Button(
                onClick = { onSelect(index) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(18.dp),
                colors = if (primary) {
                    ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF0000FF),
                        contentColor = Color.White,
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
