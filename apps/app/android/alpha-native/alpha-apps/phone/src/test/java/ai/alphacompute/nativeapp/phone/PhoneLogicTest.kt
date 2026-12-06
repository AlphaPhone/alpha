package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLogicTest {

    private class FakePhoneSystemProvider(
        private val perms: PhonePermissionsSnapshot = PhonePermissionsSnapshot(),
        private val contactsList: MutableList<ContactEntry> = mutableListOf(),
        private val callLogsList: MutableList<CallLogEntry> = mutableListOf(),
        private val placeOutcome: CallPlaceOutcome = CallPlaceOutcome.IN_APP_FALLBACK,
    ) : PhoneSystemProvider {
        val placedNumbers = mutableListOf<String>()

        override fun permissionsSnapshot(): PhonePermissionsSnapshot = perms

        override fun readSystemContacts(): List<ContactEntry>? {
            return if (perms.readContacts) contactsList.toList() else null
        }

        override fun readSystemCallLogs(contacts: List<ContactEntry>): List<CallLogEntry>? {
            return if (perms.readCallLog) callLogsList.toList() else null
        }

        override fun insertSystemContact(
            name: String,
            phoneNumber: String,
            role: String?,
            isFavorite: Boolean,
        ): Boolean {
            if (!perms.writeContacts) return false
            contactsList += ContactEntry(
                id = "sys-${contactsList.size + 1}",
                name = name,
                phoneNumber = phoneNumber,
                role = role,
                isFavorite = isFavorite,
            )
            return true
        }

        override fun placeSystemCall(phoneNumber: String): CallPlaceOutcome {
            placedNumbers += phoneNumber
            return placeOutcome
        }
    }

    private fun fixtureContacts(): List<ContactEntry> = listOf(
        ContactEntry("c-maya", "Maya Lin", "(415) 555-0142", isFavorite = true),
        ContactEntry("c-sam", "Sam Patel", "(415) 555-0188", isFavorite = true),
        ContactEntry("c-priya", "Dr. Priya Nair", "(415) 555-0194", isFavorite = false),
    )

    private fun fixtureCallLogs(): List<CallLogEntry> = listOf(
        CallLogEntry(
            id = "log-2",
            contactId = "c-priya",
            displayName = "Dr. Priya Nair",
            phoneNumber = "(415) 555-0194",
            direction = CallDirection.VOICEMAIL,
            groupLabel = "Today",
            timeLabel = "1:42 PM",
            durationLabel = "0:38",
        ),
        CallLogEntry(
            id = "log-3",
            contactId = null,
            displayName = null,
            phoneNumber = "(415) 890-2410",
            direction = CallDirection.MISSED,
            groupLabel = "Today",
            timeLabel = "11:18 AM",
        ),
    )

    private fun createStore(
        systemProvider: PhoneSystemProvider = NoOpPhoneSystemProvider(),
        initialContacts: List<ContactEntry> = emptyList(),
        initialRecents: List<CallLogEntry> = emptyList(),
    ): PhoneStore {
        val transport = ResilientAlphaAgentTransport(
            probe = object : BinderBrokerProbe {
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
            },
        )
        return PhoneStore(transport, systemProvider, initialContacts, initialRecents)
    }

    @Test
    fun startsEmptyWithoutFakeContactsOrCallLogsOnFreshDevice() {
        val ungrantedStore = createStore()
        ungrantedStore.refreshFromSystemProviders()
        assertTrue(ungrantedStore.uiState.value.contacts.isEmpty())
        assertTrue(ungrantedStore.uiState.value.recents.isEmpty())
        assertEquals(PhoneDataSource.PERMISSION_REQUIRED, ungrantedStore.uiState.value.contactsSource)
        assertEquals(PhoneDataSource.PERMISSION_REQUIRED, ungrantedStore.uiState.value.recentsSource)

        val grantedEmptyProvider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true, readCallLog = true),
        )
        val emptyDeviceStore = createStore(grantedEmptyProvider)
        emptyDeviceStore.refreshFromSystemProviders()
        assertTrue(emptyDeviceStore.uiState.value.contacts.isEmpty())
        assertTrue(emptyDeviceStore.uiState.value.recents.isEmpty())
        assertEquals(PhoneDataSource.SYSTEM_PROVIDER, emptyDeviceStore.uiState.value.contactsSource)
        assertEquals(PhoneDataSource.SYSTEM_PROVIDER, emptyDeviceStore.uiState.value.recentsSource)
    }

    @Test
    fun t9DialMatcherMatchesByNameLettersAndPhoneDigits() {
        val contacts = fixtureContacts()

        val byFirstName = T9DialMatcher.matchContacts("6292", contacts)
        assertEquals("Maya Lin", byFirstName.first().name)

        val byLastName = T9DialMatcher.matchContacts("72835", contacts)
        assertTrue(byLastName.any { it.name == "Sam Patel" })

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
    fun contactsAndCallLogCursorMappersDeduplicateAndGroupCleanly() {
        val rawContacts = listOf(
            RawContactPhoneRow("42", "Ada Lovelace", "4155550101", PhoneProviderMappers.PHONE_TYPE_MOBILE, starred = true, email = "ada@analytical.example"),
            RawContactPhoneRow("42", "Ada Lovelace", "4155550101", PhoneProviderMappers.PHONE_TYPE_WORK, starred = false),
            RawContactPhoneRow("99", "Grace Hopper", "6505550202", PhoneProviderMappers.PHONE_TYPE_WORK, customLabel = "Lab"),
        )
        val contacts = PhoneProviderMappers.mapContacts(rawContacts)
        assertEquals(2, contacts.size)
        assertEquals("Ada Lovelace", contacts[0].name)
        assertEquals("(415) 555-0101", contacts[0].phoneNumber)
        assertTrue(contacts[0].isFavorite)
        assertEquals("ada@analytical.example", contacts[0].email)
        assertEquals("Lab", contacts[1].phoneLabel)

        val nowMs = 1_764_750_000_000L
        val rawLogs = listOf(
            RawCallLogRow("1", null, "4155550101", PhoneProviderMappers.CALL_TYPE_MISSED, nowMs - 10 * 60_000L, 0L),
            RawCallLogRow("2", "Grace Hopper", "6505550202", PhoneProviderMappers.CALL_TYPE_OUTGOING, nowMs - 26 * 3_600_000L, 125L),
        )
        val mappedLogs = PhoneProviderMappers.mapCallLogs(rawLogs, contacts, nowMs)
        assertEquals(2, mappedLogs.size)
        assertEquals("Ada Lovelace", mappedLogs[0].displayName)
        assertEquals(CallDirection.MISSED, mappedLogs[0].direction)
        assertEquals("Today", mappedLogs[0].groupLabel)
        assertEquals("10 min ago", mappedLogs[0].timeLabel)
        assertEquals("2m 5s", mappedLogs[1].durationLabel)
    }

    @Test
    fun loadsRealSystemContactsWhenPermissionGrantedAndInsertsBackToProvider() {
        val fakeProvider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true, writeContacts = true, readCallLog = true, callPhone = true),
            contactsList = mutableListOf(
                ContactEntry(id = "sys-1", name = "Emulator Contact", phoneNumber = "(415) 555-9001", isFavorite = true),
            ),
            placeOutcome = CallPlaceOutcome.TELECOM_PLACED,
        )
        val store = createStore(fakeProvider)
        store.refreshFromSystemProviders()

        assertEquals(PhoneDataSource.SYSTEM_PROVIDER, store.uiState.value.contactsSource)
        assertEquals(1, store.uiState.value.contacts.size)
        assertEquals("Emulator Contact", store.uiState.value.contacts.single().name)

        store.addContact("Linus Torvalds", "4155559002", role = "Kernel", isFavorite = false)
        assertEquals(2, store.uiState.value.contacts.size)
        assertTrue(store.uiState.value.contacts.any { it.name == "Linus Torvalds" })

        store.startCall("4155559001")
        assertEquals(listOf("4155559001"), fakeProvider.placedNumbers)
        // Telecom took ownership so in-app fallback sheet stays null
        assertEquals(null, store.uiState.value.activeCall)
    }

    @Test
    fun contactsConsolidationUpdatesRecentsAndT9SearchImmediately() {
        val store = createStore(initialContacts = fixtureContacts(), initialRecents = fixtureCallLogs())
        store.addContact(name = "Blue Bottle", phoneNumber = "4158902410", role = "Coffee", isFavorite = true)

        val state = store.uiState.value
        assertTrue(ContactsOrganizer.favorites(state.contacts).any { it.name == "Blue Bottle" })

        val updatedMissed = state.recents.first { it.id == "log-3" }
        assertEquals("Blue Bottle", updatedMissed.displayName)

        val t9 = T9DialMatcher.matchContacts("2583", state.contacts)
        assertTrue(t9.any { it.name == "Blue Bottle" })

        val grouped = ContactsOrganizer.groupAlphabetically(state.contacts)
        assertTrue(grouped.containsKey('B'))
    }

    @Test
    fun placingCallLogsOutgoingEntryAndEnrichesVoicemailLookup() = runTest {
        val store = createStore(initialContacts = fixtureContacts(), initialRecents = fixtureCallLogs())
        val initialCount = store.uiState.value.recents.size

        store.startCall("4155550142")
        assertNotNull(store.uiState.value.activeCall)
        assertEquals("Maya Lin", store.uiState.value.activeCall!!.displayName)
        assertEquals(initialCount + 1, store.uiState.value.recents.size)
        assertEquals(CallDirection.OUTGOING, store.uiState.value.recents.first().direction)

        store.endCall()
        assertEquals(null, store.uiState.value.activeCall)

        store.enrichRecentInsight("log-2")
        val voicemailLog = store.uiState.value.recents.first { it.id == "log-2" }
        assertNotNull(voicemailLog.agentInsight)
        assertTrue(voicemailLog.agentInsight!!.isVoicemailSummary)
    }

    @Test
    fun contextBuilderMarksActiveCallSensitiveWithoutNumberAndAgentOpenNeverAutoDials() {
        val store = createStore(initialContacts = fixtureContacts(), initialRecents = fixtureCallLogs())
        store.startCall("4155550142")
        val callSnapshot = PhoneContextBuilder.fromState(store.uiState.value)
        val callWire = callSnapshot.toBoundedSnapshotJson()
        assertEquals("phone", callSnapshot.view)
        assertEquals("active_call", callSnapshot.screen)
        assertTrue(callSnapshot.sensitive)
        assertEquals("Maya Lin", callSnapshot.summary)
        assertFalse(callWire.contains("4155550142"))
        store.endCall()

        store.startCall("4155559999")
        val unsavedCallSnapshot = PhoneContextBuilder.fromState(store.uiState.value)
        val unsavedCallWire = unsavedCallSnapshot.toBoundedSnapshotJson()
        assertEquals("Active call", unsavedCallSnapshot.summary)
        assertTrue(unsavedCallSnapshot.sensitive)
        assertFalse(unsavedCallWire.contains("9999"))
        store.endCall()

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val dialOpen = VerifiedAgentOpen(
            uri = "alpha://phone/dial?number=4155550188",
            claimId = "p-1",
            ticket = 1,
            nonce = "np-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(PhoneAgentOpenHandler.apply(store, dialOpen))
        assertEquals(PhoneTab.KEYPAD, store.uiState.value.selectedTab)
        assertEquals("4155550188", store.uiState.value.dialInput)
        assertNull(store.uiState.value.activeCall)
        assertEquals(true to null, replies.last())

        val contactsTab = VerifiedAgentOpen(
            uri = "alpha://native_phone/contacts?search=Maya",
            claimId = "p-2",
            ticket = 2,
            nonce = "np-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(PhoneAgentOpenHandler.apply(store, contactsTab))
        assertEquals(PhoneTab.CONTACTS, store.uiState.value.selectedTab)
        assertEquals("Maya", store.uiState.value.searchQuery)
    }
}
