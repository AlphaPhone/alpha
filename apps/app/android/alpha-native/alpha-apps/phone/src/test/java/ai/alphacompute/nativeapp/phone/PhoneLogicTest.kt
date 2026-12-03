package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLogicTest {

    private fun createStore(): PhoneStore {
        val transport = ResilientAlphaAgentTransport(
            probe = object : BinderBrokerProbe {
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
            },
        )
        return PhoneStore(transport)
    }

    @Test
    fun t9DialMatcherMatchesByNameLettersAndPhoneDigits() {
        val contacts = defaultContacts()

        // 6-2-9-2 spells "MAYA"
        val byFirstName = T9DialMatcher.matchContacts("6292", contacts)
        assertEquals("Maya Lin", byFirstName.first().name)

        // 7-2-8-3-5 spells "PATEL" (last name token)
        val byLastName = T9DialMatcher.matchContacts("72835", contacts)
        assertTrue(byLastName.any { it.name == "Sam Patel" })

        // Phone digit substring match
        val byDigits = T9DialMatcher.matchContacts("0194", contacts)
        assertEquals("Dr. Priya Nair", byDigits.single().name)
    }

    @Test
    fun phoneNumberFormattingHandlesStandardLengths() {
        assertEquals("415", T9DialMatcher.formatDialNumber("415"))
        assertEquals("(415) 555", T9DialMatcher.formatDialNumber("415555"))
        assertEquals("(415) 555-0142", T9DialMatcher.formatDialNumber("4155550142"))
        assertEquals("+1 (415) 555-0142", T9DialMatcher.formatDialNumber("14155550142"))
        assertEquals("*67", T9DialMatcher.formatDialNumber("*67"))
    }

    @Test
    fun contactsConsolidationUpdatesRecentsAndT9SearchImmediately() {
        val store = createStore()
        // Add Blue Bottle Roasters matching existing unknown missed call (415) 890-2410
        store.addContact(name = "Blue Bottle", phoneNumber = "4158902410", role = "Coffee", isFavorite = true)

        val state = store.uiState.value
        assertTrue(ContactsOrganizer.favorites(state.contacts).any { it.name == "Blue Bottle" })

        // Missed call log entry should now resolve to the newly saved contact name!
        val updatedMissed = state.recents.first { it.id == "log-3" }
        assertEquals("Blue Bottle", updatedMissed.displayName)

        // T9 search for 2583 ("BLUE") finds the new contact
        val t9 = T9DialMatcher.matchContacts("2583", state.contacts)
        assertTrue(t9.any { it.name == "Blue Bottle" })

        // Alphabetical grouping includes 'B'
        val grouped = ContactsOrganizer.groupAlphabetically(state.contacts)
        assertTrue(grouped.containsKey('B'))
    }

    @Test
    fun placingCallLogsOutgoingEntryAndEnrichesVoicemailLookup() = runTest {
        val store = createStore()
        val initialCount = store.uiState.value.recents.size

        store.startCall("4155550142")
        assertNotNull(store.uiState.value.activeCall)
        assertEquals("Maya Lin", store.uiState.value.activeCall!!.displayName)
        assertEquals(initialCount + 1, store.uiState.value.recents.size)
        assertEquals(CallDirection.OUTGOING, store.uiState.value.recents.first().direction)

        store.endCall()
        assertEquals(null, store.uiState.value.activeCall)

        // Verify agent voicemail enrichment resolves cleanly via local-first transport
        store.enrichRecentInsight("log-2")
        val voicemailLog = store.uiState.value.recents.first { it.id == "log-2" }
        assertNotNull(voicemailLog.agentInsight)
        assertTrue(voicemailLog.agentInsight!!.isVoicemailSummary)
    }
}
