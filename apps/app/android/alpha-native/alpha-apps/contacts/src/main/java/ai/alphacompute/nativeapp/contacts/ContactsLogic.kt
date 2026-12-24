package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.ipc.AlphaDialHandoff
import ai.alphacompute.nativeapp.common.canonicalPhoneKey
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ContactsFilter(val label: String) {
    ALL("All"),
    FAVORITES("Favorites"),
}

enum class ContactsDataSource {
    PERMISSION_REQUIRED,
    SYSTEM_PROVIDER,
}

enum class PhoneKind(val label: String, val androidType: Int) {
    MOBILE("Mobile", 2),
    HOME("Home", 1),
    WORK("Work", 3),
    OTHER("Other", 7),
    ;

    companion object {
        fun fromAndroidType(type: Int): PhoneKind = when (type) {
            1 -> HOME
            3 -> WORK
            2 -> MOBILE
            else -> OTHER
        }
    }
}

enum class EmailKind(val label: String, val androidType: Int) {
    PERSONAL("Personal", 1),
    WORK("Work", 2),
    OTHER("Other", 3),
    ;

    companion object {
        fun fromAndroidType(type: Int): EmailKind = when (type) {
            1 -> PERSONAL
            2 -> WORK
            else -> OTHER
        }
    }
}

data class ContactPhone(
    val number: String,
    val label: String = PhoneKind.MOBILE.label,
    val type: PhoneKind = PhoneKind.MOBILE,
    val androidType: Int = type.androidType,
)

data class ContactEmail(
    val address: String,
    val label: String = EmailKind.PERSONAL.label,
    val type: EmailKind = EmailKind.PERSONAL,
    val androidType: Int = type.androidType,
)

data class ContactRecord(
    val id: String,
    val lookupKey: String? = null,
    val displayName: String,
    val phones: List<ContactPhone> = emptyList(),
    val emails: List<ContactEmail> = emptyList(),
    val company: String = "",
    val jobTitle: String = "",
    val address: String = "",
    val notes: String = "",
    val isFavorite: Boolean = false,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
    val modifiedAtMs: Long? = null,
) {
    val primaryPhone: String?
        get() = phones.firstOrNull { it.number.isNotBlank() }?.number

    val primaryEmail: String?
        get() = emails.firstOrNull { it.address.isNotBlank() }?.address

    internal val singlePhone: String?
        get() = phones.singleOrNull()?.number?.takeIf { it == primaryPhone }

    internal val singleEmail: String?
        get() = emails.singleOrNull()?.address?.takeIf { it == primaryEmail }

    val subtitle: String
        get() = when {
            jobTitle.isNotBlank() && company.isNotBlank() -> "$jobTitle at $company"
            company.isNotBlank() -> company
            jobTitle.isNotBlank() -> jobTitle
            primaryPhone != null -> primaryPhone!!
            primaryEmail != null -> primaryEmail!!
            else -> "No details"
        }

    val numericContactId: Long?
        get() = id.removePrefix("sys-").toLongOrNull()
}

data class ContactDraft(
    val visit: Long,
    val editingContactId: String? = null,
    internal val original: ContactRecord? = null,
    val displayName: String = "",
    val phoneNumber: String = "",
    val phoneKind: PhoneKind = PhoneKind.MOBILE,
    val secondaryPhoneNumber: String = "",
    val email: String = "",
    val emailKind: EmailKind = EmailKind.PERSONAL,
    val company: String = "",
    val jobTitle: String = "",
    val address: String = "",
    val notes: String = "",
    val isFavorite: Boolean = false,
    val errorMessage: String? = null,
) {
    val isEditing: Boolean
        get() = editingContactId != null

    val canSave: Boolean
        get() = displayName.trim().isNotEmpty() || phoneNumber.trim().isNotEmpty() || email.trim().isNotEmpty()
}

enum class ContactDraftField(val label: String) {
    NAME("Name"),
    PHONE("Phone"),
    SECONDARY_PHONE("Second phone (optional)"),
    EMAIL("Email"),
    COMPANY("Company"),
    JOB_TITLE("Job title"),
    ADDRESS("Address"),
    NOTES("Notes"),
}

data class ContactsPermissionsSnapshot(
    val readContacts: Boolean = false,
    val writeContacts: Boolean = false,
)

data class ContactMatchChoice(
    val contact: ContactRecord,
    val phone: ContactPhone? = contact.phones.firstOrNull(),
)

sealed interface ContactDisambiguationResult {
    data object None : ContactDisambiguationResult
    data class Exact(val choice: ContactMatchChoice) : ContactDisambiguationResult
    data class Ambiguous(
        val query: String,
        val choices: List<ContactMatchChoice>,
    ) : ContactDisambiguationResult
}

