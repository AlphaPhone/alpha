package ai.alphacompute.os.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaAskFirstChoiceTest {
    private class SharedChoices(var document: String? = null, var answers: Boolean = true) : ChoicesDocumentStore {
        override fun read(): String? = if (answers) document else error("unanswered")
        override fun write(document: String): Boolean {
            if (!answers) return false
            this.document = document
            return true
        }
    }

    private val coreReads = { store: SharedChoices -> AlphaAskFirstChoice.askFirst(store.document) }

    @Test
    fun togglingAskBeforeAlphaActsChangesTheSavedAskFirstCoreReads() {
        val store = SharedChoices()
        assertFalse(coreReads(store))
        assertFalse(AlphaAskFirstChoice.resolve(store))

        assertTrue(AlphaAskFirstChoice.persist(store, enabled = true))
        assertEquals(
            """{"askFirst":true,"images":true,"shares":["AgentLocation","BrowserPage","GmailChanges","CalendarEdits","TelegramContext","SlackContext","SignalContext"]}""",
            store.document,
        )
        assertTrue(coreReads(store))

        store.document = """{"askFirst":true,"images":false,"shares":["BrowserPage"]}"""
        assertFalse(AlphaAskFirstChoice.persist(store, enabled = false))
        assertEquals("""{"askFirst":false,"images":false,"shares":["BrowserPage"]}""", store.document)
        assertFalse(coreReads(store))
        assertFalse(AlphaAskFirstChoice.resolve(store))
    }

    @Test
    fun changingAskFirstOnlyUpdatesTheDecodedTopLevelField() {
        val store = SharedChoices("""{"extra":{"askFirst":false},"ask\u0046irst":false,"images":false}""")
        assertTrue(AlphaAskFirstChoice.persist(store, enabled = true))
        assertEquals("""{"askFirst":true,"extra":{"askFirst":false},"images":false}""", store.document)
        val ambiguous = """{"askFirst":true,"ask\u0046irst":false}"""
        store.document = ambiguous
        assertTrue(AlphaAskFirstChoice.persist(store, enabled = false))
        assertEquals(ambiguous, store.document)
    }

    @Test
    fun anUnreadableOrUnansweredDocumentAsksFirstAndIsLeftAlone() {
        val unreadable = SharedChoices(document = "not json")
        assertTrue(AlphaAskFirstChoice.resolve(unreadable))
        assertTrue(AlphaAskFirstChoice.persist(unreadable, enabled = false))
        assertEquals("not json", unreadable.document)

        val unanswered = SharedChoices(document = """{"askFirst":false,"images":true,"shares":[]}""", answers = false)
        assertTrue(AlphaAskFirstChoice.resolve(unanswered))
        assertTrue(AlphaAskFirstChoice.persist(unanswered, enabled = false))
        assertEquals("""{"askFirst":false,"images":true,"shares":[]}""", unanswered.document)
    }

    @Test
    fun existingValidJsonMissingAskFirstInsertsFieldWithoutDroppingOtherKeys() {
        val missingKey = SharedChoices(document = """{"images":true,"shares":["BrowserPage"]}""")
        assertTrue(AlphaAskFirstChoice.resolve(missingKey))
        assertFalse(AlphaAskFirstChoice.persist(missingKey, enabled = false))
        assertEquals("""{"askFirst":false,"images":true,"shares":["BrowserPage"]}""", missingKey.document)
        assertFalse(AlphaAskFirstChoice.resolve(missingKey))

        val emptyObject = SharedChoices(document = "{}")
        assertTrue(AlphaAskFirstChoice.resolve(emptyObject))
        assertFalse(AlphaAskFirstChoice.persist(emptyObject, enabled = false))
        assertEquals("""{"askFirst":false}""", emptyObject.document)
        assertTrue(AlphaAskFirstChoice.persist(emptyObject, enabled = true))
        assertEquals("""{"askFirst":true}""", emptyObject.document)

        val malformed = SharedChoices(document = "{askFirst")
        assertTrue(AlphaAskFirstChoice.resolve(malformed))
        assertTrue(AlphaAskFirstChoice.persist(malformed, enabled = false))
        assertEquals("{askFirst", malformed.document)
    }
}
