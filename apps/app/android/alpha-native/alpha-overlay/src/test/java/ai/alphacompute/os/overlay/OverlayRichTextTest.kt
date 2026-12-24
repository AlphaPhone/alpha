package ai.alphacompute.os.overlay

import ai.alphacompute.os.overlay.model.OverlayRichTextParser
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayRichTextTest {

    @Test
    fun parsesMapsCardsGenericCardsAndStreamingHoldback() {
        val raw = "Here are **coffee** options.\n[MAPSCARD]\n{\"kind\":\"places\",\"query\":\"coffee\",\"near\":{\"name\":\"SoMa\"},\"places\":[{\"name\":\"Sightglass\",\"formattedAddress\":\"270 7th St\"}]}\n[/MAPSCARD]"
        val parsed = OverlayRichTextParser.parse(raw, streaming = false)
        assertEquals("Here are **coffee** options.", parsed.displayMarkdown)
        assertEquals("Here are coffee options.", parsed.plainText)
        assertEquals(1, parsed.cards.size)
        val card = parsed.cards.single()
        assertTrue(card.isMapsCard)
        assertEquals("Coffee near SoMa", card.title)
        assertEquals(listOf("Sightglass · 270 7th St"), card.lines)
        assertEquals("geo:0,0?q=coffee", OverlayRichTextParser.buildMapsUriString(card))
        val anchoredRaw = """[MAPSCARD]{"kind":"places","query":"coffee & tea","near":{"name":"Ferry Building","latitude":37.7955,"longitude":-122.3937},"places":[{"name":"Cafe","latitude":37.7956,"longitude":-122.3938}]}[/MAPSCARD]"""
        val repeated = anchoredRaw + "\n" + anchoredRaw
        val anchored = OverlayRichTextParser.parse(repeated, streaming = false).cards.single()
        assertEquals("Coffee & tea near Ferry Building", anchored.title)
        assertEquals(2, OverlayRichTextParser.parse(anchoredRaw + "\n" + anchoredRaw.replace("37.7956", "37.7960"), streaming = true).cards.size)
        assertEquals("geo:37.795500,-122.393700?q=coffee%20%26%20tea", OverlayRichTextParser.buildMapsUriString(anchored))
        val invalid = OverlayRichTextParser.parse(anchoredRaw.replace("37.7955", "91.0"), streaming = false).cards.single()
        assertEquals("geo:0,0?q=coffee%20%26%20tea", OverlayRichTextParser.buildMapsUriString(invalid))


        val placeRaw = "[MAPSCARD]{\"kind\":\"place\",\"place\":{\"name\":\"Tartine\",\"formattedAddress\":\"600 Guerrero St\",\"latitude\":37.7614,\"longitude\":-122.4241}}[/MAPSCARD]"
        val placeParsed = OverlayRichTextParser.parse(placeRaw, streaming = false)
        assertEquals("", placeParsed.displayMarkdown)
        assertEquals("Tartine", placeParsed.cards.single().title)
        assertTrue(OverlayRichTextParser.buildMapsUriString(placeParsed.cards.single()).startsWith("geo:37.761400,-122.424100"))

        val generic = "[promise] Checking.\n[TIMERCARD]{\"title\":\"3 min timer\",\"summary\":\"Running\"}[/TIMERCARD]"
        val genericParsed = OverlayRichTextParser.parse(generic, streaming = false)
        assertEquals("Checking.", genericParsed.displayMarkdown)
        assertEquals("TIMERCARD", genericParsed.cards.single().tagName)
        assertEquals("3 min timer", genericParsed.cards.single().title)

        val partial = OverlayRichTextParser.parse("Searching...\n[MAPSCARD]\n{\"kind\":\"locate\"", streaming = true)
        assertEquals("Searching...", partial.displayMarkdown)
        assertTrue(partial.cards.isEmpty())

        val fenced = "```\n[MAPSCARD]{\"kind\":\"locate\"}[/MAPSCARD]\n```"
        assertTrue(OverlayRichTextParser.parse(fenced, streaming = false).cards.isEmpty())
        val inlineCode = OverlayRichTextParser.parse("```npm test``` runs the suite.\nThen **push** it.")
        assertEquals("npm test runs the suite.\nThen push it.", inlineCode.plainText)
        assertEquals("let a", OverlayRichTextParser.toPlainText("```js\nlet a\n```"))

        val choiceRaw = "Use GPS?\n[CHOICE:maps-share id=g1]\nYes share=Yes\nNo=Cancel\n[/CHOICE]"
        val choiceParsed = OverlayRichTextParser.parse(choiceRaw, streaming = false)
        val mixed = anchoredRaw + "\n" + choiceRaw + "\n" + anchoredRaw
        val settled = OverlayRichTextParser.parse(mixed)
        assertEquals(1, settled.cards.size)
        assertEquals("maps-share/g1", settled.choices.single().name)
        assertTrue(OverlayRichTextParser.parse(mixed, streaming = true).choices.isEmpty())
        assertTrue(OverlayRichTextParser.parse(mixed + "\n" + choiceRaw).choices.isEmpty())
        assertEquals("Use GPS?", choiceParsed.displayMarkdown)
        assertEquals(1, choiceParsed.choices.size)
        assertEquals("Yes share", choiceParsed.choices.single().options.first().value)
    }

    @Test
    fun rendersMarkdownSpansAndStripsFormattingForSpeech() {
        val md = "## Plan\n- **First** step with *emphasis* and `cmd`\n- See [docs](https://alphacompute.ai) [plain](http://plain.test) https://status.alphacompute.ai/a_(b) and ~~old~~"
        val annotated = OverlayRichTextParser.buildMarkdownAnnotatedString(
            markdown = md,
            codeBgColor = Color.DarkGray,
            codeTextColor = Color.White,
            mutedTextColor = Color.Gray,
            linkColor = Color.Blue,
        )
        assertFalse(annotated.text.contains("**"))
        assertFalse(annotated.text.contains("~~"))
        assertTrue(annotated.text.contains("\u2022 First step with emphasis and cmd"))
        assertTrue(annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
        assertTrue(annotated.spanStyles.any { it.item.fontFamily == FontFamily.Monospace })
        assertEquals(2, annotated.spanStyles.count { it.item.textDecoration == TextDecoration.Underline })
        assertTrue(annotated.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
        // spec/app/assistant/reply.md, "Prose is drawn with its Markdown: bold, italics, code, headings, lists and quotes; a link is a link only to an https address, and HTML reads as text"
        assertEquals(
            listOf("docs" to "https://alphacompute.ai", "https://status.alphacompute.ai/a_(b)" to "https://status.alphacompute.ai/a_(b)"),
            annotated.getLinkAnnotations(0, annotated.length).map {
                annotated.text.substring(it.start, it.end) to (it.item as LinkAnnotation.Url).url
            },
        )
        // spec/app/assistant/reply.md, "Copy, quote, read aloud, use in email and Talk take the reply's plain words, without its marks"
        val linked = OverlayRichTextParser.parse(
            "- [Booking](https://example.com/x_(y)) [Mail](mailto:a@b.test) https://example.com/_a_/b. [https://a.test](https://a.test)",
        )
        assertEquals("\u2022 Booking (https://example.com/x_(y)) Mail https://example.com/_a_/b. https://a.test", linked.plainText)
        assertEquals("Booking Mail https://example.com/_a_/b. https://a.test", linked.spokenText)

        val spoken = OverlayRichTextParser.toSpokenText("**Bold** *italic* [MAPSCARD]{\"kind\":\"locate\",\"query\":\"coffee\",\"prompt\":\"Share location\"}[/MAPSCARD]")
        assertEquals("Bold italic", spoken)
    }
}
