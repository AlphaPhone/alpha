package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLogicTest {

    // spec/app/phone/index.md, "Only the newest read of the log is shown, with what Android says about access"
    @Test
    fun recentSubtitleOmitsTheNumberOnlyWhenAlreadyShownInTheTitle() {
        val unknown = CallLogEntry(
            id = "recent", contactId = null, displayName = null, phoneNumber = "5550101",
            direction = CallDirection.INCOMING, groupLabel = "Today", timeLabel = "10:00", durationLabel = "2 min",
        )
        assertEquals("5550101", unknown.recentTitle)
        assertEquals("10:00 · 2 min", unknown.recentSubtitle(null))
        assertEquals("10:00", unknown.copy(direction = CallDirection.MISSED, durationLabel = null).recentSubtitle(null))
        val insight = unknown.copy(agentInsight = CallAgentInsight("Delivery", "Package", false))
        assertEquals("Delivery", insight.recentTitle)
        assertEquals("5550101 · 10:00 · 2 min", insight.recentSubtitle(null))
        assertEquals("10:00 · 2 min", unknown.copy(
            agentInsight = CallAgentInsight(unknown.phoneNumber, "Package", false),
        ).recentSubtitle(null))
        val named = insight.copy(displayName = "Ada")
        assertEquals("Ada", named.recentTitle)
        assertEquals("Work · 10:00 · 2 min", named.recentSubtitle("Work"))
        assertEquals("Mobile · 10:00 · 2 min", named.recentSubtitle(null))
        assertEquals("Voicemail · 10:00", named.copy(direction = CallDirection.VOICEMAIL).recentSubtitle("Work"))
    }

    @Test
    fun portraitKeypadCentersAboveAskAlphaAndReservesRoomForMatchesOnShortScreens() {
        for (dock in listOf(112.dp, 126.dp)) {
            for (height in listOf(400, 540, 610, 660, 676, 690, 700, 740, 784, 900, 1200)) {
                val pad = PortraitKeypad(320.dp, height.dp, dock)
                val buttons = pad.diameter * 4 + pad.gap * 4 + 72.dp
                val above = pad.height - buttons - pad.bottom
                val below = pad.bottom - dock
                assertTrue(pad.diameter in 48.dp..72.dp)
                assertTrue(pad.bottom >= dock)
                assertTrue(above >= 132.dp + pad.gap)
                if (height.dp >= dock + 564.dp) assertEquals(above, below)
                else assertEquals(48.dp, pad.diameter)
                if (height.dp >= dock + 426.dp) assertEquals(height.dp, pad.height)
            }
        }
    }

    private class SearchPillView {
        var drawing: SearchPillDrawing? = SearchPillDrawing("", emptyHintVisible = true)
        val mount = MountedSearchPill { drawing }
    }

    private class ContactDraftView(visit: Long) {
        val mount = MountedContactDraft(visit)
        var clippedFields = emptySet<NewContactField>()
        private val fields = NewContactField.entries.associateWith { field ->
            MountedContactDraftControl { field !in clippedFields }
        }
        private val cancel = MountedContactDraftControl { true }

        fun drawn(draft: NewContactDraft) = DrawnContactDraft(mount, draft, fields - clippedFields, cancel)
    }

    private class FakePhoneSystemProvider(
        var perms: PhonePermissionsSnapshot = PhonePermissionsSnapshot(),
        private val contactsList: MutableList<ContactEntry> = mutableListOf(),
        private val callLogsList: MutableList<CallLogEntry> = mutableListOf(),
        private val placeOutcome: CallPlaceOutcome = CallPlaceOutcome.FAILED,
        private val lookupContacts: List<ContactEntry> = emptyList(),
    ) : PhoneSystemProvider {
        val placedNumbers = mutableListOf<String>()
        val starredMutations = mutableListOf<Pair<String, Boolean>>()
        val lookedUpNumbers = mutableListOf<String>()
        var readCalls: (() -> List<CallLogEntry>?)? = null
        var callLogReads = 0
            private set
        var contactReads = 0
            private set

        override fun permissionsSnapshot(): PhonePermissionsSnapshot = perms

        override fun readSystemContacts(): List<ContactEntry>? {
            contactReads += 1
            return if (perms.readContacts) contactsList.toList() else null
        }

        override fun lookupContactByNumber(phoneNumber: String): ContactEntry? {
            lookedUpNumbers += phoneNumber
            if (!perms.readContacts) return null
            return ContactsOrganizer.resolveContactByNumber(phoneNumber, lookupContacts)
        }

        override fun readSystemCallLogs(contacts: List<ContactEntry>): List<CallLogEntry>? {
            callLogReads += 1
            if (!perms.readCallLog) return null
            readCalls?.let { return it() }
            return callLogsList.map { row ->
                val match = ContactsOrganizer.resolveContactByNumber(row.phoneNumber, contacts)
                if (match == null) row else row.copy(contactId = match.id, displayName = match.name)
            }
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

        override fun setContactStarred(contactId: String, starred: Boolean): Boolean {
            if (!perms.writeContacts) return false
            val idx = contactsList.indexOfFirst { it.id == contactId }
            if (idx < 0) return false
            contactsList[idx] = contactsList[idx].copy(isFavorite = starred)
            starredMutations += contactId to starred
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
        blockedNumbersStore: BlockedNumbersStore = InMemoryBlockedNumbersStore(),
        initialVoicemails: List<VoicemailEntry> = emptyList(),
        probe: BinderBrokerProbe = object : BinderBrokerProbe {
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() = Unit
        },
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        onRecentLookup: (() -> Unit)? = null,
    ): PhoneStore {
        val transport = ResilientAlphaAgentTransport(probe = probe)
        val observed: AlphaAgentTransport = if (onRecentLookup == null) transport else object : AlphaAgentTransport by transport {
            override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? {
                onRecentLookup()
                return transport.lookupCallerOrVoicemail(phoneNumber, displayName)
            }
        }
        return PhoneStore(
            transport = observed,
            systemProvider = systemProvider,
            initialContacts = initialContacts,
            initialRecents = initialRecents,
            blockedNumbersStore = blockedNumbersStore,
            initialVoicemails = initialVoicemails,
            ioDispatcher = ioDispatcher,
        )
    }

    @Test
    fun callerIdentityRequiresUniqueFullNumberIncludingCountryAndAreaCode() {
        val first = ContactEntry("a", "First", "+1 415 555 0142")
        val second = ContactEntry("b", "Second", "+1 718 555 0142")
        val country = ContactEntry("c", "Third", "+44 415 555 0142")
        val contacts = listOf(first, second, country)
        assertEquals(second, ContactsOrganizer.resolveContactByNumber("7185550142", contacts))
        assertEquals(country, ContactsOrganizer.resolveContactByNumber("+44 4155550142", contacts))
        assertNull(ContactsOrganizer.resolveContactByNumber("5550142", contacts))
        assertFalse(PhoneBlockingUtils.numbersMatch(first.phoneNumber, country.phoneNumber))
        val duplicate = contacts + first.copy(id = "d", name = "Shared")
        assertNull(ContactsOrganizer.resolveContactByNumber("4155550142", duplicate))
        val log = RawCallLogRow("1", null, "4155550142", 1, 0L, 0L)
        val row = PhoneProviderMappers.mapCallLogs(listOf(log), duplicate, 0L).single()
        assertNull(row.contactId)
    }

    @Test
    fun yesterdayRespectsTheLocalMidnightAcrossClockChanges() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            fun local(timestamp: String) = java.time.LocalDateTime.parse(timestamp)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            fun group(now: String, then: String): String {
                val log = RawCallLogRow("1", null, "4155550142", 1, local(then), 0L)
                return PhoneProviderMappers.mapCallLogs(listOf(log), emptyList(), local(now)).single().groupLabel
            }
            assertEquals("Yesterday", group("2026-11-02T09:30", "2026-11-01T00:30"))
            assertEquals("Earlier", group("2026-03-09T09:30", "2026-03-07T23:30"))
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    // spec/app/phone/index.md, "Story: Give Alpha the call log"
    @Test
    fun deniedCallLogKeepsSearchOutOfEmptyStateAndOnlyOffersAllowOnce() {
        val provider = FakePhoneSystemProvider()
        val store = createStore(provider)
        store.updateSearch("Maya")
        store.refreshFromSystemProviders()
        val denied = store.uiState.value
        assertEquals(0, provider.callLogReads)
        assertEquals(RecentsNotice.ALLOW, recentsNotice(denied.recentsSource, false, "Maya", false))
        assertTrue(denied.acceptsRecentsAction(RecentsNotice.ALLOW, asked = false))
        assertFalse(denied.acceptsRecentsAction(RecentsNotice.ALLOW, asked = true))
        assertTrue(denied.acceptsRecentsAction(RecentsNotice.SETTINGS, asked = true))
        assertNull(PhoneContextBuilder.fromState(denied).metadata["recentCount"])
        store.selectTab(PhoneTab.KEYPAD)
        assertFalse(store.uiState.value.acceptsRecentsAction(RecentsNotice.ALLOW, asked = false))
        provider.perms = PhonePermissionsSnapshot(readCallLog = true)
        store.selectTab(PhoneTab.RECENTS)
        store.refreshFromSystemProviders(requireNotNull(store.uiState.value.providerRead))
        val empty = store.uiState.value
        assertFalse(empty.acceptsRecentsAction(RecentsNotice.SETTINGS, asked = true))
        assertEquals(RecentsNotice.NO_MATCHES, recentsNotice(empty.recentsSource, true, empty.searchQuery, false))
        assertEquals(RecentsNotice.EMPTY, recentsNotice(empty.recentsSource, true, "", false))
        assertEquals("0", PhoneContextBuilder.fromState(empty).metadata["recentCount"])
    }

    // spec/app/phone/index.md, "Story: See my recent calls"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun changingRecentsFilterRetiresOldOffersAndRenumbersOnlyMissedRows() = runTest {
        val rows = fixtureCallLogs().toMutableList()
        rows += rows.last().copy(id = "declined", direction = PhoneProviderMappers.mapCallDirection(PhoneProviderMappers.CALL_TYPE_REJECTED))
        val provider = FakePhoneSystemProvider(PhonePermissionsSnapshot(readCallLog = true), callLogsList = rows)
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        val assistant = Any()
        var rowBottom = 800f
        val mounts = PhoneScreenMounts({ rowBottom }, store::canOpenContactDraft)
        mounts.foregroundChanged(true)
        val actions = ScreenActions<Any, PhoneScreenFrame> { store.phoneScreenSurface(it, mounts) }
        fun frame(filters: Set<String> = setOf("All calls", "Missed")) = store.uiState.value.let {
            mounts.frame(it, allowsRecentRows = store.canUseRecentRows(it), visibleFilters = filters)
        }
        fun offer() = requireNotNull(actions.offer(assistant, frame()))
        val first = MountedRecentRow(rows.first().id, 1, { true }, { _, _ -> true })
        mounts.recentRow(first, DrawnRecentRow(first, true, RecentPanel.CLOSED, true))
        val expand = "Expand recent call in position 1"
        val old = offer().targets.single { it.label == expand }
        val missed = offer().targets.single { it.label == "Missed" }
        assertEquals(false, actions.perform(assistant, frame(setOf("All calls")), missed.id, ScreenInput.Press))
        val current = offer().targets.single { it.label == "Missed" }
        assertEquals(true, actions.perform(assistant, frame(), current.id, ScreenInput.Press))
        assertTrue(store.uiState.value.recents.isEmpty())
        store.refreshFromSystemProviders(requireNotNull(store.uiState.value.providerRead))
        assertEquals(listOf(rows[1]), store.uiState.value.recents)
        assertEquals("1", PhoneContextBuilder.fromState(store.uiState.value).metadata["recentCount"])
        assertTrue(offer().targets.none { it.label == expand })
        val moved = MountedRecentRow(rows[1].id, 1, { true }, { _, _ -> true })
        mounts.recentRow(moved, DrawnRecentRow(moved, true, RecentPanel.CLOSED, true))
        assertTrue(offer().targets.any { it.label == expand })
        assertEquals(false, actions.perform(assistant, frame(), old.id, ScreenInput.Press))
        val all = offer().targets.single { it.label == "All calls" }
        assertEquals(true, actions.perform(assistant, frame(), all.id, ScreenInput.Press))
        store.refreshFromSystemProviders(requireNotNull(store.uiState.value.providerRead))
        assertEquals(rows, store.uiState.value.recents)
        rows += List(58) { rows.first().copy(id = "earlier-$it") }
        store.refreshFromSystemProviders()
        val last = MountedRecentRow(rows.last().id, 61, { 800f <= it }, { _, _ -> true })
        mounts.recentRow(last, DrawnRecentRow(last, true, RecentPanel.CLOSED, true))
        val covered = offer().targets.single { it.label == "Expand recent call in position 61" }
        rowBottom = 799f
        assertEquals(false, actions.perform(assistant, frame(), covered.id, ScreenInput.Press))
        assertNull(store.uiState.value.expandedRecentId)
        assertTrue(offer().targets.none { it.label == covered.label })
        rowBottom = 800f
        val target = offer().targets.single { it.label == "Expand recent call in position 61" }
        val opening = async(start = CoroutineStart.UNDISPATCHED) { actions.perform(assistant, frame(), target.id, ScreenInput.Press) }
        assertEquals(rows.last().id, store.uiState.value.expandedRecentId)
        mounts.recentRow(last, DrawnRecentRow(last, true, RecentPanel.OPEN, true))
        assertEquals(true, opening.await())
        assertTrue(store.selectRecentsFilter(RecentsFilter.MISSED))
        rows.removeAt(1)
        store.refreshFromSystemProviders(requireNotNull(store.uiState.value.providerRead))
        val empty = store.uiState.value
        assertTrue(empty.recents.isEmpty())
        assertEquals(RecentsNotice.NO_MISSED, recentsNotice(empty.recentsSource, true, "", false, empty.recentsFilter))
        assertTrue(provider.placedNumbers.isEmpty())
    }

    // spec/app/phone/index.md, "Story: See my recent calls"
    @Test
    fun loadingAndFailedCallHistoryNeverClaimEmptyAndRetryReplacesRows() {
        val rows = fixtureCallLogs()
        val provider = FakePhoneSystemProvider(PhonePermissionsSnapshot(readCallLog = true), callLogsList = rows.toMutableList())
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        for (throws in listOf(false, true)) {
            assertEquals(rows, store.uiState.value.recents)
            store.toggleExpandedRecent(rows.first().id)
            val ticket = store.beginProviderRead()
            val loading = store.uiState.value
            assertTrue(loading.recents.isEmpty())
            assertNull(loading.expandedRecentId)
            assertEquals(RecentsNotice.LOADING, recentsNotice(loading.recentsSource, false, "", false))
            assertNull(PhoneContextBuilder.fromState(loading).metadata["recentCount"])
            provider.readCalls = { if (throws) throw SecurityException("Cursor failed") else null }
            store.refreshFromSystemProviders(ticket)
            val failed = store.uiState.value
            assertTrue(failed.recents.isEmpty())
            assertTrue(failed.acceptsRecentsAction(RecentsNotice.RETRY, asked = false))
            assertEquals(RecentsNotice.RETRY, recentsNotice(failed.recentsSource, true, "Maya", false))
            assertNull(PhoneContextBuilder.fromState(failed).metadata["recentCount"])
            provider.readCalls = null
            store.refreshFromSystemProviders()
            assertEquals(rows, store.uiState.value.recents)
            assertNull(recentsNotice(store.uiState.value.recentsSource, true, "", true))
        }
    }

    @Test
    fun olderHistoryCannotReturnAfterRetryTabSwitchPauseOrRevocation() {
        val rows = fixtureCallLogs()
        for (change in listOf("retry", "tab", "pause", "revoke")) {
            val provider = FakePhoneSystemProvider(PhonePermissionsSnapshot(readCallLog = true))
            val store = createStore(provider)
            provider.readCalls = {
                provider.readCalls = null
                when (change) {
                    "retry" -> store.refreshFromSystemProviders()
                    "tab" -> {
                        store.selectTab(PhoneTab.KEYPAD)
                        store.selectTab(PhoneTab.RECENTS)
                    }
                    "pause" -> store.leavePhone()
                    "revoke" -> provider.perms = PhonePermissionsSnapshot()
                }
                rows
            }
            store.refreshFromSystemProviders()
            val after = store.uiState.value
            assertTrue(change, after.recents.isEmpty())
            assertEquals(change, when (change) {
                "retry" -> PhoneDataSource.SYSTEM_PROVIDER
                "revoke" -> PhoneDataSource.PERMISSION_REQUIRED
                else -> PhoneDataSource.LOADING
            }, after.recentsSource)
            if (change == "pause") assertNull(after.providerRead)
            if (change == "tab") {
                store.refreshFromSystemProviders(requireNotNull(after.providerRead))
                assertEquals(PhoneDataSource.SYSTEM_PROVIDER, store.uiState.value.recentsSource)
            }
        }
    }

    @Test
    fun revokedPermissionsHideProviderRowsBeforeTheNextScan() {
        val person = ContactEntry("a", "Private", "+1 415 555 0142")
        val provider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true, readCallLog = true),
            contactsList = mutableListOf(person),
        )
        val store = createStore(systemProvider = provider)
        store.refreshFromSystemProviders()
        store.openContactDetail(person)
        provider.perms = PhonePermissionsSnapshot()
        store.discardRevokedRows()
        assertTrue(store.uiState.value.contacts.isEmpty())
        assertNull(store.uiState.value.contactDetail)
        assertEquals(PhoneDataSource.PERMISSION_REQUIRED, store.uiState.value.contactsSource)
        assertEquals(PhoneDataSource.PERMISSION_REQUIRED, store.uiState.value.recentsSource)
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun namedSearchTabsAndDraftsFollowTheForegroundWithoutWritingContactsOrDialing() = runTest {
        val existing = ContactEntry(id = "system-fixture", name = "Fixture Contact", phoneNumber = "4155550101", isFavorite = true)
        val systemContacts = mutableListOf(existing)
        val matchedCall = CallLogEntry(
            id = "matched", contactId = existing.id, displayName = existing.name, phoneNumber = existing.phoneNumber,
            direction = CallDirection.INCOMING, groupLabel = "Today", timeLabel = "09:30",
        )
        val unmatchedCall = matchedCall.copy(id = "unmatched", contactId = null, displayName = null, phoneNumber = "4155550102", groupLabel = "Yesterday")
        val otherToday = matchedCall.copy(id = "other-today", contactId = null, displayName = null, phoneNumber = "4155550103")
        val granted = PhonePermissionsSnapshot(readContacts = true, writeContacts = true, readCallLog = true, callPhone = true)
        val provider = FakePhoneSystemProvider(
            perms = granted,
            contactsList = systemContacts,
            callLogsList = mutableListOf(matchedCall, unmatchedCall, otherToday),
        )
        var recentLookups = 0
        val store = createStore(provider, onRecentLookup = { recentLookups += 1 })
        store.refreshFromSystemProviders()
        val assistant = Any()
        var rowBottom = 800f
        val mounts = PhoneScreenMounts({ rowBottom }, store::canOpenContactDraft)
        mounts.foregroundChanged(true)
        val searchView = SearchPillView()
        mounts.searchPills.placed(searchView.mount, true)
        val actions = ScreenActions<Any, PhoneScreenFrame> { store.phoneScreenSurface(it, mounts) }
        fun frame() = store.uiState.value.let {
            mounts.frame(it, allowsRecentRows = store.canUseRecentRows(it), allowsContactRows = store.canReadContactRows(it))
        }
        fun offer() = actions.offer(assistant, frame())
        suspend fun perform(id: String, input: ScreenInput) = requireNotNull(actions.perform(assistant, frame(), id, input))
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id
        fun currentDraft() = requireNotNull(store.uiState.value.newContactDraft)
        fun mountDraft() = ContactDraftView(currentDraft().visit).also { mounts.contactDraft(it.drawn(currentDraft())) }
        fun drawDetail(visit: Long, body: Boolean = true) = mounts.contactDetail(visit, DrawnContactDetail(visit, true, body))

        val recents = requireNotNull(offer())
        val search = "Search contacts & places"
        assertEquals("phone-recents", recents.layer)
        assertEquals(
            setOf(
                search to "field",
                "Recents" to "button",
                "Contacts" to "button",
                "Keypad" to "button",
                "Voicemail" to "button",
            ),
            recents.targets.map { it.label to it.role }.toSet(),
        )
        var openPanelDrawn = false
        val firstRow = MountedRecentRow(matchedCall.id, 1, { true }, { panel, _ -> panel == RecentPanel.CLOSED || openPanelDrawn })
        val laterRow = MountedRecentRow(unmatchedCall.id, 3, { true }, { _, _ -> true })
        val firstClosed = DrawnRecentRow(firstRow, true, RecentPanel.CLOSED, true)
        val laterClosed = DrawnRecentRow(laterRow, true, RecentPanel.CLOSED, true)
        val expandFirst = "Expand recent call in position 1"
        val expandLater = "Expand recent call in position 3"
        val collapseFirst = "Collapse recent call in position 1"
        mounts.recentRow(firstRow, firstClosed)
        mounts.recentRow(laterRow, laterClosed)
        val positioned = requireNotNull(offer())
        assertEquals(listOf(expandFirst, expandLater), positioned.targets.map { it.label }.filter { it.startsWith("Expand") })
        val wireLabels = positioned.targets.joinToString(" ") { it.label }
        assertTrue(listOf(existing.name, existing.phoneNumber, matchedCall.id, unmatchedCall.id, matchedCall.timeLabel)
            .none(wireLabels::contains))
        mounts.recentRow(laterRow, laterClosed.copy(headlineVisible = false))
        assertFalse(perform(positioned.id(expandLater), ScreenInput.Press))
        assertTrue(requireNotNull(offer()).targets.none { it.label == expandLater })

        val offered = requireNotNull(offer())
        provider.perms = granted.copy(readCallLog = false)
        assertFalse(perform(offered.id(expandFirst), ScreenInput.Press))
        assertTrue(requireNotNull(offer()).targets.none { it.label == expandFirst })
        provider.perms = granted
        val expanding = async(start = CoroutineStart.UNDISPATCHED) {
            perform(requireNotNull(offer()).id(expandFirst), ScreenInput.Press)
        }
        assertEquals(matchedCall.id, store.uiState.value.expandedRecentId)
        runCurrent()
        assertFalse(expanding.isCompleted)
        val firstOpen = firstClosed.copy(panel = RecentPanel.OPEN)
        mounts.recentRow(firstRow, firstOpen.copy(panelDrawn = false))
        runCurrent()
        assertFalse(expanding.isCompleted)
        openPanelDrawn = true
        mounts.recentRow(firstRow, firstOpen)
        runCurrent()
        assertTrue("Expansion waits for and settles on the drawn panel", expanding.isCompleted)
        assertTrue(expanding.await())
        val expandedRecent = requireNotNull(offer())
        assertTrue(expandedRecent.targets.any { it.label == collapseFirst })
        assertTrue(expandedRecent.targets.none { it.label == expandFirst })

        val collapsing = async(start = CoroutineStart.UNDISPATCHED) { perform(expandedRecent.id(collapseFirst), ScreenInput.Press) }
        assertNull(store.uiState.value.expandedRecentId)
        runCurrent()
        assertFalse(collapsing.isCompleted)
        mounts.recentRow(firstRow, firstClosed)
        runCurrent()
        assertTrue("Collapse settles after the panel is removed", collapsing.isCompleted)
        assertTrue(collapsing.await())
        val exact = requireNotNull(offer())
        val competing = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), exact.id(expandFirst), ScreenInput.Press)
        }
        assertEquals(matchedCall.id, store.uiState.value.expandedRecentId)
        store.toggleExpandedRecent(matchedCall.id)
        store.toggleExpandedRecent(matchedCall.id)
        mounts.recentRow(firstRow, firstOpen)
        runCurrent()
        assertTrue("The owner's intervening changes retire the earlier expansion", competing.isCompleted)
        assertNull(competing.await())
        store.toggleExpandedRecent(matchedCall.id)
        mounts.recentRow(firstRow, firstClosed)
        val beforeLeaving = requireNotNull(offer())
        val leaving = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), beforeLeaving.id(expandFirst), ScreenInput.Press)
        }
        assertEquals(matchedCall.id, store.uiState.value.expandedRecentId)
        mounts.foregroundChanged(false)
        mounts.foregroundChanged(true)
        mounts.recentRow(firstRow, firstOpen)
        runCurrent()
        assertTrue("Returning to Phone retires the previous foreground receipt", leaving.isCompleted)
        assertNull(leaving.await())
        store.toggleExpandedRecent(matchedCall.id)
        mounts.recentRow(firstRow, null)
        mounts.recentRow(laterRow, null)
        assertEquals(1, provider.callLogReads)
        assertEquals(0, recentLookups)
        assertTrue(provider.placedNumbers.isEmpty())

        val mounted = MountedRecentContact(RecentContactTarget(matchedCall.id, existing.id)) { 800f <= it }
        val matched = "Contact"
        store.toggleExpandedRecent(matchedCall.id)
        assertTrue(requireNotNull(offer()).targets.none { it.label == matched })
        mounts.recentContact(mounted, true)
        val behindDock = requireNotNull(offer()).id(matched)
        rowBottom = 799f
        assertFalse(perform(behindDock, ScreenInput.Press))
        assertNull(store.uiState.value.contactDetail)
        rowBottom = 800f
        val clipped = requireNotNull(offer()).id(matched)
        mounts.recentContact(mounted, false)
        assertFalse(perform(clipped, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).targets.none { it.label == matched })
        mounts.recentContact(mounted, true)
        val replaced = requireNotNull(offer()).id(matched)
        store.toggleExpandedRecent(unmatchedCall.id)
        assertFalse(perform(replaced, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).targets.none { it.label == matched })
        store.toggleExpandedRecent(matchedCall.id)
        val remounted = MountedRecentContact(mounted.target) { true }
        mounts.recentContact(remounted, true)
        mounts.recentContact(mounted, false)
        val expanded = requireNotNull(offer())
        assertEquals(setOf(search, "Recents", "Contacts", "Keypad", "Voicemail", matched), expanded.targets.map { it.label }.toSet())
        val opening = async { perform(expanded.id(matched), ScreenInput.Press) }
        val opened = requireNotNull(store.uiState.first { it.contactDetail != null }.contactDetail)
        assertEquals(existing, opened.contact)
        val published = PhoneContextBuilder.fromState(store.uiState.value)
        assertEquals("Contact details", published.summary)
        val publishedWire = published.toBoundedSnapshotJson()
        assertTrue(listOf(existing.name, existing.id, existing.phoneNumber, "favorite").none(publishedWire::contains))
        assertNull(offer())
        assertFalse(opening.isCompleted)
        drawDetail(opened.visit + 1)
        assertFalse(opening.isCompleted)
        drawDetail(opened.visit)
        assertTrue(opening.await())
        val openedDetail = requireNotNull(offer())
        assertEquals("phone-contact-details", openedDetail.layer)
        assertTrue(store.closeContactDetail(opened.visit))
        mounts.contactDetail(opened.visit, null)
        store.toggleExpandedRecent(matchedCall.id)
        mounts.recentContact(remounted, false)
        val returned = requireNotNull(offer())
        assertEquals(recents.layer, returned.layer)
        assertEquals(false, actions.perform(Any(), frame(), returned.id(search), ScreenInput.Fill("Maya")))
        checkDrawnSearch(store, mounts, searchView, ::offer) { id, input -> actions.perform(assistant, frame(), id, input) }
        val contacts = requireNotNull(offer())
        assertEquals("phone-contacts", contacts.layer)
        val contact = store.uiState.value.contacts.first()
        val localBefore = store.uiState.value
        store.openContactDetail(contact)
        val firstVisit = requireNotNull(store.uiState.value.contactDetail).visit
        assertNull(offer())
        drawDetail(firstVisit)
        val firstDetail = requireNotNull(offer())
        assertEquals("phone-contact-details", firstDetail.layer)
        assertEquals(listOf("Close contact details" to "button"), firstDetail.targets.map { it.label to it.role })
        assertTrue(store.closeContactDetail(firstVisit))
        mounts.contactDetail(firstVisit, null)
        store.openContactDetail(contact)
        val reopened = requireNotNull(store.uiState.value.contactDetail).visit
        assertFalse(reopened == firstVisit)
        drawDetail(reopened)
        assertFalse(perform(firstDetail.id("Close contact details"), ScreenInput.Press))
        val currentDetail = requireNotNull(offer())
        val closing = async { perform(currentDetail.id("Close contact details"), ScreenInput.Press) }
        store.uiState.first { it.contactDetail == null }
        assertNull(offer())
        assertFalse(closing.isCompleted)
        mounts.contactDetail(reopened, null)
        assertTrue(closing.await())
        assertEquals(localBefore, store.uiState.value)
        assertFalse(perform(contacts.id("Keypad"), ScreenInput.Press))

        checkContactRowNavigation(store, mounts, provider, offer = { offer() }) { perform(it, ScreenInput.Press) }

        val ordinaryContacts = requireNotNull(offer())
        assertTrue(perform(ordinaryContacts.id("New contact"), ScreenInput.Press))
        val draftView = mountDraft()
        val draft = requireNotNull(offer())
        val label = "Label (optional)"
        val draftControls = setOf("Name" to "field", "Phone" to "field", label to "field", "Cancel" to "button")
        assertEquals("phone-new-contact", draft.layer)
        assertEquals(draftControls, draft.targets.map { it.label to it.role }.toSet())
        assertFalse(perform(ordinaryContacts.id("Keypad"), ScreenInput.Press))
        assertFalse(perform(draft.id("Name"), ScreenInput.Press))

        suspend fun fillDrawn(id: String, value: String) {
            val filling = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(assistant, frame(), id, ScreenInput.Fill(value))
            }
            assertFalse(filling.isCompleted)
            assertNull(offer())
            mounts.contactDraft(draftView.drawn(currentDraft()))
            runCurrent()
            assertTrue(filling.isCompleted)
            assertEquals(true, filling.await())
        }

        fillDrawn(draft.id("Name"), "Nova Fixture")
        val named = requireNotNull(offer())
        assertFalse(perform(draft.id("Cancel"), ScreenInput.Press))
        fillDrawn(named.id("Phone"), "+1 (415) 555-0102")
        val numbered = requireNotNull(offer())
        assertFalse(perform(numbered.id(label), ScreenInput.Press))
        assertFalse(perform(numbered.id(label), ScreenInput.Fill("Work\nMobile")))
        fillDrawn(numbered.id(label), "After hours")
        val filled = currentDraft()
        assertEquals(Triple("Nova Fixture", "+1 (415) 555-0102", "After hours"), Triple(filled.name, filled.phone, filled.label))
        val sameValue = requireNotNull(offer()).id(label)
        val repeating = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), sameValue, ScreenInput.Fill("After hours"))
        }
        runCurrent()
        assertTrue(repeating.isCompleted)
        assertEquals(true, repeating.await())

        val beforeOwnerRevert = requireNotNull(offer()).id(label)
        val redraw = async(start = CoroutineStart.UNDISPATCHED) {
            store.uiState.first { it.newContactDraft !== filled }
        }
        store.updateNewContactDraft(filled.visit, NewContactField.LABEL, "Temporary owner edit")
        store.updateNewContactDraft(filled.visit, NewContactField.LABEL, "After hours")
        val restored = currentDraft()
        runCurrent()
        assertTrue(redraw.isCompleted)
        assertTrue(redraw.await().newContactDraft === restored)
        mounts.contactDraft(draftView.drawn(restored))
        assertFalse(perform(beforeOwnerRevert, ScreenInput.Fill("Stale owner draft")))
        val beforeClipping = requireNotNull(offer())
        assertEquals(draftControls, beforeClipping.targets.map { it.label to it.role }.toSet())
        draftView.clippedFields = setOf(NewContactField.LABEL)
        assertFalse(perform(beforeClipping.id(label), ScreenInput.Fill("Clipped")))
        mounts.contactDraft(draftView.drawn(restored))
        assertEquals(draftControls - (label to "field"), requireNotNull(offer()).targets.map { it.label to it.role }.toSet())
        assertEquals("After hours", currentDraft().label)

        draftView.clippedFields = emptySet()
        mounts.contactDraft(draftView.drawn(restored))
        val editableLabel = requireNotNull(offer()).id(label)
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), editableLabel, ScreenInput.Fill("Pending label"))
        }
        assertFalse(interrupted.isCompleted)
        assertEquals("Pending label", currentDraft().label)
        store.updateNewContactDraft(restored.visit, NewContactField.NAME, "Owner edit")
        val ownerDraft = currentDraft()
        mounts.contactDraft(draftView.drawn(ownerDraft))
        runCurrent()
        assertTrue(interrupted.isCompleted)
        assertNull(interrupted.await())
        val ownerValues = Triple("Owner edit", "+1 (415) 555-0102", "Pending label")
        assertEquals(ownerValues, Triple(ownerDraft.name, ownerDraft.phone, ownerDraft.label))
        val ownerOffer = requireNotNull(offer())
        assertEquals(draftControls, ownerOffer.targets.map { it.label to it.role }.toSet())
        val publishedDraft = PhoneContextBuilder.fromState(store.uiState.value).toBoundedSnapshotJson()
        assertTrue(listOf(ownerValues.first, ownerValues.second, ownerValues.third).none(publishedDraft::contains))
        assertTrue(perform(ownerOffer.id("Cancel"), ScreenInput.Press))
        mounts.retireContactDraft(draftView.mount)
        assertNull(store.uiState.value.newContactDraft)

        assertTrue(perform(requireNotNull(offer()).id("New contact"), ScreenInput.Press))
        val blankView = mountDraft()
        val blank = currentDraft()
        val oldBlankOffer = requireNotNull(offer())
        assertEquals(Triple("", "", ""), Triple(blank.name, blank.phone, blank.label))
        assertTrue(store.closeNewContactDraft(blank.visit))
        mounts.retireContactDraft(blankView.mount)
        assertTrue(store.openNewContactDraft())
        val reopenedView = mountDraft()
        mounts.retireContactDraft(blankView.mount)
        assertFalse(perform(oldBlankOffer.id(label), ScreenInput.Fill("Old draft")))
        assertEquals("", store.uiState.value.newContactDraft?.label)
        assertTrue(perform(requireNotNull(offer()).id("Cancel"), ScreenInput.Press))
        mounts.retireContactDraft(reopenedView.mount)

        assertTrue(perform(requireNotNull(offer()).id("Keypad"), ScreenInput.Press))
        val keypad = requireNotNull(offer())
        val tabs = setOf("Recents", "Contacts", "Keypad", "Voicemail")
        val keys = ('0'..'9').map(Char::toString).toSet() + setOf("*", "#")
        assertEquals("phone-keypad", keypad.layer)
        assertEquals((tabs + keys).map { it to "button" }.toSet(), keypad.targets.map { it.label to it.role }.toSet())
        assertFalse(perform(keypad.id("Recents"), ScreenInput.Fill("123")))
        assertTrue(perform(keypad.id("2"), ScreenInput.Press))
        assertFalse(perform(keypad.id("#"), ScreenInput.Press))
        val nonempty = requireNotNull(offer())
        assertEquals(tabs + keys + "Backspace", nonempty.targets.map { it.label }.toSet())
        assertTrue(perform(nonempty.id("*"), ScreenInput.Press))
        assertTrue(perform(requireNotNull(offer()).id("#"), ScreenInput.Press))
        assertEquals("2*#", store.uiState.value.dialInput)
        assertTrue(perform(requireNotNull(offer()).id("Backspace"), ScreenInput.Press))
        assertEquals("2*", store.uiState.value.dialInput)

        val prefix = "2".repeat(39)
        assertTrue(store.prefillDialFromIntent(prefix))
        assertTrue(perform(requireNotNull(offer()).id("#"), ScreenInput.Press))
        assertEquals(prefix + "#", store.uiState.value.dialInput)
        val full = requireNotNull(offer())
        assertEquals(tabs + "Backspace", full.targets.map { it.label }.toSet())
        assertTrue(perform(full.id("Backspace"), ScreenInput.Press))
        assertEquals(prefix, store.uiState.value.dialInput)
        val changed = requireNotNull(offer())
        assertEquals(tabs + keys + "Backspace", changed.targets.map { it.label }.toSet())
        actions.invalidate()
        assertFalse(perform(changed.id("Recents"), ScreenInput.Press))
        store.clearDial()
        assertTrue(perform(requireNotNull(offer()).id("Recents"), ScreenInput.Press))
        assertEquals(PhoneTab.RECENTS, store.uiState.value.selectedTab)
        assertEquals("", store.uiState.value.dialInput)
        assertEquals(listOf(existing), systemContacts)
        assertEquals(listOf(existing), store.uiState.value.contacts)
        assertTrue(provider.placedNumbers.isEmpty())

        systemContacts += List(60) { existing.copy(id = "earlier-$it", name = "Adams $it") }
        store.selectTab(PhoneTab.CONTACTS)
        store.refreshFromSystemProviders()
        val source = MountedContactRow(PositionedContact(existing, ContactRowPosition(ContactRowSection.CONTACTS, 61))) { 800f <= it }
        mounts.contactRow(source, true)
        val obscured = requireNotNull(offer()).id("Open contact in position 61")
        rowBottom = 799f
        assertFalse(perform(obscured, ScreenInput.Press))
        assertNull(store.uiState.value.contactDetail)
        rowBottom = 800f
        val target = requireNotNull(offer()).id("Open contact in position 61")
        val openingContact = async(start = CoroutineStart.UNDISPATCHED) { perform(target, ScreenInput.Press) }
        val detail = requireNotNull(store.uiState.value.contactDetail)
        assertEquals(existing, detail.contact)
        drawDetail(detail.visit)
        assertTrue(openingContact.await())
        assertTrue(provider.placedNumbers.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.checkDrawnSearch(
        store: PhoneStore,
        mounts: PhoneScreenMounts,
        view: SearchPillView,
        offer: () -> ScreenActions.Offer?,
        perform: suspend (String, ScreenInput) -> Boolean?,
    ) {
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id
        fun current() = requireNotNull(offer())
        fun draw(text: String, clearVisible: Boolean = text.isNotEmpty()) {
            view.drawing = SearchPillDrawing(text, clearVisible, emptyHintVisible = text.isEmpty())
            current()
        }
        suspend fun settle(label: String, input: ScreenInput, written: String) {
            val id = current().id(label)
            val filling = async(start = CoroutineStart.UNDISPATCHED) { perform(id, input) }
            assertEquals(written, store.uiState.value.searchQuery)
            assertFalse(filling.isCompleted)
            assertTrue(current().targets.none { it.label == PHONE_SEARCH_LABEL || it.label == CLEAR_SEARCH_LABEL })
            draw(written)
            runCurrent()
            assertTrue(filling.isCompleted)
            assertEquals(true, filling.await())
        }

        val returned = current()
        assertEquals(false, perform(returned.id(PHONE_SEARCH_LABEL), ScreenInput.Press))
        assertEquals(false, perform(returned.id(PHONE_SEARCH_LABEL), ScreenInput.Fill("Maya\nLin")))
        settle(PHONE_SEARCH_LABEL, ScreenInput.Fill("Maya"), "Maya")
        assertEquals(false, perform(returned.id("Contacts"), ScreenInput.Press))
        draw("Maya", clearVisible = false)
        assertTrue(current().targets.none { it.label == CLEAR_SEARCH_LABEL })
        assertEquals(true, perform(current().id(PHONE_SEARCH_LABEL), ScreenInput.Fill("Maya")))

        val clipped = current().id(PHONE_SEARCH_LABEL)
        view.drawing = null
        assertEquals(false, perform(clipped, ScreenInput.Fill("Hidden field")))
        assertEquals("Maya", store.uiState.value.searchQuery)
        draw("Maya")

        val changing = current().id(PHONE_SEARCH_LABEL)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { perform(changing, ScreenInput.Fill("Pending filter")) }
        assertEquals("Pending filter", store.uiState.value.searchQuery)
        assertFalse(pending.isCompleted)
        mounts.foregroundChanged(false)
        mounts.foregroundChanged(true)
        draw("Pending filter")
        runCurrent()
        assertTrue(pending.isCompleted)
        assertNull(pending.await())

        settle(CLEAR_SEARCH_LABEL, ScreenInput.Press, "")
        assertTrue(current().targets.none { it.label == CLEAR_SEARCH_LABEL })
        settle(PHONE_SEARCH_LABEL, ScreenInput.Fill("Maya"), "Maya")
        val filtered = current()
        assertEquals(true, perform(filtered.id("Contacts"), ScreenInput.Press))
        assertEquals(PhoneTab.CONTACTS, store.uiState.value.selectedTab)
        assertEquals(false, perform(filtered.id(CLEAR_SEARCH_LABEL), ScreenInput.Press))
        settle(CLEAR_SEARCH_LABEL, ScreenInput.Press, "")
        assertTrue(current().targets.none { it.label == CLEAR_SEARCH_LABEL })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.checkContactRowNavigation(
        store: PhoneStore,
        mounts: PhoneScreenMounts,
        provider: FakePhoneSystemProvider,
        offer: () -> ScreenActions.Offer?,
        press: suspend (String) -> Boolean,
    ) {
        val existing = store.uiState.value.contacts.single()
        val granted = provider.perms
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id
        val ordinary = MountedContactRow(PositionedContact(existing, ContactRowPosition(ContactRowSection.CONTACTS, 1))) { true }
        val favorite = MountedContactRow(PositionedContact(existing, ContactRowPosition(ContactRowSection.FAVORITES, 1))) { true }
        val ordinaryOpen = "Open contact in position 1"
        val favoriteOpen = "Open favorite contact in position 1"
        mounts.contactRow(ordinary, true)
        mounts.contactRow(favorite, true)
        val twoSections = requireNotNull(offer())
        assertEquals(setOf(ordinaryOpen, favoriteOpen), twoSections.targets.map { it.label }.filter { it.startsWith("Open") }.toSet())
        provider.perms = granted.copy(readContacts = false)
        assertFalse(press(twoSections.id(favoriteOpen)))
        assertTrue(requireNotNull(offer()).targets.none { it.label.startsWith("Open") })
        provider.perms = granted

        suspend fun visitContact(label: String, source: MountedContactRow) {
            val chosen = requireNotNull(offer()).id(label)
            val showing = async(start = CoroutineStart.UNDISPATCHED) { press(chosen) }
            val detail = requireNotNull(store.uiState.value.contactDetail)
            assertEquals(existing, detail.contact)
            assertNull(offer())
            mounts.contactDetail(detail.visit, DrawnContactDetail(detail.visit, closeVisible = true, bodyVisible = false))
            runCurrent()
            assertFalse("A drawn close control alone does not confirm the contact body", showing.isCompleted)
            mounts.contactDetail(detail.visit, DrawnContactDetail(detail.visit, closeVisible = true, bodyVisible = true))
            runCurrent()
            assertTrue(showing.isCompleted)
            assertTrue(showing.await())
            val shown = requireNotNull(offer())
            assertEquals(listOf("Close contact details"), shown.targets.map { it.label })

            mounts.contactRow(source, false)
            val closed = async(start = CoroutineStart.UNDISPATCHED) { press(shown.id("Close contact details")) }
            assertNull(store.uiState.value.contactDetail)
            runCurrent()
            assertFalse(closed.isCompleted)
            mounts.contactDetail(detail.visit, null)
            runCurrent()
            assertFalse("The duplicate in the other section does not confirm the originating row", closed.isCompleted)
            mounts.contactRow(source, true)
            runCurrent()
            assertTrue(closed.isCompleted)
            assertTrue(closed.await())
        }

        visitContact(ordinaryOpen, ordinary)
        visitContact(favoriteOpen, favorite)
        store.updateSearch(existing.name)
        val searchResults = requireNotNull(offer())
        assertTrue(searchResults.targets.any { it.label == ordinaryOpen })
        assertTrue(searchResults.targets.none { it.label == favoriteOpen })
        store.updateSearch("")
        mounts.contactRow(ordinary, false)
        mounts.contactRow(favorite, false)
        assertEquals(1, provider.contactReads)
        assertTrue(provider.placedNumbers.isEmpty())
        assertTrue(provider.starredMutations.isEmpty())
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun contactDraftShortcutsConfirmTheirMountedPrefillWithoutSavingOrCalling() = runTest {
        val contacts = fixtureContacts()
        val recents = fixtureCallLogs()
        val unmatched = recents.single { it.contactId == null }
        val systemContacts = contacts.toMutableList()
        val systemRecents = recents.toMutableList()
        val granted = PhonePermissionsSnapshot(readContacts = true, writeContacts = true, readCallLog = true, callPhone = true)
        val provider = FakePhoneSystemProvider(granted, systemContacts, systemRecents)
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        val assistant = Any()
        var rowBottom = 800f
        val mounts = PhoneScreenMounts({ rowBottom }, store::canOpenContactDraft)
        val actions = ScreenActions<Any, PhoneScreenFrame> { store.phoneScreenSurface(it, mounts) }
        fun frame() = mounts.frame(store.uiState.value)
        fun offer() = actions.offer(assistant, frame())
        fun id(label: String) = requireNotNull(offer()).targets.single { it.label == label && it.role == "button" }.id
        suspend fun press(id: String) = requireNotNull(actions.perform(assistant, frame(), id, ScreenInput.Press))
        fun assertUnchangedProviders() {
            assertEquals(contacts, systemContacts)
            assertEquals(recents, systemRecents)
            assertEquals(contacts, store.uiState.value.contacts)
            assertTrue(store.uiState.value.recents.isEmpty())
            assertTrue(provider.placedNumbers.isEmpty())
            assertNull(store.uiState.value.activeCall)
        }

        suspend fun confirmAndCancel(label: String, source: MountedContactDraftSource, expectedPhone: String) {
            val opening = async(start = CoroutineStart.UNDISPATCHED) { press(id(label)) }
            val draft = requireNotNull(store.uiState.first { it.newContactDraft != null }.newContactDraft)
            assertEquals(PhoneTab.CONTACTS, store.uiState.value.selectedTab)
            assertEquals(Triple("", expectedPhone, ""), Triple(draft.name, draft.phone, draft.label))
            mounts.contactDraftSource(source, false)
            assertNull(offer())
            assertFalse(opening.isCompleted)
            val draftView = ContactDraftView(draft.visit)
            mounts.contactDraft(draftView.drawn(draft.copy(phone = "other")))
            runCurrent()
            assertNull(offer())
            assertFalse(opening.isCompleted)
            draftView.clippedFields = setOf(NewContactField.PHONE)
            mounts.contactDraft(draftView.drawn(draft))
            runCurrent()
            assertFalse(opening.isCompleted)
            draftView.clippedFields = emptySet()
            mounts.contactDraft(draftView.drawn(draft))
            assertTrue(opening.await())
            val editor = requireNotNull(offer())
            assertEquals("phone-new-contact", editor.layer)
            assertEquals(
                setOf("Name" to "field", "Phone" to "field", "Label (optional)" to "field", "Cancel" to "button"),
                editor.targets.map { it.label to it.role }.toSet(),
            )
            val published = PhoneContextBuilder.fromState(store.uiState.value).toBoundedSnapshotJson()
            assertTrue(listOf(expectedPhone, expectedPhone.filter(Char::isDigit)).none(published::contains))
            assertTrue(press(editor.targets.single { it.label == "Cancel" }.id))
            assertNull(store.uiState.value.newContactDraft)
            assertNull(offer())
            mounts.retireContactDraft(draftView.mount)
            assertEquals("phone-contacts", requireNotNull(offer()).layer)
            assertUnchangedProviders()
        }

        store.prefillDialFromIntent("4155550103")
        val keypad = MountedContactDraftSource(ContactDraftSource.Keypad("4155550103")) { true }
        assertTrue(requireNotNull(offer()).targets.none { it.label == "Add to contacts" })
        mounts.contactDraftSource(keypad, true)
        val clipped = id("Add to contacts")
        mounts.contactDraftSource(keypad, false)
        assertFalse(press(clipped))
        mounts.contactDraftSource(keypad, true)
        val originalNumber = id("Add to contacts")
        store.prefillDialFromIntent("4155550104")
        assertFalse(press(originalNumber))
        assertTrue(requireNotNull(offer()).targets.none { it.label == "Add to contacts" })
        assertNull(store.uiState.value.newContactDraft)
        val currentKeypad = MountedContactDraftSource(ContactDraftSource.Keypad("4155550104")) { true }
        mounts.contactDraftSource(currentKeypad, true)
        confirmAndCancel("Add to contacts", currentKeypad, "(415) 555-0104")

        store.selectTab(PhoneTab.RECENTS)
        store.refreshFromSystemProviders(requireNotNull(store.uiState.value.providerRead))
        val recent = ContactDraftSource.Recent(unmatched.id, unmatched.phoneNumber)
        store.toggleExpandedRecent(unmatched.id)
        val firstRow = MountedContactDraftSource(recent) { true }
        mounts.contactDraftSource(firstRow, true)
        val firstSave = id("Save")
        store.toggleExpandedRecent(unmatched.id)
        mounts.contactDraftSource(firstRow, false)
        store.toggleExpandedRecent(unmatched.id)
        val reopenedRow = MountedContactDraftSource(recent) { 800f <= it }
        mounts.contactDraftSource(reopenedRow, true)
        mounts.contactDraftSource(firstRow, false)
        assertFalse(press(firstSave))
        val covered = id("Save")
        rowBottom = 799f
        assertFalse(press(covered))
        assertNull(store.uiState.value.newContactDraft)
        rowBottom = 800f
        val beforeRevocation = id("Save")
        provider.perms = granted.copy(readCallLog = false)
        assertFalse(press(beforeRevocation))
        assertTrue(offer()?.targets.orEmpty().none { it.label == "Save" })
        store.refreshFromSystemProviders()
        assertTrue(offer()?.targets.orEmpty().none { it.label == "Save" })
        assertNull(store.uiState.value.newContactDraft)
        assertUnchangedProviders()
        mounts.contactDraftSource(reopenedRow, false)
        provider.perms = granted
        store.refreshFromSystemProviders()
        assertNull(store.uiState.value.expandedRecentId)
        store.toggleExpandedRecent(unmatched.id)
        val currentRow = MountedContactDraftSource(recent) { true }
        mounts.contactDraftSource(currentRow, true)
        confirmAndCancel("Save", currentRow, "(415) 890-2410")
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

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    @Test
    fun neitherFormattingNorCallPlacementCanTurnAnUnsupportedAddressIntoADifferentNumber() {
        val provider = FakePhoneSystemProvider(placeOutcome = CallPlaceOutcome.TELECOM_PLACED)
        val store = createStore(provider)
        store.prefillDialFromIntent("5550101")
        for (raw in listOf("41555501 ext. 23", "555;123", "555/123", "555+123", "1".repeat(41))) {
            val shown = T9DialMatcher.formatDialNumber(raw)
            assertEquals(raw, shown)
            store.startCall(shown, "Ada")
            assertEquals("5550101", store.uiState.value.dialInput)
            assertNotNull(store.uiState.value.phoneStatusMessage)
        }
        assertTrue(provider.placedNumbers.isEmpty())
        store.startCall("(415) 555-0123", "Ada")
        assertEquals(listOf("4155550123"), provider.placedNumbers)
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
        val otherArea = ContactEntry("44", "Another person", "(650) 555-0101")
        assertNull(ContactsOrganizer.resolveContactByNumber(otherArea.phoneNumber, contacts))
        assertEquals(otherArea, ContactsOrganizer.resolveContactByNumber("+16505550101", contacts + otherArea))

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

    // spec/app/phone/index.md, "Only the newest read of the log is shown, with what Android says about access"; spec/app/phone/index.md, "Tapping a keypad contact hands over the contact's full number"
    @Test
    fun everyNumberOfAContactNamesItsCallsVoicemailsAndKeypadMatch() {
        val contacts = PhoneProviderMappers.mapContacts(
            listOf(
                RawContactPhoneRow("42", "Ada Lovelace", "4155550101", PhoneProviderMappers.PHONE_TYPE_MOBILE),
                RawContactPhoneRow("42", "Ada Lovelace", "6505550202", PhoneProviderMappers.PHONE_TYPE_WORK),
                RawContactPhoneRow("42", "Ada Lovelace", "+16505550202", PhoneProviderMappers.PHONE_TYPE_HOME),
                RawContactPhoneRow("42", "Ada Lovelace", "7185550303", 7),
            ),
        )
        val ada = contacts.single()
        assertEquals(
            listOf(
                ContactNumber("(415) 555-0101", "Mobile"),
                ContactNumber("(650) 555-0202", "Work"),
                ContactNumber("(718) 555-0303", "Other"),
            ),
            ada.numbers,
        )
        val blocked = PhoneProviderMappers.mapCallLogs(
            listOf(RawCallLogRow("1", null, "6505550202", PhoneProviderMappers.CALL_TYPE_BLOCKED, 0L, 0L)), contacts, 0L,
        ).single()
        assertEquals("Ada Lovelace" to CallDirection.BLOCKED, blocked.displayName to blocked.direction)
        assertEquals("Work", ada.labelOf(blocked.phoneNumber))
        val voicemail = RawVoicemailRow("1", "7185550303", 0L, 5L, null, null, false, false, null)
        assertEquals("Ada Lovelace", PhoneProviderMappers.mapVoicemails(listOf(voicemail), contacts, 0L).single().displayName)
        assertEquals(contacts, ContactsOrganizer.filterContacts(contacts, "650555"))

        val store = createStore(initialContacts = contacts)
        store.selectTab(PhoneTab.KEYPAD)
        store.prefillDialFromIntent("6505550202")
        assertEquals("(650) 555-0202", T9DialMatcher.matchContacts("6505550202", contacts).single().phoneNumber)
        assertEquals(contacts, T9DialMatcher.matchContacts("2", contacts))
        assertNull(store.startAddContactFromNumber(ContactDraftSource.Keypad(store.uiState.value.dialInput)))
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

        store.selectTab(PhoneTab.CONTACTS)
        assertTrue(store.openNewContactDraft())
        val draft = requireNotNull(store.uiState.value.newContactDraft)
        store.updateNewContactDraft(draft.visit, NewContactField.NAME, "Linus Torvalds")
        store.updateNewContactDraft(draft.visit, NewContactField.PHONE, "4155559002")
        store.updateNewContactDraft(draft.visit, NewContactField.LABEL, "Kernel")
        store.saveNewContactDraft(draft.visit)
        assertNull(store.uiState.value.newContactDraft)
        assertEquals(2, store.uiState.value.contacts.size)
        assertEquals("Kernel", store.uiState.value.contacts.single { it.name == "Linus Torvalds" }.role)

        store.startCall("4155559001")
        assertEquals(listOf("4155559001"), fakeProvider.placedNumbers)
        // Telecom took ownership so in-app fallback sheet stays null
        assertEquals(null, store.uiState.value.activeCall)
    }

    @Test
    fun contactsDirectoryUpdatesRecentsAndT9SearchImmediately() {
        val provider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true, writeContacts = true, readCallLog = true),
            contactsList = fixtureContacts().toMutableList(),
            callLogsList = fixtureCallLogs().toMutableList(),
        )
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        store.addContact(name = "Blue Bottle", phoneNumber = "4158902410", role = "Coffee", isFavorite = true)

        val state = store.uiState.value
        assertTrue(ContactsOrganizer.favorites(state.contacts).any { it.name == "Blue Bottle" })

        val updatedMissed = state.recents.first { it.id == "log-3" }
        assertEquals("Blue Bottle", updatedMissed.displayName)

        val t9 = T9DialMatcher.matchContacts("2583", state.contacts)
        assertTrue(t9.any { it.name == "Blue Bottle" })

        val grouped = ContactsOrganizer.groupAlphabetically(state.contacts)
        assertTrue(grouped.containsKey('B'))
        val named = listOf("Zara", "Öztürk", "Élodie", "Ezra", "911 Dispatch").map { ContactEntry(id = it, name = it, phoneNumber = "4155550100") }
        assertEquals(
            listOf('E' to listOf("Ezra", "Élodie"), 'O' to listOf("Öztürk"), 'Z' to listOf("Zara"), '#' to listOf("911 Dispatch")),
            ContactsOrganizer.groupAlphabetically(named).map { (letter, entries) -> letter to entries.map { it.name } },
        )
    }

    @Test
    fun failedCallDoesNotInventRecentsAndLiveTelecomBlocksKeypadUntilRemoval() = runTest {
        val voicemail = VoicemailEntry(
            id = "vm-1",
            contactId = "c-priya",
            displayName = "Dr. Priya Nair",
            phoneNumber = "(415) 555-0194",
            groupLabel = "Today",
            timeLabel = "1:42 PM",
            durationSec = 38L,
            durationLabel = "0:38",
            transcript = "Follow-up appointment confirmed for Thursday at 2:00 PM.",
            contentUri = "content://com.android.voicemail/voicemail/1",
            hasAudioContent = true,
            isRead = false,
        )
        val calls = fixtureCallLogs().toMutableList()
        val provider = object : PhoneSystemProvider by FakePhoneSystemProvider(
            PhonePermissionsSnapshot(readCallLog = true, readContacts = true),
            fixtureContacts().toMutableList(),
            calls,
        ) {
            override fun readSystemVoicemails(contacts: List<ContactEntry>) = listOf(voicemail)
        }
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        val initialCount = store.uiState.value.recents.size
        val caller = Any()
        val mounts = PhoneScreenMounts({ Float.POSITIVE_INFINITY }, store::canOpenContactDraft)
        val actions = ScreenActions<Any, PhoneScreenFrame> { store.phoneScreenSurface(it, mounts) }
        store.selectTab(PhoneTab.KEYPAD)
        val keypad = requireNotNull(actions.offer(caller, mounts.frame(store.uiState.value)))
        val digit = keypad.targets.single { it.label == "2" }

        store.startCall("4155550142")
        assertNull(store.uiState.value.activeCall)
        assertNotNull(store.uiState.value.callNotice)
        assertEquals(initialCount, calls.size)
        assertTrue(store.uiState.value.recents.isEmpty())
        store.onTelecomChanged(ActiveCallState("Maya Lin", "4155550142"))
        assertEquals(false, actions.perform(caller, mounts.frame(store.uiState.value), digit.id, ScreenInput.Press))
        assertNull(actions.offer(caller, mounts.frame(store.uiState.value)))
        assertEquals("", store.uiState.value.dialInput)
        assertNotNull(store.uiState.value.activeCall)
        assertEquals("Maya Lin", store.uiState.value.activeCall!!.displayName)
        assertEquals(initialCount, calls.size)
        assertTrue(store.uiState.value.recents.isEmpty())

        store.endCall()
        assertNotNull(store.uiState.value.activeCall)
        store.onTelecomChanged(null)
        assertEquals(null, store.uiState.value.activeCall)

        store.selectTab(PhoneTab.RECENTS)
        store.refreshFromSystemProviders(requireNotNull(store.uiState.value.providerRead))
        assertEquals(initialCount, store.uiState.value.recents.size)
        store.enrichRecentInsight("log-2")
        val voicemailLog = store.uiState.value.recents.first { it.id == "log-2" }
        assertNotNull(voicemailLog.agentInsight)
        assertTrue(voicemailLog.agentInsight!!.isVoicemailSummary)
        assertEquals("Follow-up appointment confirmed for Thursday at 2:00 PM.", voicemailLog.agentInsight!!.detail)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun enrichRecentInsightUsesOnDeviceProvidersAndNeverCallsDeadPhoneLookupRoute() = runTest {
        val capturedBinderPaths = mutableListOf<String>()
        val liveProbe = object : BinderBrokerProbe {
            override var isConnected: Boolean = false
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                isConnected = true
                onConnected("""{"ready":true,"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {
                isConnected = false
            }
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                capturedBinderPaths += frame.path
                return BrokerResponseFrame(callId = frame.callId, status = 404, bodyJson = """{"error":"not found"}""")
            }
        }
        val transport = ResilientAlphaAgentTransport(probe = liveProbe)
        transport.connect()
        assertEquals(TransportMode.BINDER_LIVE, transport.connectionState.value.mode)

        val provider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true, readCallLog = true),
            lookupContacts = listOf(
                ContactEntry(
                    id = "sys-lookup-1",
                    name = "Alex Rivera",
                    phoneNumber = "(415) 555-0177",
                    phoneLabel = "Work",
                    email = "alex@example.com",
                    role = "Facilities",
                ),
                ContactEntry(
                    id = "sys-lookup-2",
                    name = "Jordan Kim",
                    phoneNumber = "(415) 555-0182",
                    phoneLabel = "Work",
                ),
            ),
        )
        val blockedStore = InMemoryBlockedNumbersStore(
            initialBlocked = listOf(
                BlockedNumberEntry(
                    id = "blk-1",
                    phoneNumber = "(415) 555-0166",
                    normalizedDigits = "4155550166",
                ),
            ),
        )
        val recents = listOf(
            CallLogEntry(
                id = "log-vm-notranscript",
                contactId = null,
                displayName = null,
                phoneNumber = "(415) 555-0191",
                direction = CallDirection.VOICEMAIL,
                groupLabel = "Today",
                timeLabel = "9:15 AM",
                durationLabel = "0:24",
            ),
            CallLogEntry(
                id = "log-blocked",
                contactId = null,
                displayName = null,
                phoneNumber = "(415) 555-0166",
                direction = CallDirection.INCOMING,
                groupLabel = "Today",
                timeLabel = "10:05 AM",
            ),
            CallLogEntry(
                id = "log-provider-rich",
                contactId = null,
                displayName = null,
                phoneNumber = "(415) 555-0177",
                direction = CallDirection.MISSED,
                groupLabel = "Today",
                timeLabel = "10:30 AM",
            ),
            CallLogEntry(
                id = "log-provider-basic",
                contactId = null,
                displayName = null,
                phoneNumber = "(415) 555-0182",
                direction = CallDirection.INCOMING,
                groupLabel = "Today",
                timeLabel = "10:45 AM",
            ),
            CallLogEntry(
                id = "log-unknown",
                contactId = null,
                displayName = null,
                phoneNumber = "(415) 890-2410",
                direction = CallDirection.MISSED,
                groupLabel = "Today",
                timeLabel = "11:18 AM",
            ),
        )
        val voicemails = listOf(
            VoicemailEntry(
                id = "vm-notranscript",
                contactId = null,
                displayName = null,
                phoneNumber = "(415) 555-0191",
                groupLabel = "Today",
                timeLabel = "9:15 AM",
                durationSec = 24L,
                durationLabel = "0:24",
                transcript = null,
                contentUri = "content://com.android.voicemail/voicemail/2",
                hasAudioContent = true,
                isRead = false,
            ),
        )
        val store = PhoneStore(
            transport = transport,
            systemProvider = provider,
            initialRecents = recents,
            blockedNumbersStore = blockedStore,
            initialVoicemails = voicemails,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        store.enrichRecentInsight("log-vm-notranscript")
        val vmLog = store.uiState.value.recents.first { it.id == "log-vm-notranscript" }
        assertNotNull(vmLog.agentInsight)
        assertTrue(vmLog.agentInsight!!.isVoicemailSummary)
        assertEquals("0:24 (9:15 AM)", vmLog.agentInsight!!.detail)

        store.enrichRecentInsight("log-blocked")
        val blockedLog = store.uiState.value.recents.first { it.id == "log-blocked" }
        assertNotNull(blockedLog.agentInsight)
        assertEquals("Blocked number", blockedLog.agentInsight!!.label)
        assertEquals("Blocked on this device", blockedLog.agentInsight!!.detail)
        assertFalse(blockedLog.agentInsight!!.isVoicemailSummary)

        assertTrue(store.unblockNumber("(415) 555-0166"))
        store.enrichRecentInsight("log-blocked")
        assertNull(store.uiState.value.recents.first { it.id == "log-blocked" }.agentInsight)

        store.enrichRecentInsight("log-provider-rich")
        val richLog = store.uiState.value.recents.first { it.id == "log-provider-rich" }
        assertEquals("sys-lookup-1", richLog.contactId)
        assertEquals("Alex Rivera", richLog.displayName)
        assertNotNull(richLog.agentInsight)
        assertEquals("Facilities - alex@example.com", richLog.agentInsight!!.detail)
        assertTrue(store.uiState.value.contacts.any { it.id == "sys-lookup-1" })

        store.enrichRecentInsight("log-provider-basic")
        val basicLog = store.uiState.value.recents.first { it.id == "log-provider-basic" }
        assertEquals("sys-lookup-2", basicLog.contactId)
        assertEquals("Jordan Kim", basicLog.displayName)
        assertNotNull(basicLog.agentInsight)
        assertEquals("Saved contact (Work)", basicLog.agentInsight!!.detail)

        store.enrichRecentInsight("log-unknown")
        val unknownLog = store.uiState.value.recents.first { it.id == "log-unknown" }
        assertNull(unknownLog.displayName)
        assertNull(unknownLog.agentInsight)

        assertTrue(capturedBinderPaths.isEmpty())
    }

    @Test
    fun contextBuilderMarksActiveCallSensitiveWithoutNumberAndAgentOpenNeverAutoDials() {
        val store = createStore(initialContacts = fixtureContacts(), initialRecents = fixtureCallLogs())
        store.onTelecomChanged(ActiveCallState("Maya Lin", "4155550142"))
        val callSnapshot = PhoneContextBuilder.fromState(store.uiState.value)
        val callWire = callSnapshot.toBoundedSnapshotJson()
        assertEquals("phone", callSnapshot.view)
        assertEquals("active_call", callSnapshot.screen)
        assertTrue(callSnapshot.sensitive)
        assertEquals("Maya Lin", callSnapshot.summary)
        assertFalse(callWire.contains("4155550142"))
        store.onTelecomChanged(null)

        store.onTelecomChanged(ActiveCallState("(415) 555-9999", "4155559999"))
        val unsavedCallSnapshot = PhoneContextBuilder.fromState(store.uiState.value)
        val unsavedCallWire = unsavedCallSnapshot.toBoundedSnapshotJson()
        assertEquals("Active call", unsavedCallSnapshot.summary)
        assertTrue(unsavedCallSnapshot.sensitive)
        assertFalse(unsavedCallWire.contains("9999"))
        store.onTelecomChanged(null)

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

    @Test
    fun dialIntentDecodesOnceAndKeepsEditedNumberThroughProviderAndCallUpdates() {
        val system = FakePhoneSystemProvider()
        val store = createStore(system)
        store.openDialIntent("android.intent.action.DIAL", "tel", "12%23;isub=9")
        assertEquals("12#", store.uiState.value.dialInput)
        store.appendDialChar("7")
        store.refreshFromSystemProviders()
        store.onTelecomChanged(null)
        store.discardRevokedRows()
        assertEquals(PhoneTab.KEYPAD, store.uiState.value.selectedTab)
        assertEquals("12#7", store.uiState.value.dialInput)
        assertTrue(system.placedNumbers.isEmpty())
        assertFalse(store.prefillDialFromIntent("not a number"))
        assertEquals("12#7", store.uiState.value.dialInput)
    }

    // spec/app/phone/index.md, "The keypad holds at most forty dial characters, and is blank exactly when it holds none"
    @Test
    fun typedAndHandedNumbersNeverTruncateOrReuseAnEarlierCallTarget() {
        val provider = FakePhoneSystemProvider()
        val store = createStore(provider)
        val dial = "android.intent.action.DIAL"
        val number = "2".repeat(40)
        store.selectTab(PhoneTab.KEYPAD)
        repeat(40) { store.appendDialChar("2") }
        store.appendDialChar("3")
        assertEquals(number, store.uiState.value.dialInput)
        store.backspaceDial()
        store.appendDialChar("37")
        store.appendDialChar("a")
        assertEquals(number.dropLast(1), store.uiState.value.dialInput)
        store.openDialIntent(dial, "tel", "2".repeat(39) + "%23")
        assertEquals(number.dropLast(1) + "#", store.uiState.value.dialInput)
        for (bad in listOf(number + "2", "123a45", "123%2523", "123%4Z")) {
            store.openDialIntent(dial, "tel", number)
            val before = store.uiState.value
            assertTrue(store.canCallFromScreen(before, number, null))
            store.openDialIntent(dial, "tel", bad)
            val rejected = store.uiState.value
            assertEquals("", rejected.dialInput)
            assertNotNull(rejected.phoneStatusMessage)
            assertFalse(store.canCallFromScreen(before, number, null))
            assertFalse(store.canCallFromScreen(rejected, number, null))
        }
        store.openDialIntent(dial, "tel", "5550101")
        store.openDialIntent(dial, null, null)
        assertEquals("", store.uiState.value.dialInput)
        assertNull(store.uiState.value.phoneStatusMessage)
        store.openDialIntent("android.intent.action.VIEW", "tel", "5550101", hasFragment = true)
        assertEquals("", store.uiState.value.dialInput)
        assertNotNull(store.uiState.value.phoneStatusMessage)
        assertTrue(provider.placedNumbers.isEmpty())
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    @Test
    fun aPendingKeypadHandoffVerifiesOneDestinationAndCannotReplaceAnEditedNumber() {
        val provider = FakePhoneSystemProvider()
        val store = createStore(provider)
        val pending = PendingPhoneOpen(store)
        val replies = mutableListOf<Pair<Boolean, String?>>()
        fun handoff(route: String, payload: String? = null) = VerifiedAgentOpen(
            uri = "alpha://phone/$route", claimId = "phone", ticket = 1, nonce = "trial", payload = payload,
            replySink = AgentOpenReplySink { _, switched, _, error -> replies.add(switched to error) },
        )
        fun deliver(route: String, payload: String? = null) {
            val prior = replies.size
            assertTrue(store.prefillDialFromIntent("5550101"))
            val before = store.uiState.value
            assertTrue(pending.waitForRead { handoff(route, payload) })
            val ticket = store.beginProviderRead()
            assertFalse(store.canCallFromScreen(before, "5550101", null))
            assertFalse(store.canCallFromScreen(store.uiState.value, "5550101", null))
            store.refreshFromSystemProviders(ticket)
            pending.finish(ticket)
            pending.finish(ticket)
            assertEquals(prior + 1, replies.size)
            assertFalse(store.uiState.value.checkingDialTarget)
            assertFalse(store.canCallFromScreen(before, "5550101", null))
        }
        deliver("dial?number=%2B12%23", """{"number":"+12#"}""")
        assertEquals("+12#", store.uiState.value.dialInput)
        assertEquals(listOf(true to null), replies)
        for (route in listOf(
            "dial", "dial?number=", "dial?number=12%2523", "keypad?number=" + "4".repeat(41),
            "dial/123/456", "dial?number=123&number=456", "dial?number=123#456",
            "dial?number=+123", "dial?number=123%2B456",
        )) {
            deliver(route)
            assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.last())
            assertEquals("", store.uiState.value.dialInput)
        }
        deliver("dial?number=123", """{"number":"124"}""")
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.last())
        assertEquals("", store.uiState.value.dialInput)
        deliver("keypad")
        assertEquals(true to null, replies.last())
        assertEquals("", store.uiState.value.dialInput)
        val delivered = replies.size
        for (duringClaim in listOf(false, true)) {
            assertTrue(store.prefillDialFromIntent("5550101"))
            fun edit() {
                store.appendDialChar("2")
                store.backspaceDial()
            }
            assertTrue(pending.waitForRead {
                if (duringClaim) edit()
                handoff("dial?number=5550102")
            })
            val ticket = store.beginProviderRead()
            store.refreshFromSystemProviders(ticket)
            if (!duringClaim) edit()
            pending.finish(ticket)
            assertEquals(false to AlphaAgentOpenContract.FAIL_NOT_READY, replies.last())
            assertEquals("5550101", store.uiState.value.dialInput)
            assertFalse(store.uiState.value.checkingDialTarget)
        }
        assertEquals(delivered + 2, replies.size)
        assertTrue(pending.waitForRead { null })
        pending.finish(store.beginProviderRead())
        assertFalse(store.uiState.value.checkingDialTarget)
        assertEquals("5550101", store.uiState.value.dialInput)
        assertTrue(provider.placedNumbers.isEmpty())
    }

    // spec/app/phone/index.md, "With the dialer role a call is placed through Telecom, and counts as started only when Telecom accepted it"
    @Test
    fun directPlacementRequiresKnownOrdinaryNumberServiceAndNoLiveCall() {
        val unknown = listOf(true, false, null)
        assertEquals("system", externalDialer("alpha", "system", "other", true))
        assertNull(externalDialer("alpha", null, "other", true))
        assertNull(externalDialer("alpha", "alpha", "alpha", false))
        assertEquals("system", externalDialer("alpha", "system", "alpha", false))
        assertEquals("other", externalDialer("alpha", "system", "other", false))
        for (canPlace in listOf(true, false)) for (live in unknown) for (service in unknown) for (emergency in unknown) {
            val route = ownerCallRoute(canPlace, live, service, emergency)
            assertEquals(canPlace && live == false && service == true && emergency == false, route == CallRoute.DIRECT)
            if (live == true) assertEquals(CallRoute.BLOCKED, route)
            else if (emergency == true) assertEquals(CallRoute.DIALER, route)
            else if (service == false) assertEquals(CallRoute.BLOCKED, route)
            else if (!canPlace || live == null || service == null || emergency == null) assertEquals(CallRoute.DIALER, route)
        }
    }

    @Test
    fun onlyAcceptedPlacementClearsTheSubmittedNumber() {
        val denied = createStore(FakePhoneSystemProvider())
        denied.prefillDialFromIntent("5550101")
        denied.startCall("5550101")
        assertEquals("5550101", denied.uiState.value.dialInput)
        val accepted = createStore(FakePhoneSystemProvider(placeOutcome = CallPlaceOutcome.TELECOM_PLACED))
        accepted.prefillDialFromIntent("5550101")
        accepted.startCall("5550102")
        assertEquals("5550101", accepted.uiState.value.dialInput)
        accepted.startCall("5550101")
        assertEquals("5550101", accepted.uiState.value.dialInput)
        accepted.leavePhone()
        accepted.startCall("5550101")
        assertEquals("", accepted.uiState.value.dialInput)
    }

    // spec/app/phone/index.md, "A handoff can run only once until Android definitively refuses it or Phone opens again"
    @Test
    fun oneOwnerHandoffSurvivesASecondTapAndAnEmptyTelecomUpdate() {
        for (outcome in CallPlaceOutcome.entries) {
            val provider = FakePhoneSystemProvider(placeOutcome = outcome)
            val store = createStore(provider)
            store.prefillDialFromIntent("5550101")
            val before = store.uiState.value
            store.startCall("5550101")
            store.onTelecomChanged(null)
            assertFalse(store.canCallFromScreen(before, "5550101", null))
            assertEquals(outcome == CallPlaceOutcome.FAILED, store.uiState.value.canRequestCall)
            assertEquals(if (outcome == CallPlaceOutcome.TELECOM_PLACED) "" else "5550101", store.uiState.value.dialInput)
            if (outcome == CallPlaceOutcome.UNKNOWN) assertNotNull(store.uiState.value.callNotice)
            store.startCall("5550101")
            val count = if (outcome == CallPlaceOutcome.FAILED) 2 else 1
            assertEquals(count, provider.placedNumbers.size)
            store.leavePhone()
            assertNull(store.uiState.value.callNotice)
            store.startCall("5550102")
            assertEquals(count + 1, provider.placedNumbers.size)
        }
    }

    // spec/app/phone/index.md, "The dialer's answer counts only while the same showing lasts"
    @Test
    fun theCallIsClaimedBeforeDispatchAndALateAnswerCannotClearTheNextVisit() {
        val calls = mutableListOf<String>()
        lateinit var store: PhoneStore
        val provider = object : PhoneSystemProvider by FakePhoneSystemProvider() {
            override fun placeSystemCall(phoneNumber: String): CallPlaceOutcome {
                calls += phoneNumber
                if (calls.size == 1) {
                    store.startCall("5550199")
                    store.leavePhone()
                    store.startCall("5550101")
                    return CallPlaceOutcome.TELECOM_PLACED
                }
                throw IllegalStateException("lost answer")
            }
        }
        store = createStore(provider)
        store.prefillDialFromIntent("5550101")
        store.startCall("5550101")
        assertEquals(listOf("5550101", "5550101"), calls)
        assertEquals("5550101", store.uiState.value.dialInput)
        assertNotNull(store.uiState.value.callNotice)
        assertFalse(store.uiState.value.canRequestCall)
        store.onTelecomChanged(ActiveCallState("Ada", "5550101"))
        assertFalse(store.uiState.value.canRequestCall)
        store.onTelecomChanged(null)
        assertTrue(store.uiState.value.canRequestCall)
    }

    @Test
    fun staleSaveCannotWriteAnotherRevisionOrClearAnEditMadeDuringInsertion() {
        val backing = FakePhoneSystemProvider(PhonePermissionsSnapshot(readContacts = true, writeContacts = true))
        lateinit var store: PhoneStore
        val provider = object : PhoneSystemProvider by backing {
            override fun insertSystemContact(name: String, phoneNumber: String, role: String?, isFavorite: Boolean): Boolean {
                val draft = requireNotNull(store.uiState.value.newContactDraft)
                store.updateNewContactDraft(draft.visit, NewContactField.NAME, "After submit")
                return backing.insertSystemContact(name, phoneNumber, role, isFavorite)
            }
        }
        store = createStore(provider)
        store.selectTab(PhoneTab.CONTACTS)
        assertTrue(store.openNewContactDraft())
        val visit = requireNotNull(store.uiState.value.newContactDraft).visit
        store.updateNewContactDraft(visit, NewContactField.PHONE, "5550101")
        val old = requireNotNull(store.updateNewContactDraft(visit, NewContactField.NAME, "Before submit"))
        val latest = requireNotNull(store.updateNewContactDraft(visit, NewContactField.NAME, "Reviewed"))
        store.saveNewContactDraft(old)
        assertTrue(backing.readSystemContacts().orEmpty().isEmpty())
        store.refreshFromSystemProviders()
        assertTrue(store.uiState.value.newContactDraft === latest)
        store.saveNewContactDraft(latest)
        assertEquals("Reviewed", store.uiState.value.contacts.single().name)
        assertEquals("After submit", store.uiState.value.newContactDraft?.name)
    }

    @Test
    fun loseBlockingRoleImmediatelyRetiresProtectedRowsFromARetainedStore() {
        val entries = InMemoryBlockedNumbersStore(systemCapable = true)
        entries.blockNumber("5550101")
        var allowed = true
        val blocking = object : BlockedNumbersStore by entries {
            override fun canUseSystemBlocking(): Boolean = allowed
        }
        val store = createStore(blockedNumbersStore = blocking)
        store.refreshFromSystemProviders()
        assertEquals(1, store.uiState.value.blockedNumbers.size)
        allowed = false
        store.discardRevokedRows()
        assertTrue(store.uiState.value.blockedNumbers.isEmpty())
        assertFalse(store.uiState.value.canUseSystemBlocking)
        store.refreshFromSystemProviders()
        assertTrue(store.uiState.value.blockedNumbers.isEmpty())
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    @Test
    fun aTelExtensionOrOtherDestinationCannotReplaceTheReviewedNumberWithAPrefix() {
        val provider = FakePhoneSystemProvider()
        val store = createStore(provider)
        for (action in listOf("android.intent.action.DIAL", "android.intent.action.VIEW")) {
            for (suffix in listOf(
                ";ext=123", ";123", ";postd=123", ";isub=9;ext=123", ";isub=9;isub=8",
                "%3Bext%3D123", "?ext=123", "?EXT=abc", "?foo=bar&number=456", "?number=%2B456", ",456",
            )) {
                store.openDialIntent(action, "tel", "+555%23;ISUB=9?foo=bar")
                val shown = store.uiState.value
                assertEquals("+555#", shown.dialInput)
                store.openDialIntent(action, "tel", "5550100$suffix")
                val refused = store.uiState.value
                assertEquals(suffix, "", refused.dialInput)
                assertNotNull(refused.phoneStatusMessage)
                assertFalse(store.canCallFromScreen(shown, "+555#", null))
                assertFalse(store.canCallFromScreen(refused, "5550100", null))
            }
        }
        assertTrue(provider.placedNumbers.isEmpty())
    }

    @Test
    fun dialUriParserDecodesPercentEncodedTelUrisAndStripsParams() {
        assertEquals("+14155550142", PhoneDialUriParser.parseDialableNumber("tel:%2B1-415-555-0142;isub=9"))
        assertEquals("+14155550142", PhoneDialUriParser.parseDialableNumber("%2B1%20415%20555%200142?foo=bar"))
        assertEquals("*674155550142", PhoneDialUriParser.parseDialableNumber("*67 (415) 555-0142"))

        val store = createStore()
        store.prefillDialFromIntent("%2B1%20415%20555%200142")
        assertEquals(PhoneTab.KEYPAD, store.uiState.value.selectedTab)
        assertEquals("+14155550142", store.uiState.value.dialInput)
    }

    @Test
    fun toggleFavoritePersistsToSystemProviderAndSurvivesRefresh() {
        val provider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true, writeContacts = true),
            contactsList = mutableListOf(
                ContactEntry(id = "sys-1", name = "Ada Lovelace", phoneNumber = "(415) 555-0101", isFavorite = false),
            ),
        )
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        store.openContactDetail(store.uiState.value.contacts.single())

        store.toggleFavorite("sys-1")
        assertEquals(listOf("sys-1" to true), provider.starredMutations)
        assertTrue(store.uiState.value.contacts.single().isFavorite)
        assertTrue(store.uiState.value.contactDetail!!.contact.isFavorite)

        store.refreshFromSystemProviders()
        assertTrue(store.uiState.value.contacts.single().isFavorite)

        store.toggleFavorite("sys-1")
        assertEquals("sys-1" to false, provider.starredMutations.last())
        store.refreshFromSystemProviders()
        assertFalse(store.uiState.value.contacts.single().isFavorite)
    }

    @Test
    fun startAddContactFromNumberOpensPrefilledDraftAndShortDialDoesNotMislabelContact() {
        val provider = FakePhoneSystemProvider(
            perms = PhonePermissionsSnapshot(readContacts = true),
            contactsList = fixtureContacts().toMutableList(),
        )
        val store = createStore(provider)
        store.refreshFromSystemProviders()
        store.prefillDialFromIntent("4158902410")
        assertNotNull(store.startAddContactFromNumber(ContactDraftSource.Keypad("4158902410")))
        assertEquals(PhoneTab.CONTACTS, store.uiState.value.selectedTab)
        val draft = requireNotNull(store.uiState.value.newContactDraft)
        assertEquals("(415) 890-2410", draft.phone)
        store.updateNewContactDraft(draft.visit, NewContactField.NAME, "Coffee Roaster")
        store.saveNewContactDraft(draft.visit)
        assertEquals("Coffee Roaster", store.uiState.value.newContactDraft?.name)
        assertFalse(store.uiState.value.contacts.any { it.name == "Coffee Roaster" })
        provider.perms = provider.perms.copy(writeContacts = true)
        store.saveNewContactDraft(draft.visit)
        assertNull(store.uiState.value.newContactDraft)
        assertTrue(store.uiState.value.contacts.any { it.name == "Coffee Roaster" })

        assertNull(ContactsOrganizer.resolveContactByNumber("6292", store.uiState.value.contacts))
        assertEquals("Maya Lin", ContactsOrganizer.resolveContactByNumber("4155550142", store.uiState.value.contacts)?.name)
    }

    @Test
    fun deniedVoicemailAndFavoriteActionsKeepProviderRows() {
        val contact = fixtureContacts().first()
        val store = createStore(initialContacts = listOf(contact))
        store.toggleFavorite(contact.id)
        assertEquals(contact, store.uiState.value.contacts.single())
        assertNotNull(store.uiState.value.phoneStatusMessage)
        store.clearStatusMessage()
        store.deleteVoicemail("stale-voicemail")
        assertEquals("Could not delete this voicemail.", store.uiState.value.phoneStatusMessage)
    }

    @Test
    fun incomingAndDisconnectedCallsRevealTheSurvivingActiveOrHeldCall() {
        val calls = linkedMapOf(
            "first" to android.telecom.Call.STATE_ACTIVE,
            "second" to android.telecom.Call.STATE_RINGING,
        )
        assertEquals("second", TelecomCallBridge.selectCall(calls))
        calls["second"] = android.telecom.Call.STATE_DISCONNECTED
        assertEquals("first", TelecomCallBridge.selectCall(calls))
        calls["first"] = android.telecom.Call.STATE_HOLDING
        calls["second"] = android.telecom.Call.STATE_ACTIVE
        assertEquals("second", TelecomCallBridge.selectCall(calls))
        calls.remove("second")
        assertEquals("first", TelecomCallBridge.selectCall(calls))
        calls["first"] = android.telecom.Call.STATE_DISCONNECTING
        assertNull(TelecomCallBridge.selectCall(calls))
    }

    @Test
    fun incomingRingingCallStateChecksAndAnswerEndTransitionsWorkCleanly() {
        assertTrue(TelecomCallBridge.isRingingCallState(android.telecom.Call.STATE_RINGING))
        assertFalse(TelecomCallBridge.isRingingCallState(android.telecom.Call.STATE_ACTIVE))
        assertFalse(TelecomCallBridge.isRingingCallState(android.telecom.Call.STATE_DISCONNECTED))

        val ringingState = PhoneUiState(
            activeCall = ActiveCallState(
                displayName = "(415) 555-9999",
                phoneNumber = "(415) 555-9999",
                isIncomingRinging = true,
            ),
        )
        val snapshot = PhoneContextBuilder.fromState(ringingState)
        assertTrue(snapshot.sensitive)
        assertEquals("Active call", snapshot.summary)
        assertFalse(snapshot.toBoundedSnapshotJson().contains("9999"))

        val store = createStore(initialContacts = fixtureContacts())
        store.onTelecomChanged(ringingState.activeCall)
        store.answerCall()
        assertTrue(store.uiState.value.activeCall!!.isIncomingRinging)
        val answered = requireNotNull(ringingState.activeCall).copy(isIncomingRinging = false)
        store.onTelecomChanged(answered)
        store.toggleMute()
        store.toggleSpeaker()
        assertFalse(store.uiState.value.activeCall!!.isMuted)
        assertFalse(store.uiState.value.activeCall!!.isSpeakerOn)
        store.onTelecomChanged(answered.copy(isMuted = true, isSpeakerOn = true))
        assertTrue(store.uiState.value.activeCall!!.isMuted)
        assertTrue(store.uiState.value.activeCall!!.isSpeakerOn)
        store.endCall()
        assertNotNull(store.uiState.value.activeCall)
        store.onTelecomChanged(null)
        assertNull(store.uiState.value.activeCall)
    }

    @Test
    fun dialUriIntentExtractorRejectsNonTelViewSchemesAndPreservesTelNumbers() {
        assertEquals(
            "+14155550142",
            PhoneDialUriParser.extractDialableFromIntent(
                action = "android.intent.action.VIEW",
                scheme = "TEL",
                rawSchemeSpecificPart = "%2B1-415-555-0142;isub=9",
            ),
        )
        assertEquals(
            "",
            PhoneDialUriParser.extractDialableFromIntent(
                action = "android.intent.action.VIEW",
                scheme = "content",
                rawSchemeSpecificPart = "//com.android.contacts/contacts/42",
            ),
        )
        assertEquals(
            "",
            PhoneDialUriParser.extractDialableFromIntent(
                action = "android.intent.action.VIEW",
                scheme = "https",
                rawSchemeSpecificPart = "//example.com/1234567",
            ),
        )
        assertEquals(
            "4155550188",
            PhoneDialUriParser.extractDialableFromIntent(
                action = "android.intent.action.DIAL",
                scheme = null,
                rawSchemeSpecificPart = "415-555-0188",
            ),
        )
        assertEquals(
            "",
            PhoneDialUriParser.extractDialableFromIntent(
                action = "android.intent.action.DIAL",
                scheme = "https",
                rawSchemeSpecificPart = "//example.com/4155550188",
            ),
        )
    }

    @Test
    fun mapCallLogsPrefersCurrentContactNameOverStaleCachedName() {
        val nowMs = 1_764_750_000_000L
        val contacts = listOf(
            ContactEntry(id = "sys-42", name = "Ada Byron", phoneNumber = "(415) 555-0101"),
        )
        val rawLogs = listOf(
            RawCallLogRow("1", "Old Stale Name", "4155550101", PhoneProviderMappers.CALL_TYPE_INCOMING, nowMs - 60_000L, 45L),
            RawCallLogRow("2", "Cached Caller", "6505550999", PhoneProviderMappers.CALL_TYPE_MISSED, nowMs - 120_000L, 0L),
        )
        val mapped = PhoneProviderMappers.mapCallLogs(rawLogs, contacts, nowMs)
        assertEquals("Ada Byron", mapped[0].displayName)
        assertEquals("sys-42", mapped[0].contactId)
        assertEquals("Cached Caller", mapped[1].displayName)
        assertNull(mapped[1].contactId)
    }

    @Test
    fun mapContactsPreservesPhotoUrisAcrossDuplicatePhoneRowsAndExposesNumericContactId() {
        val mapped = PhoneProviderMappers.mapContacts(
            listOf(
                RawContactPhoneRow(
                    contactId = "77",
                    displayName = "Elena Rostova",
                    number = "+16505550131",
                    phoneType = PhoneProviderMappers.PHONE_TYPE_MOBILE,
                    starred = false,
                    photoUri = null,
                    photoThumbnailUri = null,
                ),
                RawContactPhoneRow(
                    contactId = "77",
                    displayName = "Elena Rostova",
                    number = "+16505550132",
                    phoneType = PhoneProviderMappers.PHONE_TYPE_WORK,
                    starred = true,
                    photoUri = "content://com.android.contacts/contacts/77/photo",
                    photoThumbnailUri = "content://com.android.contacts/contacts/77/thumb",
                ),
            ),
        )
        assertEquals(1, mapped.size)
        val elena = mapped.single()
        assertEquals(77L, elena.numericContactId)
        assertTrue(elena.isFavorite)
        assertEquals("content://com.android.contacts/contacts/77/photo", elena.photoUri)
        assertEquals("content://com.android.contacts/contacts/77/thumb", elena.photoThumbnailUri)
    }
}
