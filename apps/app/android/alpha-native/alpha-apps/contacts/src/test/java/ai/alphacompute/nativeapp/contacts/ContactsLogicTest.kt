package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsLogicTest {

    // spec/app/contacts/index.md, "Call and Message open Phone or Messages with the number filled in, and do nothing else"
    @Test
    fun detailSharesActionsOnlyForOneUnambiguousDestinationOfThatKind() {
        val phone = ContactPhone("5550101")
        val email = ContactEmail("one@example.invalid")
        val card = ContactRecord("one", displayName = "Ada", phones = listOf(phone), emails = listOf(email))
        assertEquals(phone.number, card.singlePhone)
        assertEquals(email.address, card.singleEmail)

        val numbers = card.copy(phones = listOf(phone, ContactPhone("5550102")))
        assertNull(numbers.singlePhone)
        assertEquals(phone.number, numbers.primaryPhone)
        assertEquals(email.address, numbers.singleEmail)
        val addresses = card.copy(emails = listOf(email, ContactEmail("two@example.invalid")))
        assertNull(addresses.singleEmail)
        assertEquals(email.address, addresses.primaryEmail)
        assertEquals(phone.number, addresses.singlePhone)

        assertNull(card.copy(phones = listOf(phone, phone)).singlePhone)
        assertNull(card.copy(emails = listOf(email, email)).singleEmail)
        assertNull(card.copy(phones = listOf(ContactPhone(" "))).singlePhone)
        assertNull(card.copy(emails = listOf(ContactEmail(" "))).singleEmail)
        assertNull(card.copy(phones = emptyList()).singlePhone)
        assertNull(card.copy(emails = emptyList()).singleEmail)
    }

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

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    @Test
    fun startsEmptyWithoutFakeSeedContactsOnFreshDevice() = runTest {
        val ungranted = ContactsStore(NoOpContactsSystemProvider())
        ungranted.refreshFromSystemProvider()
        assertTrue(ungranted.uiState.value.contacts.isEmpty())
        assertEquals(ContactsDataSource.PERMISSION_REQUIRED, ungranted.uiState.value.dataSource)
        val caller = Any()
        val actions = ScreenActions<Any, ContactsScreenFrame> { ungranted.contactsScreenSurface(it) { _, _ -> null } }
        fun frame(vararg targets: ContactsPlacement.Target) = ContactsScreenFrame(ungranted.uiState.value, null, targets.toSet())
        assertNull(actions.offer(caller, frame(ContactsPlacement.Button.NEW)))
        val denied = frame(ContactsPlacement.Button.NEW, ContactsPlacement.PermissionHeading)
        val notice = requireNotNull(actions.offer(caller, denied))
        val title = notice.targets.single()
        assertEquals("contacts-permission", notice.layer)
        assertEquals("heading", title.role)
        assertEquals(false, actions.perform(caller, denied, title.id, ScreenInput.Press))
        assertEquals(false, actions.perform(caller, denied, title.id, ScreenInput.Fill("Ada")))
        assertNull(ungranted.uiState.value.draft)
        ungranted.setPickerMode(true)
        assertNull(actions.offer(caller, frame(ContactsPlacement.PermissionHeading)))
        assertNull(actions.offer(caller, denied))

        val grantedEmpty = ContactsStore(FakeContactsProvider())
        grantedEmpty.refreshFromSystemProvider()
        assertTrue(grantedEmpty.uiState.value.contacts.isEmpty())
        assertEquals(ContactsDataSource.SYSTEM_PROVIDER, grantedEmpty.uiState.value.dataSource)
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    @Test
    fun contactFormattingCannotTurnAnExtensionIntoAnotherSavedDestination() {
        val numbers = listOf("41555501 ext. 23", "4155550123", "+1 415 555 0100;ext=2", "555+123", "555,123")
        val contact = ContactsProviderMappers.assembleContacts(
            baseRows = listOf(RawContactBaseRow("10", "lk-10", "Ada", false)),
            phoneRows = numbers.map { RawContactPhoneRow("10", it, PhoneKind.MOBILE.androidType) },
            emailRows = emptyList(),
            orgRows = emptyList(),
            notesByContactId = emptyMap(),
            addressesByContactId = emptyMap(),
        ).single()
        assertEquals(numbers.size, contact.phones.size)
        assertEquals(numbers.first(), contact.phones.first().number)
        assertEquals(listOf("", "4155550123", "", "", ""), contact.phones.map { ContactsOrganizer.dialableNumber(it.number) })
        assertEquals("*67#", ContactsOrganizer.dialableNumber("*67#"))
        assertEquals("", ContactsOrganizer.dialableNumber("1".repeat(41)))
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

        val lookupView = requireNotNull(
            ContactsIntentParser.parse(
                ContactsIntentParser.ACTION_VIEW,
                "content://com.android.contacts/contacts/lookup/0r42-abc/42",
            ),
        )
        assertEquals(ParsedContactsIntent.Mode.VIEW_CONTACT, lookupView.mode)
        assertEquals("sys-42", lookupView.contactId)

        val showOrCreate = requireNotNull(
            ContactsIntentParser.parse(
                action = ContactsIntentParser.ACTION_SHOW_OR_CREATE,
                dataUri = "tel:%2B14155550142",
            ),
        )
        assertEquals(ParsedContactsIntent.Mode.SHOW_OR_CREATE_CONTACT, showOrCreate.mode)
        assertEquals("+14155550142", showOrCreate.prefillPhone)

        val showOrCreateFallback = requireNotNull(
            ContactsIntentParser.parse(
                action = ContactsIntentParser.ACTION_SHOW_OR_CREATE,
                dataUri = null,
                phoneExtra = "(415) 555-0188",
            ),
        )
        assertEquals(ParsedContactsIntent.Mode.SHOW_OR_CREATE_CONTACT, showOrCreateFallback.mode)
        assertEquals("(415) 555-0188", showOrCreateFallback.prefillPhone)
        assertNull(ContactsIntentParser.parse(ContactsIntentParser.ACTION_SHOW_OR_CREATE, "tel:   "))

        val provider = FakeContactsProvider(
            records = mutableListOf(
                ContactRecord(
                    id = "sys-10",
                    displayName = "Maya Lin",
                    phones = listOf(ContactPhone("+1 (415) 555-0142")),
                ),
                ContactRecord(
                    id = "sys-11",
                    displayName = "London Office",
                    phones = listOf(ContactPhone("+44 20 5555 0142")),
                ),
            ),
        )
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()
        assertEquals("sys-10", store.findContactIdByPhone("4155550142"))
        assertEquals("sys-10", store.findContactIdByPhone("+14155550142"))
        assertEquals("sys-11", store.findContactIdByPhone("+442055550142"))
        assertNull(store.findContactIdByPhone("+1 205 555 0142"))
        assertNull(store.findContactIdByPhone("Unknown"))
    }

    // spec/app/contacts/index.md, "Story: Add or change a contact"
    @Test
    fun screenActionsContextPublisherAndAgentOpenStaySynchronized() = runTest {
        val records = mutableListOf(
            ContactRecord(
                id = "sys-7",
                displayName = "Sam Patel",
                phones = listOf(ContactPhone("(415) 555-0188")),
                isFavorite = true,
            ),
        )
        val provider = FakeContactsProvider(records = records)
        val store = ContactsStore(provider)
        store.refreshFromSystemProvider()

        val caller = Any()
        val searchPills = SearchPillFrames<ContactsUiState> { it.searchQuery }
        var drawnQuery = ""
        val pill = MountedSearchPill {
            SearchPillDrawing(drawnQuery, clearVisible = drawnQuery.isNotEmpty(), emptyHintVisible = drawnQuery.isEmpty())
        }
        searchPills.foregroundChanged(true)
        searchPills.placed(pill, true)
        var showName = true
        var directoryRows = setOf(ContactsPlacement.Row("sys-7", 1))
        val phoneWork = ContactsPlacement.PhoneType(PhoneKind.WORK)
        val emailWork = ContactsPlacement.EmailType(EmailKind.WORK)
        var visibleKinds: Set<ContactsPlacement.Target> = setOf(
            ContactsPlacement.PhoneType(PhoneKind.MOBILE), phoneWork,
            ContactsPlacement.EmailType(EmailKind.PERSONAL), emailWork,
        )
        fun draw(): ContactsScreenFrame {
            val state = store.uiState.value
            val targets: Set<ContactsPlacement.Target> = when {
                state.draft != null -> buildSet {
                    add(ContactsPlacement.Button.CANCEL)
                    if (showName) add(ContactsPlacement.Field(ContactDraftField.NAME))
                    addAll(visibleKinds)
                }
                state.selectedContactId != null -> setOf(ContactsPlacement.Button.BACK, ContactsPlacement.Button.EDIT)
                else -> buildSet {
                    add(ContactsPlacement.Button.NEW)
                    if (state.showsFilters) add(ContactsPlacement.Button.FILTERS)
                    addAll(directoryRows)
                }
            }
            return ContactsScreenFrame(
                state,
                searchPills.capture(state.takeIf { it.draft == null && it.selectedContactId == null }),
                targets,
            )
        }
        var frame = draw()
        val actions = ScreenActions<Any, ContactsScreenFrame> { before ->
            store.contactsScreenSurface(before) { expected, matches ->
                frame = draw()
                true.takeIf { frame.state === expected && matches(frame) }
            }
        }
        fun offer() = requireNotNull(actions.offer(caller, frame))
        fun selectedLabels() = offer().targets.filter { it.role == "selected" }.map { it.label }.toSet()
        suspend fun press(label: String): Boolean? =
            actions.perform(caller, frame, offer().targets.single { it.label == label }.id, ScreenInput.Press)

        val listOffer = offer()
        assertEquals("contacts-list", listOffer.layer)
        assertFalse(listOffer.targets.any { "Sam Patel" in it.label || "555-0188" in it.label })
        val searchId = listOffer.targets.single { it.label == CONTACTS_SEARCH_LABEL }.id
        val fill = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(caller, frame, searchId, ScreenInput.Fill("Sam"))
        }
        assertFalse(fill.isCompleted)
        drawnQuery = "Sam"
        frame = draw()
        assertEquals(true, fill.await())
        assertEquals("Sam", store.uiState.value.searchQuery)

        assertEquals(setOf(ContactsFilter.ALL.label), selectedLabels())
        assertEquals(false, press(ContactsFilter.ALL.label))
        val favorites = offer().targets.single { it.label == ContactsFilter.FAVORITES.label }
        assertEquals(true, press(ContactsFilter.FAVORITES.label))
        assertEquals("contacts-favorites", offer().layer)
        assertEquals(setOf(ContactsFilter.FAVORITES.label), selectedLabels())
        assertEquals(false, press(ContactsFilter.FAVORITES.label))
        assertEquals(false, actions.perform(caller, frame, favorites.id, ScreenInput.Press))
        assertEquals("Sam", store.uiState.value.searchQuery)
        val clear = async(start = CoroutineStart.UNDISPATCHED) { press(CLEAR_SEARCH_LABEL) }
        assertFalse(clear.isCompleted)
        drawnQuery = ""
        frame = draw()
        assertEquals(true, clear.await())
        assertTrue(store.uiState.value.searchQuery.isEmpty())
        assertEquals(true, press(NEW_CONTACT_LABEL))
        assertNotNull(store.uiState.value.draft)

        val draftOffer = offer()
        assertEquals("contacts-new", draftOffer.layer)
        val nameId = draftOffer.targets.single { it.label == ContactDraftField.NAME.label }.id
        assertEquals(true, actions.perform(caller, frame, nameId, ScreenInput.Fill("Kai")))
        assertEquals("Kai", store.uiState.value.draft?.displayName)
        assertEquals(setOf("Phone Mobile", "Email Personal"), selectedLabels())
        assertFalse(offer().targets.any { it.label == "Phone Home" || it.label == "Email Other" })
        val currentKind = offer().targets.single { it.label == "Phone Mobile" }
        assertEquals(false, actions.perform(caller, frame, currentKind.id, ScreenInput.Press))
        val scrolledAway = offer().targets.single { it.label == "Phone Work" }
        visibleKinds = visibleKinds - phoneWork
        frame = draw()
        assertEquals(false, actions.perform(caller, frame, scrolledAway.id, ScreenInput.Press))
        assertEquals(PhoneKind.MOBILE, store.uiState.value.draft?.phoneKind)
        visibleKinds = visibleKinds + phoneWork
        frame = draw()
        val beforeKinds = requireNotNull(store.uiState.value.draft)
        assertEquals(true, press("Phone Work"))
        assertEquals(setOf("Phone Work", "Email Personal"), selectedLabels())
        assertEquals(true, press("Email Work"))
        assertEquals(setOf("Phone Work", "Email Work"), selectedLabels())
        assertEquals(beforeKinds.copy(phoneKind = PhoneKind.WORK, emailKind = EmailKind.WORK), store.uiState.value.draft)

        assertEquals(true, press(CANCEL_DRAFT_LABEL))
        assertNull(store.uiState.value.draft)
        assertEquals(true, press("Open contact in position 1"))
        assertEquals("contacts-detail", offer().layer)
        assertEquals(true, press(EDIT_CONTACT_LABEL))
        assertEquals("contacts-edit", offer().layer)
        assertTrue(offer().targets.none { it.label == "Phone Work" || it.label == "Email Work" })
        val editNameId = offer().targets.single { it.label == ContactDraftField.NAME.label }.id
        showName = false
        assertNull(actions.perform(caller, frame, editNameId, ScreenInput.Fill("Kai Patel")))
        assertEquals("Kai Patel", store.uiState.value.draft?.displayName)
        assertTrue(offer().targets.none { it.label == ContactDraftField.NAME.label })
        assertEquals(true, press(CANCEL_DRAFT_LABEL))
        assertEquals("Sam Patel", store.uiState.value.selectedContact?.displayName)
        assertEquals(true, press(CLOSE_CONTACT_LABEL))
        assertEquals("contacts-favorites", offer().layer)
        assertEquals("Sam Patel", provider.readContacts()?.single()?.displayName)

        records += (1..139).map { ContactRecord(id = "sys-${it + 100}", displayName = "Taylor $it") }
        store.refreshFromSystemProvider()
        frame = draw()
        assertEquals(true, press(ContactsFilter.ALL.label))
        assertEquals(setOf(ContactsFilter.ALL.label), selectedLabels())
        val previous = offer().targets.single { it.label == "Open contact in position 1" }
        val contacts = store.uiState.value.contacts
        directoryRows = (140 downTo 61).mapTo(mutableSetOf()) { ContactsPlacement.Row(contacts[it - 1].id, it) }
        frame = draw()
        assertEquals(false, actions.perform(caller, frame, previous.id, ScreenInput.Press))
        val anchors = listOf(CONTACTS_SEARCH_LABEL, ContactsFilter.ALL.label, ContactsFilter.FAVORITES.label, NEW_CONTACT_LABEL)
        assertEquals(anchors + (61..136).map { "Open contact in position $it" }, offer().targets.map { it.label })
        for (position in listOf(61, 136)) {
            assertEquals(true, press("Open contact in position $position"))
            assertEquals(contacts[position - 1].id, store.uiState.value.selectedContactId)
            assertEquals(true, press(CLOSE_CONTACT_LABEL))
        }

        directoryRows = emptySet()
        assertEquals(true, press(ContactsFilter.FAVORITES.label))
        val all = offer().targets.single { it.label == ContactsFilter.ALL.label }
        assertTrue(store.toggleFavorite("sys-7"))
        assertEquals(false, actions.perform(caller, frame, all.id, ScreenInput.Press))
        frame = draw()
        assertEquals(setOf(ContactsFilter.FAVORITES.label), selectedLabels())
        assertEquals(true, press(ContactsFilter.ALL.label))
        assertEquals("contacts-list", offer().layer)
        assertTrue(offer().targets.none { target -> ContactsFilter.entries.any { it.label == target.label } })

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
        assertEquals("Sam Patel", store.uiState.value.selectedContact?.displayName)
        assertEquals("Contact details", ctx.summary)
        assertEquals("alpha://contacts/view", ctx.route)
        assertNull(ctx.focusedEntityId)
        assertTrue(ctx.metadata.isEmpty())
        val wire = ctx.toBoundedSnapshotJson()
        assertFalse(wire.contains("Sam Patel"))
        assertFalse(wire.contains("555-0188"))
        assertFalse(wire.contains("sys-7"))
    }

    // spec/app/contacts/index.md, "Story: Look at one contact"
    @Test
    fun contactContextWithholdsNumberAndAddressUsedAsDisplayName() {
        for (value in listOf("(415) 555-0192", "elena@alpha.example")) {
            val contact = ContactRecord(id = "sys-12", displayName = value)
            val selected = ContactsUiState(contacts = listOf(contact), selectedContactId = contact.id)
            val editing = selected.copy(draft = ContactDraft(1L, editingContactId = contact.id, displayName = value))
            for (state in listOf(selected, editing)) {
                val context = ContactsContextBuilder.fromState(state)
                assertNull(context.focusedEntityId)
                assertFalse(context.toBoundedSnapshotJson().contains(value))
                assertFalse(context.route.contains(contact.id))
            }
            assertTrue(ContactsContextBuilder.fromState(selected.copy(isPickerMode = true)).sensitive)
        }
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
        val actions = ScreenActions<Any, ContactsScreenFrame> { store.contactsScreenSurface(it) { _, _ -> null } }
        fun detailFrame() = ContactsScreenFrame(store.uiState.value, null, setOf(ContactsPlacement.Button.BACK))

        val firstVisit = store.openNewContactDraft()
        assertTrue(store.closeDraft(firstVisit))
        val secondVisit = store.openNewContactDraft()
        assertFalse(store.updateDraftField(firstVisit, ContactDraftField.NAME, "Stale"))
        assertTrue(store.updateDraftField(secondVisit, ContactDraftField.NAME, "Fresh"))
        assertEquals("Fresh", store.uiState.value.draft?.displayName)
        assertTrue(store.closeDraft(secondVisit))

        assertTrue(store.openContact("sys-12"))
        assertNotNull(actions.offer(caller, detailFrame()))
        assertTrue(store.requestDeleteContact("sys-12"))
        assertNull(actions.offer(caller, detailFrame()))
        val review = ContactsContextBuilder.fromState(store.uiState.value)
        assertTrue(review.sensitive)
        assertNull(review.focusedEntityId)
        assertFalse(review.toBoundedSnapshotJson().contains("Elena Vance"))
        store.cancelDeleteContact()
        assertFalse(ContactsContextBuilder.fromState(store.uiState.value).sensitive)
        assertNotNull(actions.offer(caller, detailFrame()))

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
        assertTrue(disambigCtx.sensitive)
        assertFalse(disambigCtx.toBoundedSnapshotJson().contains("555-0199"))

        val caller = Any()
        val actions = ScreenActions<Any, ContactsScreenFrame> { multiStore.contactsScreenSurface(it) { _, _ -> null } }
        val covered = ContactsScreenFrame(multiStore.uiState.value, null, setOf(ContactsPlacement.Button.NEW))
        assertNull(actions.offer(caller, covered))
        assertTrue(multiStore.selectDisambiguatedContact("sys-45"))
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
