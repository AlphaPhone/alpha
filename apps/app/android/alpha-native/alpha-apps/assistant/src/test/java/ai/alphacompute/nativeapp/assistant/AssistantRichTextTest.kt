package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.SpeechOutput
import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AssistantAgentReply
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantRichTextTest {

    @Test
    fun parsesMapsCardsGenericCardsStreamingAndCodeFences() {
        val raw = "Found **coffee** nearby.\n[MAPSCARD]\n{\"kind\":\"locate\",\"intent\":\"place-near\",\"prompt\":\"Share location\",\"query\":\"coffee nearby\"}\n[/MAPSCARD]"
        val parsed = AssistantRichTextParser.parse(raw, streaming = false)
        assertEquals("Found **coffee** nearby.", parsed.displayMarkdown)
        assertEquals("Found coffee nearby.", parsed.plainText)
        assertEquals(1, parsed.cards.size)
        val card = parsed.cards.single()
        assertTrue(card.isMapsCard)
        assertEquals("\"coffee nearby\" near you", card.title)
        assertEquals(listOf("Share location"), card.lines)
        assertEquals("geo:0,0?q=coffee%20nearby", AssistantRichTextParser.buildMapsUriString(card))
        val anchoredRaw = """[MAPSCARD]{"kind":"places","query":"coffee & tea","near":{"name":"Ferry Building","latitude":37.7955,"longitude":-122.3937},"places":[{"name":"Cafe","latitude":37.7956,"longitude":-122.3938}]}[/MAPSCARD]"""
        val repeated = anchoredRaw + "\n" + anchoredRaw
        val anchored = AssistantRichTextParser.parse(repeated, streaming = false).cards.single()
        assertEquals("Coffee & tea near Ferry Building", anchored.title)
        assertEquals(2, AssistantRichTextParser.parse(anchoredRaw + "\n" + anchoredRaw.replace("37.7956", "37.7960"), streaming = true).cards.size)
        assertEquals("geo:37.795500,-122.393700?q=coffee%20%26%20tea", AssistantRichTextParser.buildMapsUriString(anchored))
        val invalid = AssistantRichTextParser.parse(anchoredRaw.replace("37.7955", "91.0"), streaming = false).cards.single()
        assertEquals("geo:0,0?q=coffee%20%26%20tea", AssistantRichTextParser.buildMapsUriString(invalid))


        val routeRaw = "[MAPSCARD]{\"kind\":\"route\",\"origin\":{\"name\":\"Office\"},\"destination\":{\"name\":\"Airport\"},\"travelMode\":\"drive\",\"distanceMeters\":12500,\"durationSeconds\":1080}[/MAPSCARD]"
        val route = AssistantRichTextParser.parse(routeRaw, streaming = false)
        assertEquals("", route.displayMarkdown)
        assertEquals("Route to Airport", route.cards.single().title)
        assertEquals("google.navigation:q=Airport", AssistantRichTextParser.buildMapsUriString(route.cards.single()))
        assertTrue(route.spokenText.contains("Route to Airport"))

        val genericRaw = "[answer] Done.\n[WEATHERCARD]{\"title\":\"SF Weather\",\"summary\":\"Sunny 68 F\"}[/WEATHERCARD]"
        val generic = AssistantRichTextParser.parse(genericRaw, streaming = false)
        assertEquals("Done.", generic.displayMarkdown)
        assertEquals(1, generic.cards.size)
        assertEquals("WEATHERCARD", generic.cards.single().tagName)
        assertEquals("SF Weather", generic.cards.single().title)

        val partial = AssistantRichTextParser.parse("Looking.\n[MAPSCARD]\n{\"kind\":\"loc", streaming = true)
        assertEquals("Looking.", partial.displayMarkdown)
        assertTrue(partial.cards.isEmpty())

        val fenced = "Code:\n```\n[MAPSCARD]{\"kind\":\"place\"}[/MAPSCARD]\n```"
        val fencedParsed = AssistantRichTextParser.parse(fenced, streaming = false)
        assertTrue(fencedParsed.cards.isEmpty())
        assertTrue(fencedParsed.displayMarkdown.contains("[MAPSCARD]"))

        val choiceRaw = "Share location?\n[CHOICE:maps-share id=c7]\nShare now=Share\nSkip=Not now\n[/CHOICE]\n[FORM]hidden[/FORM]"
        val choiceParsed = AssistantRichTextParser.parse(choiceRaw, streaming = false)
        val mixed = anchoredRaw + "\n" + choiceRaw + "\n" + anchoredRaw
        val settled = AssistantRichTextParser.parse(mixed)
        assertEquals(1, settled.cards.size)
        assertEquals("maps-share/c7", settled.choices.single().name)
        assertTrue(AssistantRichTextParser.parse(mixed, streaming = true).choices.isEmpty())
        assertTrue(AssistantRichTextParser.parse(mixed + "\n" + choiceRaw).choices.isEmpty())
        assertEquals("Share location?", choiceParsed.displayMarkdown)
        assertEquals(1, choiceParsed.choices.size)
        assertEquals("c7", choiceParsed.choices.single().id)
        assertEquals("Share now", choiceParsed.choices.single().options.first().value)
        assertEquals("Share", choiceParsed.choices.single().options.first().label)
    }

    @Test
    fun buildsStyledMarkdownAnnotatedStringWithoutRawSyntax() {
        val md = "# Summary\n- **Bold** and *italic* and `code` and ~~old~~\n- Link [Alpha](https://alphacompute.ai) [Plain](http://plain.test) https://alpha.example/docs. snake_case_val"
        val annotated = AssistantRichTextParser.buildMarkdownAnnotatedString(
            markdown = md,
            codeBgColor = Color.DarkGray,
            codeTextColor = Color.White,
            mutedTextColor = Color.Gray,
            linkColor = Color.Blue,
        )
        assertFalse(annotated.text.contains("**"))
        assertFalse(annotated.text.contains("~~"))
        assertFalse(annotated.text.contains("# "))
        assertTrue(annotated.text.contains("\u2022 Bold and italic and code and old"))
        assertTrue(annotated.text.contains("snake_case_val"))
        assertFalse(annotated.text.contains("http://plain.test"))
        assertTrue(annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
        assertTrue(annotated.spanStyles.any { it.item.fontFamily == FontFamily.Monospace })
        assertTrue(annotated.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
        assertEquals(2, annotated.spanStyles.count { it.item.textDecoration == TextDecoration.Underline })
    }

    @Test
    fun storeReadAloudAndReplyQuoteStripCardsAndMarkdown() = runTest {
        val spokenTexts = mutableListOf<String>()
        val speech = object : SpeechOutput {
            override fun speak(utteranceId: String, text: String, onDone: () -> Unit, onError: () -> Unit) {
                spokenTexts += text
            }
            override fun stop() = true
            override fun release() = Unit
        }
        val sentPrompts = mutableListOf<String>()
        val transport = object : AlphaAgentTransport {
            override val connectionState: StateFlow<AgentConnectionState> =
                MutableStateFlow(AgentConnectionState(modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL))
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun refreshRuntimeStatus() = Unit
            override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
                sentPrompts += prompt
                return AssistantAgentReply(
                    text = "**Blue Bottle** is *open* now.\n[MAPSCARD]{\"kind\":\"locate\",\"query\":\"coffee\",\"prompt\":\"Where are you?\"}[/MAPSCARD]",
                )
            }
            override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
            override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis =
                NoteAgentAnalysis(summary = "ok", actionItems = emptyList())
        }
        val store = AssistantStore(transport, InMemoryAssistantPersistence(), speechOutput = speech)
        store.updateComposer("Find coffee")
        store.submitPrompt()

        val assistantTurn = store.uiState.value.activeThread!!.turns.last()
        store.toggleReadAloud(assistantTurn.id)
        assertEquals(listOf("Blue Bottle is open now."), spokenTexts)

        store.startReplyToTurn(assistantTurn.id)
        store.updateComposer("Directions please")
        store.submitPrompt()
        assertFalse(sentPrompts.last().contains("MAPSCARD"))
        assertFalse(sentPrompts.last().contains("**"))
        assertTrue(sentPrompts.last().contains("Blue Bottle is open now."))
    }
}