data class PendingContactDisambiguation(
    val query: String,
    val choices: List<ContactMatchChoice>,
)

data class ContactsUiState(
    val contacts: List<ContactRecord> = emptyList(),
    val filter: ContactsFilter = ContactsFilter.ALL,
    val searchQuery: String = "",
    val selectedContactId: String? = null,
    val draft: ContactDraft? = null,
    val pendingDeleteContactId: String? = null,
    val pendingDisambiguation: PendingContactDisambiguation? = null,
    val isPickerMode: Boolean = false,
    val dataSource: ContactsDataSource = ContactsDataSource.PERMISSION_REQUIRED,
    val permissions: ContactsPermissionsSnapshot = ContactsPermissionsSnapshot(),
    val statusBanner: String? = null,
) {
    val selectedContact: ContactRecord?
        get() = selectedContactId?.let { id -> contacts.firstOrNull { it.id == id } }

    val pendingDeleteContact: ContactRecord?
        get() = pendingDeleteContactId?.let { id -> contacts.firstOrNull { it.id == id } }

    val favoriteContacts: List<ContactRecord>
        get() = contacts.filter { it.isFavorite }
}

data class ParsedContactsIntent(
    val mode: Mode,
    val contactId: String? = null,
    val prefillName: String = "",
    val prefillPhone: String = "",
    val prefillEmail: String = "",
    val prefillCompany: String = "",
    val prefillNotes: String = "",
) {
    enum class Mode {
        VIEW_CONTACT,
        PICK_CONTACT,
        INSERT_CONTACT,
        SHOW_OR_CREATE_CONTACT,
    }
}

object ContactsIntentParser {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_PICK = "android.intent.action.PICK"
    const val ACTION_INSERT = "android.intent.action.INSERT"
    const val ACTION_SHOW_OR_CREATE = "com.android.contacts.action.SHOW_OR_CREATE_CONTACT"
    const val EXTRA_FINISH_ON_SAVE_COMPLETED = "finishActivityOnSaveCompleted"

