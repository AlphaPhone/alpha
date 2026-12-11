package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsLogicTest {

    private class FakeContactsProvider(
        var perms: ContactsPermissionsSnapshot = ContactsPermissionsSnapshot(
            readContacts = true,
            writeContacts = true,
        ),
        private val records: MutableList<ContactRecord> = mutableListOf(),
    ) : ContactsSystemProvider {
        var nextId = 100
        var rejectWrites = false
        var refuseReadback = false
        var afterRead: (() -> Unit)? = null
        val starredUpdates = mutableListOf<Pair<String, Boolean>>()
        val deletedIds = mutableListOf<String>()

        override fun permissionsSnapshot(): ContactsPermissionsSnapshot = perms

        override fun readContacts(): List<ContactRecord>? {
            val result = if (perms.readContacts && !refuseReadback) records.sortedBy { it.displayName.lowercase() } else null
            afterRead?.invoke()
            return result
        }

        override fun insertContact(contact: ContactRecord): String? {
            if (!perms.writeContacts || rejectWrites) return null
            val assigned = "sys-${nextId++}"
            records += contact.copy(id = assigned)
            return assigned
        }

        override fun updateContact(contact: ContactRecord, original: ContactRecord): Boolean {
            if (!perms.writeContacts || rejectWrites) return false
            val idx = records.indexOf(original)
            if (idx < 0) return false
            records[idx] = contact
            return true
        }

        override fun deleteContact(contact: ContactRecord): Boolean {
            if (!perms.writeContacts || rejectWrites) return false
            val removed = records.remove(contact)
            if (removed) deletedIds += contact.id
            return removed
        }

        override fun setFavorite(contact: ContactRecord, starred: Boolean): Boolean {
            if (!perms.writeContacts || rejectWrites) return false
            val idx = records.indexOf(contact)
            if (idx < 0) return false
            records[idx] = records[idx].copy(isFavorite = starred)
            starredUpdates += contact.id to starred
            return true
        }
    }

    @Test
    fun startsEmptyWithoutFakeSeedContactsOnFreshDevice() {
        val ungranted = ContactsStore(NoOpContactsSystemProvider())
        ungranted.refreshFromSystemProvider()
        assertTrue(ungranted.uiState.value.contacts.isEmpty())
        assertEquals(ContactsDataSource.PERMISSION_REQUIRED, ungranted.uiState.value.dataSource)

        val grantedEmpty = ContactsStore(FakeContactsProvider())
        grantedEmpty.refreshFromSystemProvider()
        assertTrue(grantedEmpty.uiState.value.contacts.isEmpty())
        assertEquals(ContactsDataSource.SYSTEM_PROVIDER, grantedEmpty.uiState.value.dataSource)
    }

    @Test
    fun providerMappersAssembleDeduplicatedPhonesEmailsAndOrgs() {
        val assembled = ContactsProviderMappers.assembleContacts(
            baseRows = listOf(
                RawContactBaseRow("10", "lk-10", "Grace Hopper", true),
                RawContactBaseRow("11", "lk-11", "Ada Lovelace", false),
                RawContactBaseRow("12", "lk-12", "415 Services", false),
            ),
            phoneRows = listOf(
                RawContactPhoneRow("10", "4155550100", PhoneKind.MOBILE.androidType),
                RawContactPhoneRow("10", "(415) 555-0100", PhoneKind.WORK.androidType),
                RawContactPhoneRow("10", "4155550199", PhoneKind.WORK.androidType, customLabel = "Lab"),
                RawContactPhoneRow("11", "+14155550122", PhoneKind.HOME.androidType),
            ),
            emailRows = listOf(
                RawContactEmailRow("10", "grace@navy.example", EmailKind.WORK.androidType),
                RawContactEmailRow("10", "GRACE@NAVY.EXAMPLE", EmailKind.PERSONAL.androidType),
                RawContactEmailRow("11", "ada@engine.example", EmailKind.PERSONAL.androidType),
            ),
            orgRows = listOf(
                RawContactOrgRow("10", "US Navy", "Rear Admiral"),
            ),
            notesByContactId = mapOf("10" to "Compiler pioneer"),
            addressesByContactId = mapOf("11" to "10 Downing Street"),
        )

        assertEquals(3, assembled.size)
        assertEquals("415 Services", assembled[0].displayName)
        assertEquals("Ada Lovelace", assembled[1].displayName)
        assertEquals("Grace Hopper", assembled[2].displayName)
        assertEquals(2, assembled[2].phones.size)
        assertEquals("(415) 555-0100", assembled[2].phones[0].number)
        assertEquals("Lab", assembled[2].phones[1].label)
        assertEquals(1, assembled[2].emails.size)
        assertEquals("US Navy", assembled[2].company)
        assertEquals("Compiler pioneer", assembled[2].notes)
        assertEquals("10 Downing Street", assembled[1].address)
    }

    @Test
    fun alphabeticalGroupingAndSearchFilterHandleLettersDigitsAndSymbols() {
        val records = listOf(
            ContactRecord(
                id = "sys-1",
                displayName = "Zara Chen",
                phones = listOf(ContactPhone("(415) 555-0199")),
                company = "Alpha Compute",
                isFavorite = true,
            ),
            ContactRecord(
                id = "sys-2",
                displayName = "Maya Lin",
                phones = listOf(ContactPhone("(650) 555-0142")),
                emails = listOf(ContactEmail("maya@studio.example")),
                isFavorite = false,
            ),
            ContactRecord(
                id = "sys-3",
                displayName = "911 Dispatch",
                phones = listOf(ContactPhone("911")),
                isFavorite = false,
            ),
        )

        val grouped = ContactsOrganizer.groupAlphabetically(records)
        assertEquals(listOf('M', 'Z', '#'), ContactsOrganizer.availableIndexLetters(grouped))

        val byDigits = ContactsOrganizer.filterContacts(records, ContactsFilter.ALL, "5550142")
        assertEquals(listOf("Maya Lin"), byDigits.map { it.displayName })

        val byCompany = ContactsOrganizer.filterContacts(records, ContactsFilter.ALL, "alpha compute")
        assertEquals(listOf("Zara Chen"), byCompany.map { it.displayName })

        val favoritesOnly = ContactsOrganizer.filterContacts(records, ContactsFilter.FAVORITES, "")
        assertEquals(listOf("Zara Chen"), favoritesOnly.map { it.displayName })
    }

    @Test
    fun createEditStarAndDeletePersistThroughSystemProvider() {
        val provider = FakeContactsProvider()
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()

        val createVisit = store.openNewContactDraft()
        assertTrue(store.updateDraftField(createVisit, ContactDraftField.NAME, "Linus Torvalds"))
        assertTrue(store.updateDraftField(createVisit, ContactDraftField.PHONE, "4155550150"))
        assertTrue(store.updateDraftField(createVisit, ContactDraftField.EMAIL, "linus@kernel.example"))
        assertTrue(store.updateDraftField(createVisit, ContactDraftField.COMPANY, "Linux Foundation"))
        assertTrue(store.toggleDraftFavorite(createVisit))

        val created = requireNotNull(store.saveDraft(createVisit))
        assertEquals("Linus Torvalds", created.displayName)
        assertEquals("(415) 555-0150", created.primaryPhone)
        assertTrue(created.isFavorite)
        assertEquals(1, store.uiState.value.contacts.size)

        val editVisit = requireNotNull(store.openEditContactDraft(created.id))
        assertTrue(store.updateDraftField(editVisit, ContactDraftField.JOB_TITLE, "Creator"))
        val edited = requireNotNull(store.saveDraft(editVisit))
        assertEquals("Creator", edited.jobTitle)

        assertTrue(store.toggleFavorite(created.id))
        assertFalse(store.uiState.value.contacts.single().isFavorite)
        assertEquals(created.id to false, provider.starredUpdates.last())

        assertTrue(store.requestDeleteContact(created.id))
        assertEquals(created.id, store.uiState.value.pendingDeleteContactId)
        assertTrue(store.confirmDeleteContact(created.id))
        assertTrue(store.uiState.value.contacts.isEmpty())
        assertEquals(listOf(created.id), provider.deletedIds)
        assertNull(store.uiState.value.selectedContactId)
    }

    @Test
    fun deniedAndFailedWritesPreserveDraftAndDoNotReportSuccess() {
        val original = ContactRecord(
            id = "sys-41",
            displayName = "Ari",
            phones = listOf(ContactPhone("555"), ContactPhone("666", "Studio"), ContactPhone("777")),
            emails = listOf(ContactEmail("a@example.org"), ContactEmail("b@example.org")),
        )
        val provider = FakeContactsProvider(records = mutableListOf(original))
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        val visit = requireNotNull(store.openEditContactDraft(original.id))
        store.updateDraftField(visit, ContactDraftField.COMPANY, "Example")
        provider.rejectWrites = true
        assertNull(store.saveDraft(visit))
        assertEquals("Example", store.uiState.value.draft?.company)
        assertNotNull(store.uiState.value.draft?.errorMessage)
        assertFalse(store.toggleFavorite(original.id))
        assertTrue(store.requestDeleteContact(original.id))
        assertFalse(store.confirmDeleteContact(original.id))
        assertEquals(original, store.uiState.value.contacts.single())
        provider.rejectWrites = false
        assertFalse(store.confirmDeleteContact(original.id))
        assertEquals(original.copy(company = "Example"), store.saveDraft(visit))
        val create = store.openNewContactDraft(prefillName = "Ari")
        provider.perms = ContactsPermissionsSnapshot(readContacts = true)
        assertNull(store.saveDraft(create))
        assertEquals("Ari", store.uiState.value.draft?.displayName)
        provider.perms = ContactsPermissionsSnapshot(readContacts = true, writeContacts = true)
        provider.refuseReadback = true
        assertNull(store.saveDraft(create))
        assertNull(store.uiState.value.draft)
        assertNull(store.saveDraft(create))
        assertNull(store.uiState.value.selectedContactId)
        assertEquals(101, provider.nextId)
        provider.perms = ContactsPermissionsSnapshot()
        store.refreshFromSystemProvider()
        assertTrue(store.uiState.value.contacts.isEmpty())
    }

    @Test
    fun brokenScanDoesNotEraseRowsAndReplacementInvalidatesSelectionAndDelete() {
        val original = ContactRecord("sys-10", "old", "May", modifiedAtMs = 25L)
        val rows = mutableListOf(original)
        val provider = FakeContactsProvider(records = rows)
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        assertTrue(store.openContact(original.id))
        assertTrue(store.requestDeleteContact(original.id))
        provider.refuseReadback = true
        store.refreshFromSystemProvider()
        assertEquals(original, store.uiState.value.selectedContact)
        assertNotNull(store.uiState.value.statusBanner)
        assertNull(store.uiState.value.pendingDeleteContact)
        provider.refuseReadback = false
        assertTrue(store.requestDeleteContact(original.id))
        rows[0] = original.copy(lookupKey = "other", modifiedAtMs = 26L)
        store.refreshFromSystemProvider()
        assertNull(store.uiState.value.pendingDeleteContact)
        assertNull(store.uiState.value.selectedContact)
        assertFalse(store.confirmDeleteContact(original.id))
        assertTrue(provider.deletedIds.isEmpty())
    }

    @Test
    fun revokedReadAccessDiscardsInFlightScanAndPrivateFields() {
        val original = ContactRecord("sys-10", "key", "Lee")
        val provider = FakeContactsProvider(records = mutableListOf(original))
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        store.openEditContactDraft(original.id)
        store.updateSearch("Lee")
        provider.afterRead = { provider.perms = ContactsPermissionsSnapshot() }
        store.refreshFromSystemProvider()
        val state = store.uiState.value
        assertTrue(state.contacts.isEmpty())
        assertNull(state.draft)
        assertEquals("", state.searchQuery)
        assertEquals(ContactsDataSource.PERMISSION_REQUIRED, state.dataSource)
    }

    @Test
    fun revisionChangeBeforeObserverRejectsWritesAndKeepsEditedText() {
        val original = ContactRecord("sys-10", "key", "May", modifiedAtMs = 25L)
        val rows = mutableListOf(original)
        val provider = FakeContactsProvider(records = rows)
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        val visit = requireNotNull(store.openEditContactDraft(original.id))
        store.updateDraftField(visit, ContactDraftField.NAME, "May Lee")
        rows[0] = original.copy(modifiedAtMs = 26L)
        assertNull(store.saveDraft(visit))
        assertFalse(store.toggleFavorite(original.id))
        assertTrue(store.requestDeleteContact(original.id))
        assertFalse(store.confirmDeleteContact(original.id))
        store.refreshFromSystemProvider()
        assertNull(store.saveDraft(visit))
        assertEquals("May Lee", store.uiState.value.draft?.displayName)
        assertNotNull(store.uiState.value.draft?.errorMessage)
        assertEquals(original.copy(modifiedAtMs = 26L), rows.single())
    }

    @Test
    fun completedSaveCannotClearAnotherDraftStartedDuringReadback() {
        val provider = FakeContactsProvider()
        val store = ContactsStore(provider)
        val visit = store.openNewContactDraft(prefillName = "First")
        provider.afterRead = { store.openNewContactDraft(prefillName = "Second") }
        val result = store.saveDraft(visit)
        assertEquals("First", result?.displayName)
        assertEquals("Second", store.uiState.value.draft?.displayName)
    }

    @Test
    fun intentParserHandlesViewPickAndInsertIntents() {
        val pick = requireNotNull(ContactsIntentParser.parse(ContactsIntentParser.ACTION_PICK, null))
        assertEquals(ParsedContactsIntent.Mode.PICK_CONTACT, pick.mode)

        val view = requireNotNull(
            ContactsIntentParser.parse(
                ContactsIntentParser.ACTION_VIEW,
                "content://com.android.contacts/contacts/42",
            ),
        )
        assertEquals(ParsedContactsIntent.Mode.VIEW_CONTACT, view.mode)
        assertEquals("sys-42", view.contactId)

        val insert = requireNotNull(
            ContactsIntentParser.parse(
                action = ContactsIntentParser.ACTION_INSERT,
                dataUri = null,
                nameExtra = "Nadia",
                phoneExtra = "4155550177",
                emailExtra = "nadia@alpha.example",
                companyExtra = "Alpha",
                notesExtra = "Met at demo",
            ),
        )
        assertEquals(ParsedContactsIntent.Mode.INSERT_CONTACT, insert.mode)
        assertEquals("Nadia", insert.prefillName)
        assertEquals("4155550177", insert.prefillPhone)
        assertEquals("nadia@alpha.example", insert.prefillEmail)
    }

    @Test
    fun screenActionsContextPublisherAndAgentOpenStaySynchronized() = runTest {
        val provider = FakeContactsProvider(
            records = mutableListOf(
                ContactRecord(
                    id = "sys-7",
                    displayName = "Sam Patel",
                    phones = listOf(ContactPhone("(415) 555-0188")),
                    isFavorite = false,
                ),
            ),
        )
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()

        val caller = Any()
        val actions = ScreenActions<Any, ContactsUiState> { store.contactsScreenSurface(it) }
        val listOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        assertEquals("contacts-list", listOffer.layer)
        val searchId = listOffer.targets.single { it.label == CONTACTS_SEARCH_LABEL }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, searchId, ScreenInput.Fill("Sam")))
        assertEquals("Sam", store.uiState.value.searchQuery)

        val newOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        val newBtnId = newOffer.targets.single { it.label == NEW_CONTACT_LABEL }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, newBtnId, ScreenInput.Press))
        assertNotNull(store.uiState.value.draft)

        val draftOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        assertEquals("contacts-new", draftOffer.layer)
        val nameId = draftOffer.targets.single { it.label == ContactDraftField.NAME.label }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, nameId, ScreenInput.Fill("Kai")))
        assertEquals("Kai", store.uiState.value.draft?.displayName)

        val cancelOffer = requireNotNull(actions.offer(caller, store.uiState.value))
        val cancelId = cancelOffer.targets.single { it.label == CANCEL_DRAFT_LABEL }.id
        assertEquals(true, actions.perform(caller, store.uiState.value, cancelId, ScreenInput.Press))
        assertNull(store.uiState.value.draft)

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openView = VerifiedAgentOpen(
            uri = "alpha://contacts/view/7",
            claimId = "c-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ContactsAgentOpenHandler.apply(store, openView))
        assertEquals("sys-7", store.uiState.value.selectedContactId)
        assertEquals(true to null, replies.last())

        val ctx = ContactsContextBuilder.fromState(store.uiState.value)
        assertEquals("contacts", ctx.view)
        assertEquals("contact_detail", ctx.screen)
        assertEquals("Sam Patel", ctx.summary)
        assertFalse(ctx.toBoundedSnapshotJson().contains("555-0188"))
    }

    @Test
    fun deleteConfirmationSuppressesDirectActionsAndRejectsStaleDraftVisits() = runTest {
        val provider = FakeContactsProvider(
            records = mutableListOf(
                ContactRecord(
                    id = "sys-12",
                    displayName = "Elena Vance",
                    phones = listOf(ContactPhone("(415) 555-0192")),
                    emails = listOf(ContactEmail("elena@alpha.example")),
                ),
            ),
        )
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        val caller = Any()
        val actions = ScreenActions<Any, ContactsUiState> { store.contactsScreenSurface(it) }

        val firstVisit = store.openNewContactDraft()
        assertTrue(store.closeDraft(firstVisit))
        val secondVisit = store.openNewContactDraft()
        assertFalse(store.updateDraftField(firstVisit, ContactDraftField.NAME, "Stale"))
        assertTrue(store.updateDraftField(secondVisit, ContactDraftField.NAME, "Fresh"))
        assertEquals("Fresh", store.uiState.value.draft?.displayName)
        assertTrue(store.closeDraft(secondVisit))

        assertTrue(store.openContact("sys-12"))
        assertNotNull(actions.offer(caller, store.uiState.value))
        assertTrue(store.requestDeleteContact("sys-12"))
        assertNull(actions.offer(caller, store.uiState.value))
        store.cancelDeleteContact()
        assertNotNull(actions.offer(caller, store.uiState.value))

        val formatted = ContactsOrganizer.formatShareText(store.uiState.value.selectedContact!!)
        assertTrue(formatted.contains("Elena Vance"))
        assertTrue(formatted.contains("(415) 555-0192"))
    }

    @Test
    fun recipientResolverAutoSelectsSingleMatchAndSurfacesCrispDisambiguationForMultipleMatches() = runTest {
        val shaw = ContactRecord(
            id = "sys-42",
            displayName = "Shaw Walters",
            phones = listOf(
                ContactPhone("(415) 555-0142", PhoneKind.MOBILE.label, PhoneKind.MOBILE),
                ContactPhone("+14155550142", PhoneKind.WORK.label, PhoneKind.WORK),
            ),
        )
        val bradshaw = ContactRecord(
            id = "sys-43",
            displayName = "Bradshaw",
            phones = listOf(ContactPhone("(415) 555-0188")),
        )
        val duplicateSyncedShaw = ContactRecord(
            id = "sys-44",
            displayName = "Shaw Walters",
            phones = listOf(ContactPhone("415-555-0142")),
        )

        val sole = ContactRecipientResolver.resolve(
            contacts = listOf(shaw, bradshaw, duplicateSyncedShaw),
            query = "shaw",
            requirePhone = true,
        )
        assertTrue(sole is ContactDisambiguationResult.Exact)
        assertEquals("sys-42", (sole as ContactDisambiguationResult.Exact).choice.contact.id)

        val shawLin = ContactRecord(
            id = "sys-45",
            displayName = "Shaw Lin",
            phones = listOf(ContactPhone("(415) 555-0199")),
        )
        val ambiguous = ContactRecipientResolver.resolve(
            contacts = listOf(shaw, bradshaw, shawLin),
            query = "shaw",
            requirePhone = true,
        )
        assertTrue(ambiguous is ContactDisambiguationResult.Ambiguous)
        assertEquals(
            listOf("Shaw Lin", "Shaw Walters"),
            (ambiguous as ContactDisambiguationResult.Ambiguous).choices.map { it.contact.displayName },
        )

        val provider = FakeContactsProvider(records = mutableListOf(shaw, bradshaw))
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openSingleShaw = VerifiedAgentOpen(
            uri = "alpha://contacts/view/shaw",
            claimId = "c-shaw-1",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ContactsAgentOpenHandler.apply(store, openSingleShaw))
        assertEquals("sys-42", store.uiState.value.selectedContactId)
        assertNull(store.uiState.value.pendingDisambiguation)
        assertEquals(true to null, replies.last())

        val multiProvider = FakeContactsProvider(records = mutableListOf(shaw, bradshaw, shawLin))
        val multiStore = ContactsStore(multiProvider)
        multiStore.refreshFromSystemProvider()

        val openMultiShaw = VerifiedAgentOpen(
            uri = "alpha://contacts/resolve?q=shaw",
            claimId = "c-shaw-2",
            ticket = 3,
            nonce = "n-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ContactsAgentOpenHandler.apply(multiStore, openMultiShaw))
        assertNull(multiStore.uiState.value.selectedContactId)
        val pending = requireNotNull(multiStore.uiState.value.pendingDisambiguation)
        assertEquals(listOf("Shaw Lin", "Shaw Walters"), pending.choices.map { it.contact.displayName })

        val disambigCtx = ContactsContextBuilder.fromState(multiStore.uiState.value)
        assertEquals("contact_disambiguation", disambigCtx.screen)
        assertFalse(disambigCtx.toBoundedSnapshotJson().contains("555-0199"))

        val caller = Any()
        val actions = ScreenActions<Any, ContactsUiState> { multiStore.contactsScreenSurface(it) }
        val offer = requireNotNull(actions.offer(caller, multiStore.uiState.value))
        assertEquals("contacts-disambiguation", offer.layer)
        val shawLinId = offer.targets.single { it.label == "Shaw Lin" }.id
        assertEquals(true, actions.perform(caller, multiStore.uiState.value, shawLinId, ScreenInput.Press))
        assertEquals("sys-45", multiStore.uiState.value.selectedContactId)
        assertNull(multiStore.uiState.value.pendingDisambiguation)
    }

    @Test
    fun externalRoutesKeepAnUnfinishedContactAndCannotChangeAPicker() {
        val store = ContactsStore(FakeContactsProvider())
        val visit = store.openNewContactDraft("In progress")
        store.updateDraftField(visit, ContactDraftField.NOTES, "Keep this")
        val draft = store.uiState.value.draft
        store.refreshFromSystemProvider()
        for (route in listOf("new?name=Other", "search?q=Other", "all", "view?id=other")) {
            val request = VerifiedAgentOpen(
                uri = "alpha://contacts/$route",
                claimId = "attempt",
                ticket = 1,
                nonce = "test",
                payload = null,
                replySink = AgentOpenReplySink { _, switched, _, err ->
                    assertFalse(switched)
                    assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, err)
                },
            )
            assertFalse(ContactsAgentOpenHandler.apply(store, request))
            assertEquals(draft, store.uiState.value.draft)
        }
        store.closeDraft(visit)
        assertTrue(store.acceptsExternalNavigation())
        store.setPickerMode(true)
        assertFalse(store.acceptsExternalNavigation())
    }

    @Test
    fun agentOpenFailedViewClearsPreviouslyOpenContactDetailAndDraft() {
        val provider = FakeContactsProvider(
            records = mutableListOf(
                ContactRecord(
                    id = "sys-7",
                    displayName = "Sam Patel",
                    phones = listOf(ContactPhone("(415) 555-0188")),
                ),
            ),
        )
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        assertTrue(store.openContact("sys-7"))
        assertEquals("sys-7", store.uiState.value.selectedContactId)

        var errCode: String? = null
        val missingView = VerifiedAgentOpen(
            uri = "alpha://contacts/view?q=Nonexistent%20Person",
            claimId = "c-missing",
            ticket = 1,
            nonce = "n-missing",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> errCode = err },
        )
        assertFalse(ContactsAgentOpenHandler.apply(store, missingView))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, errCode)
        assertNull(store.uiState.value.selectedContactId)
        assertNull(store.uiState.value.draft)
    }

    @Test
    fun assembleContactsPreservesPhotoAndThumbnailUrisAndNormalizesBlankUrisToNull() {
        val assembled = ContactsProviderMappers.assembleContacts(
            baseRows = listOf(
                RawContactBaseRow(
                    contactId = "42",
                    lookupKey = "k-42",
                    displayName = "Maya Lin",
                    starred = true,
                    photoUri = "content://com.android.contacts/contacts/42/photo",
                    photoThumbnailUri = "content://com.android.contacts/contacts/42/thumb",
                ),
                RawContactBaseRow(
                    contactId = "43",
                    lookupKey = "k-43",
                    displayName = "Sam Patel",
                    starred = false,
                    photoUri = "   ",
                    photoThumbnailUri = "",
                ),
            ),
            phoneRows = listOf(
                RawContactPhoneRow("42", "+14155550142", PhoneKind.MOBILE.androidType),
                RawContactPhoneRow("43", "+14155550188", PhoneKind.MOBILE.androidType),
            ),
            emailRows = emptyList(),
        )
        assertEquals(2, assembled.size)
        val maya = assembled.first { it.displayName == "Maya Lin" }
        assertEquals(42L, maya.numericContactId)
        assertEquals("content://com.android.contacts/contacts/42/photo", maya.photoUri)
        assertEquals("content://com.android.contacts/contacts/42/thumb", maya.photoThumbnailUri)

        val sam = assembled.first { it.displayName == "Sam Patel" }
        assertEquals(43L, sam.numericContactId)
        assertNull(sam.photoUri)
        assertNull(sam.photoThumbnailUri)
    }
}