    fun parse(
        action: String?,
        dataUri: String?,
        nameExtra: String? = null,
        phoneExtra: String? = null,
        emailExtra: String? = null,
        companyExtra: String? = null,
        notesExtra: String? = null,
    ): ParsedContactsIntent? {
        return when (action) {
            ACTION_PICK -> ParsedContactsIntent(mode = ParsedContactsIntent.Mode.PICK_CONTACT)
            ACTION_INSERT -> ParsedContactsIntent(
                mode = ParsedContactsIntent.Mode.INSERT_CONTACT,
                prefillName = nameExtra?.trim().orEmpty(),
                prefillPhone = phoneExtra?.trim().orEmpty(),
                prefillEmail = emailExtra?.trim().orEmpty(),
                prefillCompany = companyExtra?.trim().orEmpty(),
                prefillNotes = notesExtra?.trim().orEmpty(),
            )
            ACTION_SHOW_OR_CREATE -> {
                val phone = extractPhoneFromTelUri(dataUri) ?: phoneExtra?.trim()?.takeIf { it.isNotEmpty() }
                if (phone != null) {
                    ParsedContactsIntent(
                        mode = ParsedContactsIntent.Mode.SHOW_OR_CREATE_CONTACT,
                        prefillName = nameExtra?.trim().orEmpty(),
                        prefillPhone = phone,
                        prefillEmail = emailExtra?.trim().orEmpty(),
                        prefillCompany = companyExtra?.trim().orEmpty(),
                        prefillNotes = notesExtra?.trim().orEmpty(),
                    )
                } else {
                    null
                }
            }
            ACTION_VIEW -> {
                val id = extractContactIdFromUri(dataUri)
                if (id != null) {
                    ParsedContactsIntent(
                        mode = ParsedContactsIntent.Mode.VIEW_CONTACT,
                        contactId = "sys-$id",
                    )
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun extractPhoneFromTelUri(rawUri: String?): String? {
        val cleaned = rawUri?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val sep = cleaned.indexOf(':')
        if (sep <= 0 || !cleaned.substring(0, sep).equals("tel", ignoreCase = true)) return null
        val encoded = cleaned.substring(sep + 1).substringBefore('?').substringBefore('#').trim()
        if (encoded.isEmpty()) return null
        val decoded = decodePercentUtf8(encoded).trim()
        return decoded.takeIf { it.isNotEmpty() }
    }

    private fun decodePercentUtf8(raw: String): String {
        if (!raw.contains('%')) return raw
        val out = java.io.ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%' && i + 2 < raw.length) {
                val hi = raw[i + 1].digitToIntOrNull(16)
                val lo = raw[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            i += 1
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun extractContactIdFromUri(rawUri: String?): String? {
        val cleaned = rawUri?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val segments = cleaned.substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
        val last = segments.lastOrNull() ?: return null
        return if (last.all { it.isDigit() }) last else null
    }
}

object ContactsOrganizer {
    fun digitsOnly(input: String): String = input.filter { it.isDigit() }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    fun dialableNumber(input: String): String = AlphaDialHandoff.dialText(input)

    fun formatPhoneNumber(raw: String): String {
        val trimmed = raw.trim()
        val number = dialableNumber(trimmed)
        val hasPlus = number.startsWith("+")
        val digits = number.removePrefix("+")
        if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return trimmed
        return when {
            !hasPlus && digits.length == 10 ->
                "(${digits.substring(0, 3)}) ${digits.substring(3, 6)}-${digits.substring(6)}"
            digits.length == 11 && digits.startsWith("1") ->
                "+1 (${digits.substring(1, 4)}) ${digits.substring(4, 7)}-${digits.substring(7)}"
            hasPlus && digits.length > 10 -> "+$digits"
            else -> trimmed
        }
    }

    fun sectionLetter(displayName: String): Char {
        val initial = Normalizer.normalize(displayName.trim().take(1), Normalizer.Form.NFD)
        val first = initial.firstOrNull()?.uppercaseChar() ?: return '#'
        return if (first in 'A'..'Z') first else '#'
    }

    fun filterContacts(
        contacts: List<ContactRecord>,
        filter: ContactsFilter,
        query: String,
    ): List<ContactRecord> {
        val base = when (filter) {
            ContactsFilter.ALL -> contacts
            ContactsFilter.FAVORITES -> contacts.filter { it.isFavorite }
        }
        val cleanQuery = query.trim().lowercase(Locale.ROOT)
        if (cleanQuery.isEmpty()) {
            return base.sortedBy { it.displayName.lowercase(Locale.ROOT) }
        }
        val queryDigits = digitsOnly(cleanQuery)
        return base.filter { contact ->
            contact.displayName.lowercase(Locale.ROOT).contains(cleanQuery) ||
                contact.company.lowercase(Locale.ROOT).contains(cleanQuery) ||
                contact.jobTitle.lowercase(Locale.ROOT).contains(cleanQuery) ||
                contact.notes.lowercase(Locale.ROOT).contains(cleanQuery) ||
                contact.emails.any { it.address.lowercase(Locale.ROOT).contains(cleanQuery) } ||
                contact.phones.any { phone ->
                    phone.number.lowercase(Locale.ROOT).contains(cleanQuery) ||
                        (queryDigits.isNotEmpty() && digitsOnly(phone.number).contains(queryDigits))
                }
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    fun groupAlphabetically(contacts: List<ContactRecord>): Map<Char, List<ContactRecord>> {
        val grouped = LinkedHashMap<Char, MutableList<ContactRecord>>()
        val sorted = contacts.sortedWith(
            compareBy<ContactRecord> { sectionLetter(it.displayName) == '#' }
                .thenBy { sectionLetter(it.displayName) }
                .thenBy { it.displayName.lowercase(Locale.ROOT) },
        )
        for (contact in sorted) {
            val key = sectionLetter(contact.displayName)
            grouped.getOrPut(key) { mutableListOf() }.add(contact)
        }
        return grouped
    }

    fun availableIndexLetters(grouped: Map<Char, List<ContactRecord>>): List<Char> {
        val keys = grouped.keys.toList()
        return keys.sortedWith(compareBy<Char> { it == '#' }.thenBy { it })
    }

    fun formatShareText(contact: ContactRecord): String {
        val lines = mutableListOf<String>()
        lines += contact.displayName
        if (contact.jobTitle.isNotBlank() || contact.company.isNotBlank()) {
            lines += listOf(contact.jobTitle, contact.company).filter { it.isNotBlank() }.joinToString(" | ")
        }
        contact.phones.forEach { phone ->
            lines += "${phone.label}: ${phone.number}"
        }
        contact.emails.forEach { email ->
            lines += "${email.label}: ${email.address}"
        }
        if (contact.address.isNotBlank()) {
            lines += "Address: ${contact.address}"
        }
        return lines.joinToString("\n")
    }
}

object ContactRecipientResolver {
    private val wordTokenRegex = Regex("[\\p{L}\\p{N}]+")

    fun canonicalPhoneDigits(raw: String): String {
        val digits = ContactsOrganizer.digitsOnly(raw)
        return if (digits.length == 11 && digits.startsWith("1")) digits.substring(1) else digits
    }

    private fun normalizeName(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    private fun wordTokens(raw: String): List<String> =
        wordTokenRegex.findAll(raw.lowercase(Locale.ROOT)).map { it.value }.toList()

    private fun distinctPhones(contact: ContactRecord): List<ContactPhone> {
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<ContactPhone>()
        for (phone in contact.phones) {
            if (phone.number.isBlank()) continue
            val canonical = canonicalPhoneDigits(phone.number).ifEmpty { phone.number.trim().lowercase(Locale.ROOT) }
            if (seen.add(canonical)) {
                result += phone
            }
        }
        return result
    }

    fun resolve(
        contacts: List<ContactRecord>,
        query: String,
        requirePhone: Boolean = false,
    ): ContactDisambiguationResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ContactDisambiguationResult.None

        val normalizedQuery = normalizeName(trimmed)
        val queryDigits = canonicalPhoneDigits(trimmed)
        val queryTokens = wordTokens(trimmed)
        val pool = contacts.filter { !requirePhone || distinctPhones(it).isNotEmpty() }
        if (pool.isEmpty()) return ContactDisambiguationResult.None

        val exactMatches = pool.filter { contact ->
            contact.id == trimmed ||
                contact.id == "sys-$trimmed" ||
                normalizeName(contact.displayName) == normalizedQuery ||
                contact.emails.any { it.address.trim().lowercase(Locale.ROOT) == normalizedQuery } ||
                (queryDigits.length >= 4 && distinctPhones(contact).any { canonicalPhoneDigits(it.number) == queryDigits })
        }

        val wordMatches = if (exactMatches.isNotEmpty() || queryTokens.isEmpty()) {
            emptyList()
        } else {
            pool.filter { contact ->
                val nameTokens = wordTokens(contact.displayName)
                queryTokens.all { qt -> nameTokens.any { nt -> nt == qt } }
            }
        }

        val partialMatches = if (exactMatches.isNotEmpty() || wordMatches.isNotEmpty()) {
            emptyList()
        } else {
            pool.filter { contact ->
                contact.displayName.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    contact.company.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    contact.emails.any { it.address.lowercase(Locale.ROOT).contains(normalizedQuery) } ||
                    (queryDigits.isNotEmpty() && distinctPhones(contact).any { canonicalPhoneDigits(it.number).contains(queryDigits) })
            }
        }

        val winningContacts = when {
            exactMatches.isNotEmpty() -> exactMatches
            wordMatches.isNotEmpty() -> wordMatches
            else -> partialMatches
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }

        if (winningContacts.isEmpty()) return ContactDisambiguationResult.None

        val choices = if (requirePhone) {
            val seenPairs = LinkedHashSet<String>()
            buildList {
                for (contact in winningContacts) {
                    val normalizedName = normalizeName(contact.displayName)
                    for (phone in distinctPhones(contact)) {
                        val canonical = canonicalPhoneDigits(phone.number).ifEmpty { phone.number.trim() }
                        val dedupKey = "$normalizedName|$canonical"
                        if (seenPairs.add(dedupKey)) {
                            add(ContactMatchChoice(contact = contact, phone = phone))
                        }
                    }
                }
            }
        } else {
            val seenContacts = LinkedHashSet<String>()
            buildList {
                for (contact in winningContacts) {
                    val phones = distinctPhones(contact)
                    val primaryCanonical = phones.firstOrNull()?.let { canonicalPhoneDigits(it.number) }.orEmpty()
                    val dedupKey = if (primaryCanonical.isNotEmpty()) {
                        "${normalizeName(contact.displayName)}|$primaryCanonical"
                    } else {
                        contact.id
                    }
                    if (seenContacts.add(dedupKey)) {
                        add(ContactMatchChoice(contact = contact, phone = phones.firstOrNull()))
                    }
                }
            }
        }

        return when (choices.size) {
            0 -> ContactDisambiguationResult.None
            1 -> ContactDisambiguationResult.Exact(choices.single())
            else -> ContactDisambiguationResult.Ambiguous(query = trimmed, choices = choices)
        }
    }
}

class ContactsStore(
    private val systemProvider: ContactsSystemProvider = NoOpContactsSystemProvider(),
    initialContacts: List<ContactRecord> = emptyList(),
) {
    private val _uiState = MutableStateFlow(ContactsUiState(contacts = initialContacts))
    val uiState: StateFlow<ContactsUiState> = _uiState.asStateFlow()

    private var nextDraftVisit = 1L
    private var nextLocalId = 1

    fun discardRevokedRows(perms: ContactsPermissionsSnapshot = systemProvider.permissionsSnapshot()): Boolean {
        if (perms.readContacts) return false
        _uiState.update { state ->
            state.copy(
                permissions = perms,
                dataSource = ContactsDataSource.PERMISSION_REQUIRED,
                contacts = emptyList(),
                selectedContactId = null,
                pendingDeleteContactId = null,
                pendingDisambiguation = null,
                draft = state.draft?.takeUnless { it.isEditing },
                searchQuery = "",
                statusBanner = null,
            )
        }
        return true
    }

    fun refreshFromSystemProvider() {
        if (discardRevokedRows()) return
        val loaded = systemProvider.readContacts()
        val perms = systemProvider.permissionsSnapshot()
        if (discardRevokedRows(perms)) return
        _uiState.update { state ->
            if (loaded == null) {
                return@update state.copy(
                    permissions = perms,
                    pendingDeleteContactId = null,
                    pendingDisambiguation = null,
                    statusBanner = "Could not refresh Contacts. Try again.",
                )
            }
            val selected = state.selectedContact?.takeIf { previous ->
                loaded.any { it.id == previous.id && it.lookupKey == previous.lookupKey }
            }
            val pending = state.pendingDisambiguation?.takeIf { dialog ->
                val records = loaded.associateBy { it.id }
                dialog.choices.all { records[it.contact.id] == it.contact }
            }
            val draft = state.draft
            state.copy(
                contacts = loaded,
                selectedContactId = selected?.id,
                pendingDeleteContactId = state.pendingDeleteContact?.takeIf { it in loaded }?.id,
                pendingDisambiguation = pending,
                draft = if (draft?.original != null && draft.original !in loaded) {
                    draft.copy(errorMessage = "The original contact changed. Reopen it before saving.")
                } else draft,
                permissions = perms,
                dataSource = ContactsDataSource.SYSTEM_PROVIDER,
            )
        }
    }

    fun acceptsExternalNavigation(): Boolean {
        val state = _uiState.value
        if (state.draft != null) {
            _uiState.update { it.copy(statusBanner = "Finish or discard your current contact before opening a link.") }
            return false
        }
        return !state.isPickerMode && state.pendingDeleteContactId == null
    }

    fun setPickerMode(enabled: Boolean) {
        _uiState.update { it.copy(isPickerMode = enabled) }
    }

    fun selectFilter(filter: ContactsFilter) {
        _uiState.update { it.copy(filter = filter, statusBanner = null) }
    }

    fun updateSearch(query: String) {
        replaceSearch(query)
    }

    internal fun replaceSearchOnScreen(before: ContactsUiState, query: String): ContactsUiState? =
        replaceSearch(query, before)

    private fun replaceSearch(query: String, expected: ContactsUiState? = null): ContactsUiState? {
        while (true) {
            val before = _uiState.value
            if (expected != null && before !== expected) return null
            val after = if (before.searchQuery == query) before else before.copy(searchQuery = query)
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    fun findContactIdByPhone(phoneNumber: String): String? {
        val key = canonicalPhoneKey(phoneNumber) ?: return null
        return _uiState.value.contacts.firstOrNull { contact ->
            contact.phones.any { canonicalPhoneKey(it.number) == key }
        }?.id
    }

    fun openContact(contactId: String): Boolean {
        val exists = _uiState.value.contacts.any { it.id == contactId }
        if (!exists) return false
        _uiState.update {
            it.copy(
                selectedContactId = contactId,
                draft = null,
                pendingDeleteContactId = null,
                pendingDisambiguation = null,
                statusBanner = null,
            )
        }
        return true
    }

    fun resolveAndOpenContact(query: String, requirePhone: Boolean = false): ContactDisambiguationResult {
        val result = ContactRecipientResolver.resolve(
            contacts = _uiState.value.contacts,
            query = query,
            requirePhone = requirePhone,
        )
        when (result) {
            is ContactDisambiguationResult.Exact -> {
                openContact(result.choice.contact.id)
            }
            is ContactDisambiguationResult.Ambiguous -> {
                _uiState.update {
                    it.copy(
                        selectedContactId = null,
                        draft = null,
                        pendingDeleteContactId = null,
                        pendingDisambiguation = PendingContactDisambiguation(
                            query = result.query,
                            choices = result.choices,
                        ),
                        statusBanner = null,
                    )
                }
            }
            ContactDisambiguationResult.None -> {
                _uiState.update { it.copy(pendingDisambiguation = null) }
            }
        }
        return result
    }

    fun selectDisambiguatedContact(contactId: String): Boolean {
        val pending = _uiState.value.pendingDisambiguation ?: return false
        if (pending.choices.none { it.contact.id == contactId }) return false
        return openContact(contactId)
    }

    fun dismissDisambiguation() {
        _uiState.update { it.copy(pendingDisambiguation = null) }
    }

    fun closeDetail() {
        _uiState.update {
            it.copy(
                selectedContactId = null,
                pendingDeleteContactId = null,
            )
        }
    }

    fun openNewContactDraft(
        prefillName: String = "",
        prefillPhone: String = "",
        prefillSecondaryPhone: String = "",
        prefillEmail: String = "",
        prefillCompany: String = "",
        prefillNotes: String = "",
    ): Long {
        val visit = nextDraftVisit++
        _uiState.update {
            it.copy(
                draft = ContactDraft(
                    visit = visit,
                    displayName = prefillName,
                    phoneNumber = prefillPhone,
                    secondaryPhoneNumber = prefillSecondaryPhone,
                    email = prefillEmail,
                    company = prefillCompany,
                    notes = prefillNotes,
                ),
                pendingDeleteContactId = null,
                pendingDisambiguation = null,
                statusBanner = null,
            )
        }
        return visit
    }

    fun openEditContactDraft(contactId: String): Long? {
        val contact = _uiState.value.contacts.firstOrNull { it.id == contactId } ?: return null
        val visit = nextDraftVisit++
        val primaryPhone = contact.phones.firstOrNull()
        val secondaryPhone = contact.phones.getOrNull(1)
        val primaryEmail = contact.emails.firstOrNull()
        _uiState.update {
            it.copy(
                draft = ContactDraft(
                    visit = visit,
                    editingContactId = contact.id,
                    original = contact,
                    displayName = contact.displayName,
                    phoneNumber = primaryPhone?.number.orEmpty(),
                    phoneKind = primaryPhone?.type ?: PhoneKind.MOBILE,
                    secondaryPhoneNumber = secondaryPhone?.number.orEmpty(),
                    email = primaryEmail?.address.orEmpty(),
                    emailKind = primaryEmail?.type ?: EmailKind.PERSONAL,
                    company = contact.company,
                    jobTitle = contact.jobTitle,
                    address = contact.address,
                    notes = contact.notes,
                    isFavorite = contact.isFavorite,
                ),
                pendingDeleteContactId = null,
                statusBanner = null,
            )
        }
        return visit
    }

    fun updateDraftField(visit: Long, field: ContactDraftField, value: String): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        val updated = when (field) {
            ContactDraftField.NAME -> current.copy(displayName = value, errorMessage = null)
            ContactDraftField.PHONE -> current.copy(phoneNumber = value, errorMessage = null)
            ContactDraftField.SECONDARY_PHONE -> current.copy(secondaryPhoneNumber = value, errorMessage = null)
            ContactDraftField.EMAIL -> current.copy(email = value, errorMessage = null)
            ContactDraftField.COMPANY -> current.copy(company = value, errorMessage = null)
            ContactDraftField.JOB_TITLE -> current.copy(jobTitle = value, errorMessage = null)
            ContactDraftField.ADDRESS -> current.copy(address = value, errorMessage = null)
            ContactDraftField.NOTES -> current.copy(notes = value, errorMessage = null)
        }
        _uiState.update { it.copy(draft = updated) }
        return true
    }

    fun updateDraftPhoneKind(visit: Long, kind: PhoneKind): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        _uiState.update { it.copy(draft = current.copy(phoneKind = kind)) }
        return true
    }

    fun updateDraftEmailKind(visit: Long, kind: EmailKind): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        _uiState.update { it.copy(draft = current.copy(emailKind = kind)) }
        return true
    }

    fun toggleDraftFavorite(visit: Long): Boolean {
        val current = _uiState.value.draft ?: return false
        if (current.visit != visit) return false
        _uiState.update { it.copy(draft = current.copy(isFavorite = !current.isFavorite)) }
        return true
    }

    fun closeDraft(visit: Long? = null): Boolean {
        val current = _uiState.value.draft ?: return false
        if (visit != null && current.visit != visit) return false
        _uiState.update { it.copy(draft = null) }
        return true
    }

    fun saveDraft(visit: Long): ContactRecord? {
        val current = _uiState.value.draft ?: return null
        if (current.visit != visit) return null
        if (!current.canSave) {
            _uiState.update {
                it.copy(draft = current.copy(errorMessage = "Enter a name, phone number, or email."))
            }
            return null
        }

        val original = current.original
        val perms = systemProvider.permissionsSnapshot()
        fun failed(message: String): ContactRecord? {
            _uiState.update {
                if (it.draft != current) it else it.copy(permissions = perms, draft = current.copy(errorMessage = message))
            }
            if (!perms.readContacts) discardRevokedRows()
            return null
        }
        if (!perms.writeContacts || !perms.readContacts) {
            return failed("Allow Contacts access to save your changes.")
        }
        if (current.isEditing && (original == null || _uiState.value.contacts.none { it == original })) {
            return failed("The original contact changed. Reopen it before saving.")
        }
        val cleanName = current.displayName.trim()
            .ifEmpty { ContactsOrganizer.formatPhoneNumber(current.phoneNumber) }
            .ifEmpty { current.email.trim() }
        val phones = buildList {
            val first = ContactsOrganizer.formatPhoneNumber(current.phoneNumber)
            if (first.isNotEmpty()) {
                val prior = original?.phones?.firstOrNull()?.takeIf { it.type == current.phoneKind }
                add(prior?.copy(number = first) ?: ContactPhone(first, current.phoneKind.label, current.phoneKind))
            }
            val second = ContactsOrganizer.formatPhoneNumber(current.secondaryPhoneNumber)
            if (second.isNotEmpty() && second != first) {
                val secondKind = if (current.phoneKind == PhoneKind.WORK) PhoneKind.MOBILE else PhoneKind.WORK
                add(original?.phones?.getOrNull(1)?.copy(number = second) ?: ContactPhone(second, secondKind.label, secondKind))
            }
            addAll(original?.phones.orEmpty().drop(2))
        }
        val emails = buildList {
            val addr = current.email.trim()
            if (addr.isNotEmpty()) {
                val prior = original?.emails?.firstOrNull()?.takeIf { it.type == current.emailKind }
                add(prior?.copy(address = addr) ?: ContactEmail(addr, current.emailKind.label, current.emailKind))
            }
            addAll(original?.emails.orEmpty().drop(1))
        }
        val candidate = ContactRecord(
            id = current.editingContactId ?: "local-${nextLocalId++}",
            displayName = cleanName,
            lookupKey = original?.lookupKey,
            photoUri = original?.photoUri,
            photoThumbnailUri = original?.photoThumbnailUri,
            modifiedAtMs = original?.modifiedAtMs,
            phones = phones,
            emails = emails,
            company = current.company.trim(),
            jobTitle = current.jobTitle.trim(),
            address = current.address.trim(),
            notes = current.notes.trim(),
            isFavorite = current.isFavorite,
        )

        val id = if (original != null) {
            if (!systemProvider.updateContact(candidate, original)) {
                return failed("Could not update this contact. Check the account and try again.")
            }
            original.id
        } else {
            systemProvider.insertContact(candidate) ?: return failed("Could not save this contact. Try again.")
        }
        val refreshed = systemProvider.readContacts()
        if (discardRevokedRows()) {
            _uiState.update { state -> if (state.draft == current) state.copy(draft = null) else state }
            return null
        }
        val matched = refreshed?.firstOrNull { it.id == id }
        _uiState.update {
            if (it.draft != current) return@update it
            it.copy(
                contacts = refreshed ?: it.contacts,
                selectedContactId = matched?.id,
                draft = null,
                permissions = perms,
                statusBanner = when {
                    matched == null -> "Contact written. Refresh Contacts to see the result."
                    original != null -> "Contact updated"
                    else -> "Contact saved"
                },
            )
        }
        return matched
    }

    fun toggleFavorite(contactId: String): Boolean {
        val current = _uiState.value.contacts.firstOrNull { it.id == contactId } ?: return false
        val targetStarred = !current.isFavorite
        if (discardRevokedRows()) return false
        if (!systemProvider.permissionsSnapshot().writeContacts || !systemProvider.setFavorite(current, targetStarred)) {
            _uiState.update { it.copy(statusBanner = "Could not update favorites. Check Contacts access.") }
            return false
        }
        _uiState.update { state ->
            state.copy(
                contacts = state.contacts.map {
                    if (it == current) it.copy(isFavorite = targetStarred) else it
                },
            )
        }
        return true
    }

    fun requestDeleteContact(contactId: String): Boolean {
        if (_uiState.value.contacts.none { it.id == contactId }) return false
        _uiState.update { it.copy(pendingDeleteContactId = contactId) }
        return true
    }

    fun cancelDeleteContact() {
        _uiState.update { it.copy(pendingDeleteContactId = null) }
    }

    fun confirmDeleteContact(contactId: String): Boolean {
        val existing = _uiState.value.pendingDeleteContact?.takeIf { it.id == contactId } ?: return false
        if (discardRevokedRows()) return false
        if (!systemProvider.permissionsSnapshot().writeContacts || !systemProvider.deleteContact(existing)) {
            _uiState.update { it.copy(pendingDeleteContactId = null, statusBanner = "Could not delete this contact. Check Contacts access.") }
            return false
        }
        _uiState.update { state ->
            if (state.pendingDeleteContact != existing) return@update state
            val remaining = state.contacts - existing
            state.copy(
                contacts = remaining,
                selectedContactId = if (state.selectedContactId == contactId) null else state.selectedContactId,
                pendingDeleteContactId = null,
                statusBanner = "Deleted ${existing.displayName}",
            )
        }
        return true
    }

    fun showStatusBanner(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
    }

    fun clearStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }
}

object ContactsContextBuilder {
    fun fromState(state: ContactsUiState): ForegroundContextSnapshot {
        val draft = state.draft
        return when {
            state.isPickerMode || state.pendingDeleteContactId != null || state.pendingDisambiguation != null ->
                ForegroundContextSnapshot(
                    view = "contacts",
                    route = "alpha://contacts",
                    screen = when {
                        state.isPickerMode -> "picker"
                        state.pendingDeleteContactId != null -> "delete_contact"
                        else -> "contact_disambiguation"
                    },
                    sensitive = true,
                )
            draft != null -> ForegroundContextSnapshot(
                view = "contacts",
                route = if (draft.isEditing) "alpha://contacts/edit" else "alpha://contacts/new",
                screen = if (draft.isEditing) "edit_contact" else "new_contact",
                summary = if (draft.isEditing) "Edit contact" else "New contact",
            )
            state.selectedContact != null -> ForegroundContextSnapshot(
                view = "contacts",
                route = "alpha://contacts/view",
                screen = "contact_detail",
                summary = "Contact details",
            )
            else -> ForegroundContextSnapshot(
                view = "contacts",
                route = if (state.filter == ContactsFilter.FAVORITES) {
                    "alpha://contacts/favorites"
                } else {
                    "alpha://contacts"
                },
                screen = "list",
                summary = "${state.contacts.size} contacts (${state.favoriteContacts.size} favorites)",
                sensitive = false,
                metadata = mapOf(
                    "filter" to state.filter.name.lowercase(Locale.ROOT),
                    "contactCount" to state.contacts.size.toString(),
                    "favoriteCount" to state.favoriteContacts.size.toString(),
                    "hasSearch" to state.searchQuery.isNotBlank().toString(),
                ),
            )
        }
    }
}

object ContactsAgentOpenHandler {
    fun apply(store: ContactsStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "contacts") ||
            !store.acceptsExternalNavigation()
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val search = target.queryOrPayload("q", "query", "search")
        val handled = when (segment) {
            null, "", "all", "list" -> {
                store.closeDetail()
                store.dismissDisambiguation()
                store.selectFilter(ContactsFilter.ALL)
                if (search != null) store.updateSearch(search)
                true
            }
            "favorites", "starred" -> {
                store.closeDetail()
                store.dismissDisambiguation()
                store.selectFilter(ContactsFilter.FAVORITES)
                if (search != null) store.updateSearch(search)
                true
            }
            "search" -> {
                store.closeDetail()
                store.dismissDisambiguation()
                store.selectFilter(ContactsFilter.ALL)
                store.updateSearch(search.orEmpty())
                true
            }
            "new", "create" -> {
                fun numbered(key: String, from: Int) =
                    generateSequence(from) { it + 1 }.map { target.queryOrPayload("$key$it") }.takeWhile { it != null }.filterNotNull().toList()
                val unshown = numbered("phone", 3).map { "Phone: $it" } + numbered("email", 2).map { "Email: $it" }
                store.openNewContactDraft(
                    prefillName = target.queryOrPayload("name", "displayName").orEmpty(),
                    prefillPhone = target.queryOrPayload("phone", "number").orEmpty(),
                    prefillSecondaryPhone = target.queryOrPayload("phone2").orEmpty(),
                    prefillEmail = target.queryOrPayload("email").orEmpty(),
                    prefillCompany = target.queryOrPayload("company").orEmpty(),
                    prefillNotes = (listOfNotNull(target.queryOrPayload("notes")) + unshown).joinToString("\n"),
                )
                true
            }
            "view", "contact", "resolve" -> {
                val requested = target.secondSegment()
                    ?: target.queryOrPayload("id", "contactId", "q", "query", "name")
                val resolved = requested?.let { store.resolveAndOpenContact(it) }
                if (resolved == null || resolved is ContactDisambiguationResult.None) {
                    store.closeDetail()
                    false
                } else {
                    true
                }
            }
            else -> false
        }
        if (handled) {
            val resultJson = """{"view":"contacts","route":"${BinderJsonCodec.escape(verified.uri)}"}"""
            verified.reply(true, resultJson, null)
        } else {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
        }
        return handled
    }
}
