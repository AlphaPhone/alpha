package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.canonicalPhoneDigits
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

enum class PhoneTab(val label: String) {
    RECENTS("Recents"),
    CONTACTS("Contacts"),
    KEYPAD("Keypad"),
    VOICEMAIL("Voicemail"),
}

internal data class DialKeySpec(val digit: String, val letters: String)

internal val keypadRows = listOf(
    listOf(DialKeySpec("1", ""), DialKeySpec("2", "ABC"), DialKeySpec("3", "DEF")),
    listOf(DialKeySpec("4", "GHI"), DialKeySpec("5", "JKL"), DialKeySpec("6", "MNO")),
    listOf(DialKeySpec("7", "PQRS"), DialKeySpec("8", "TUV"), DialKeySpec("9", "WXYZ")),
    listOf(DialKeySpec("*", ""), DialKeySpec("0", "+"), DialKeySpec("#", "")),
)

internal val String.hasRoomForDialDigit: Boolean get() = length < 16

enum class PhoneDataSource {
    SYSTEM_PROVIDER,
    PERMISSION_REQUIRED,
}

enum class CallDirection {
    INCOMING,
    OUTGOING,
    MISSED,
    VOICEMAIL,
}

data class ContactEntry(
    val id: String,
    val name: String,
    val phoneNumber: String,
    val phoneLabel: String = "Mobile",
    val email: String? = null,
    val role: String? = null,
    val isFavorite: Boolean = false,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
) {
    val numericContactId: Long?
        get() = id.removePrefix("sys-").toLongOrNull()
}

data class CallLogEntry(
    val id: String,
    val contactId: String?,
    val displayName: String?,
    val phoneNumber: String,
    val direction: CallDirection,
    val groupLabel: String,
    val timeLabel: String,
    val durationLabel: String? = null,
    val agentInsight: CallAgentInsight? = null,
)

internal data class RecentContactTarget(val recentId: String, val contactId: String)

internal fun CallLogEntry.matchesRecentSearch(query: String): Boolean =
    query.isEmpty() || displayName?.lowercase()?.contains(query) == true ||
        phoneNumber.lowercase().contains(query) || agentInsight?.label?.lowercase()?.contains(query) == true ||
        agentInsight?.detail?.lowercase()?.contains(query) == true

internal data class PositionedRecentCall(val entry: CallLogEntry, val position: Int)

internal fun recentCallGroups(recents: List<CallLogEntry>, searchQuery: String): Map<String, List<PositionedRecentCall>> {
    val query = searchQuery.trim().lowercase()
    var position = 0
    return recents.filter { it.matchesRecentSearch(query) }.groupBy { it.groupLabel }
        .mapValues { (_, entries) -> entries.map { PositionedRecentCall(it, ++position) } }
}

data class ActiveCallState(
    val displayName: String,
    val phoneNumber: String,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
    val isIncomingRinging: Boolean = false,
)

enum class NewContactField(val label: String) {
    NAME("Name"),
    PHONE("Phone"),
    LABEL("Label (optional)"),
}

data class NewContactDraft(
    val visit: Long,
    val name: String = "",
    val phone: String = "",
    val label: String = "",
    internal val edit: Long = 0,
) {
    internal fun value(field: NewContactField): String = when (field) {
        NewContactField.NAME -> name
        NewContactField.PHONE -> phone
        NewContactField.LABEL -> label
    }
}

internal sealed class ContactDraftSource(val label: String) {
    data class Keypad(val dialInput: String) : ContactDraftSource("Add to contacts")
    data class Recent(val entryId: String, val phoneNumber: String) : ContactDraftSource("Save")
}

data class PhoneContactDetail(val visit: Long, val contact: ContactEntry)

data class PhoneUiState(
    val selectedTab: PhoneTab = PhoneTab.RECENTS,
    val searchQuery: String = "",
    val dialInput: String = "",
    val contacts: List<ContactEntry> = emptyList(),
    val recents: List<CallLogEntry> = emptyList(),
    val voicemails: List<VoicemailEntry> = emptyList(),
    val contactsSource: PhoneDataSource = PhoneDataSource.PERMISSION_REQUIRED,
    val recentsSource: PhoneDataSource = PhoneDataSource.PERMISSION_REQUIRED,
    val voicemailSource: PhoneDataSource = PhoneDataSource.PERMISSION_REQUIRED,
    val voicemailPlayback: VoicemailPlaybackState = VoicemailPlaybackState(),
    val blockedNumbers: List<BlockedNumberEntry> = emptyList(),
    val canUseSystemBlocking: Boolean = false,
    val showBlockedNumbersSheet: Boolean = false,
    val blockedInput: String = "",
    val phoneStatusMessage: String? = null,
    val permissions: PhonePermissionsSnapshot = PhonePermissionsSnapshot(),
    val expandedRecentId: String? = null,
    val contactDetail: PhoneContactDetail? = null,
    val newContactDraft: NewContactDraft? = null,
    val activeCall: ActiveCallState? = null,
)

internal fun PhoneUiState.expandedRecentContact(target: RecentContactTarget): ContactEntry? {
    if (selectedTab != PhoneTab.RECENTS || expandedRecentId != target.recentId) return null
    val query = searchQuery.trim().lowercase()
    val recent = recents.firstOrNull { it.id == target.recentId } ?: return null
    if (recent.contactId != target.contactId || !recent.matchesRecentSearch(query)) return null
    return contacts.firstOrNull { it.id == target.contactId }
}

object PhoneDialUriParser {
    fun decodePercentEscapes(raw: String): String {
        if (!raw.contains('%')) return raw
        val out = ByteArrayOutputStream(raw.length)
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

    fun parseDialableNumber(raw: String): String {
        val trimmed = raw.trim()
        val withoutScheme = if (trimmed.startsWith("tel:", ignoreCase = true)) {
            trimmed.substring(4)
        } else {
            trimmed
        }
        val withoutParams = withoutScheme.substringBefore(';').substringBefore('?').substringBefore('#')
        val decoded = decodePercentEscapes(withoutParams)
        return decoded.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
    }

    fun extractDialableFromIntent(
        action: String?,
        scheme: String?,
        rawSchemeSpecificPart: String?,
    ): String {
        val isDial = action == "android.intent.action.DIAL"
        val isView = action == "android.intent.action.VIEW"
        if (!isDial && !isView) return ""
        val cleanScheme = scheme?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (isView && cleanScheme != "tel") return ""
        if (isDial && cleanScheme.isNotEmpty() && cleanScheme != "tel") return ""
        val raw = rawSchemeSpecificPart?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return parseDialableNumber(raw)
    }
}

/**
 * Pure-Kotlin T9 keypad matcher and North American phone number formatter.
 */
object T9DialMatcher {
    private fun charToT9Digit(c: Char): Char? = when (c.lowercaseChar()) {
        'a', 'b', 'c' -> '2'
        'd', 'e', 'f' -> '3'
        'g', 'h', 'i' -> '4'
        'j', 'k', 'l' -> '5'
        'm', 'n', 'o' -> '6'
        'p', 'q', 'r', 's' -> '7'
        't', 'u', 'v' -> '8'
        'w', 'x', 'y', 'z' -> '9'
        in '0'..'9' -> c
        else -> null
    }

    fun encodeNameToT9(name: String): String {
        val sb = StringBuilder(name.length)
        for (ch in name) {
            val digit = charToT9Digit(ch)
            if (digit != null) sb.append(digit)
        }
        return sb.toString()
    }

    fun digitsOnly(input: String): String = input.filter { it.isDigit() }

    /**
     * Matches contacts against a keypad digit sequence via either phone digits or T9 name encoding
     * (whole name or individual word prefixes such as first/last name).
     */
    fun matchContacts(dialInput: String, contacts: List<ContactEntry>): List<ContactEntry> {
        val cleanQuery = dialInput.filter { it.isDigit() }
        if (cleanQuery.isEmpty()) return emptyList()

        return contacts.filter { contact ->
            val phoneDigits = digitsOnly(contact.phoneNumber)
            if (phoneDigits.contains(cleanQuery)) return@filter true

            val fullT9 = encodeNameToT9(contact.name)
            if (fullT9.contains(cleanQuery)) return@filter true

            contact.name
                .split(Regex("\\s+"))
                .any { token -> encodeNameToT9(token).startsWith(cleanQuery) }
        }.sortedWith(
            compareByDescending<ContactEntry> { contact ->
                val words = contact.name.split(Regex("\\s+"))
                words.any { encodeNameToT9(it).startsWith(cleanQuery) }
            }.thenBy { it.name.lowercase() },
        )
    }

    fun formatDialNumber(raw: String): String {
        if (raw.any { it == '*' || it == '#' || it == '+' }) return raw
        val digits = digitsOnly(raw)
        return when {
            digits.length <= 3 -> digits
            digits.length <= 6 -> "(${digits.substring(0, 3)}) ${digits.substring(3)}"
            digits.length <= 10 -> "(${digits.substring(0, 3)}) ${digits.substring(3, 6)}-${digits.substring(6)}"
            digits.length == 11 && digits.startsWith("1") ->
                "+1 (${digits.substring(1, 4)}) ${digits.substring(4, 7)}-${digits.substring(7)}"
            else -> raw
        }
    }
}

/**
 * Contacts consolidation queries shared by the Contacts tab and unified Phone search bar.
 */
object ContactsOrganizer {
    fun favorites(contacts: List<ContactEntry>): List<ContactEntry> =
        contacts.filter { it.isFavorite }.sortedBy { it.name.lowercase() }

    fun filterContacts(contacts: List<ContactEntry>, query: String): List<ContactEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return contacts.sortedBy { it.name.lowercase() }
        val lower = trimmed.lowercase()
        val digitQuery = T9DialMatcher.digitsOnly(trimmed)
        return contacts.filter { c ->
            c.name.lowercase().contains(lower) ||
                c.role?.lowercase()?.contains(lower) == true ||
                c.email?.lowercase()?.contains(lower) == true ||
                (digitQuery.isNotEmpty() && T9DialMatcher.digitsOnly(c.phoneNumber).contains(digitQuery))
        }.sortedBy { it.name.lowercase() }
    }

    fun groupAlphabetically(contacts: List<ContactEntry>): Map<Char, List<ContactEntry>> {
        return contacts
            .sortedBy { it.name.lowercase() }
            .groupBy { entry ->
                val first = entry.name.trim().firstOrNull()?.uppercaseChar()
                if (first != null && first in 'A'..'Z') first else '#'
            }
    }

    fun resolveContactByNumber(phoneNumber: String, contacts: List<ContactEntry>): ContactEntry? {
        val target = canonicalPhoneDigits(phoneNumber)
        if (target.length < 7) return null
        return contacts.firstOrNull { canonicalPhoneDigits(it.phoneNumber) == target }
    }
}

internal enum class ContactRowSection(val action: String) {
    FAVORITES("Open favorite contact"),
    CONTACTS("Open contact"),
}

internal data class ContactRowPosition(val section: ContactRowSection, val number: Int)
internal data class PositionedContact(val contact: ContactEntry, val position: ContactRowPosition)

internal data class PositionedContacts(
    val favorites: List<PositionedContact>,
    val alphabetical: Map<Char, List<PositionedContact>>,
) {
    fun at(position: ContactRowPosition): ContactEntry? = when (position.section) {
        ContactRowSection.FAVORITES -> favorites.getOrNull(position.number - 1)?.contact
        ContactRowSection.CONTACTS -> alphabetical.values.asSequence().flatten()
            .firstOrNull { it.position == position }?.contact
    }
}

internal fun positionedContacts(contacts: List<ContactEntry>, query: String): PositionedContacts {
    val favorites = if (query.isBlank()) ContactsOrganizer.favorites(contacts).mapIndexed { index, contact ->
        PositionedContact(contact, ContactRowPosition(ContactRowSection.FAVORITES, index + 1))
    } else emptyList()
    var number = 0
    val alphabetical = ContactsOrganizer.groupAlphabetically(ContactsOrganizer.filterContacts(contacts, query))
        .mapValues { (_, group) ->
            group.map { PositionedContact(it, ContactRowPosition(ContactRowSection.CONTACTS, ++number)) }
        }
    return PositionedContacts(favorites, alphabetical)
}

class PhoneStore(
    @Suppress("unused")
    private val transport: AlphaAgentTransport,
    private val systemProvider: PhoneSystemProvider = NoOpPhoneSystemProvider(),
    initialContacts: List<ContactEntry> = emptyList(),
    initialRecents: List<CallLogEntry> = emptyList(),
    private val blockedNumbersStore: BlockedNumbersStore = InMemoryBlockedNumbersStore(),
    initialVoicemails: List<VoicemailEntry> = emptyList(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _uiState = MutableStateFlow(
        PhoneUiState(
            contacts = initialContacts,
            recents = initialRecents,
            voicemails = initialVoicemails,
            blockedNumbers = blockedNumbersStore.readBlockedNumbers(),
            canUseSystemBlocking = blockedNumbersStore.canUseSystemBlocking(),
        ),
    )
    val uiState: StateFlow<PhoneUiState> = _uiState.asStateFlow()

    private var nextId = 100
    private var nextContactVisit = 0L

    /**
     * Queries real Android `ContactsContract`, `CallLog.Calls`, `VoicemailContract`,
     * and `BlockedNumberContract` providers.
     * Uses real system records whenever permissions are granted (including empty
     * results on a fresh device) and reports `PERMISSION_REQUIRED` when ungranted.
     */
    fun refreshFromSystemProviders() {
        val perms = systemProvider.permissionsSnapshot()
        val sysContacts = if (perms.readContacts) systemProvider.readSystemContacts().orEmpty() else null
        val activeContacts = sysContacts ?: _uiState.value.contacts

        val sysCallLogs = if (perms.readCallLog) systemProvider.readSystemCallLogs(activeContacts).orEmpty() else null
        val sysVoicemails = systemProvider.readSystemVoicemails(activeContacts)
        val blocked = blockedNumbersStore.readBlockedNumbers()
        val canSystemBlock = blockedNumbersStore.canUseSystemBlocking()

        _uiState.update { state ->
            state.copy(
                permissions = perms,
                contacts = sysContacts ?: state.contacts,
                contactsSource = if (sysContacts != null) PhoneDataSource.SYSTEM_PROVIDER else PhoneDataSource.PERMISSION_REQUIRED,
                recents = sysCallLogs ?: state.recents,
                recentsSource = if (sysCallLogs != null) PhoneDataSource.SYSTEM_PROVIDER else PhoneDataSource.PERMISSION_REQUIRED,
                voicemails = sysVoicemails ?: state.voicemails,
                voicemailSource = if (sysVoicemails != null) PhoneDataSource.SYSTEM_PROVIDER else PhoneDataSource.PERMISSION_REQUIRED,
                blockedNumbers = blocked,
                canUseSystemBlocking = canSystemBlock,
            )
        }
    }

    fun selectTab(tab: PhoneTab) {
        _uiState.update { state -> state.copy(selectedTab = tab, contactDetail = state.contactDetail.takeIf { state.selectedTab == tab }) }
    }

    fun selectTabByName(tabName: String?) {
        val target = when (tabName?.trim()?.lowercase()) {
            "contacts" -> PhoneTab.CONTACTS
            "keypad", "dialer" -> PhoneTab.KEYPAD
            "recents" -> PhoneTab.RECENTS
            "voicemail", "voicemails" -> PhoneTab.VOICEMAIL
            else -> null
        }
        if (target != null) selectTab(target)
    }

    fun updateSearch(query: String) {
        replaceSearch(null, query)
    }

    internal fun replaceSearch(before: PhoneUiState?, query: String): PhoneUiState? {
        while (true) {
            val state = _uiState.value
            if (before != null && state !== before) return null
            if (state.searchQuery == query) return state
            val written = state.copy(searchQuery = query)
            if (_uiState.compareAndSet(state, written)) return written
        }
    }

    fun appendDialChar(ch: String) {
        _uiState.update { state ->
            if (state.dialInput.hasRoomForDialDigit) state.copy(dialInput = state.dialInput + ch) else state
        }
    }

    fun backspaceDial() {
        _uiState.update { state ->
            if (state.dialInput.isEmpty()) state else state.copy(dialInput = state.dialInput.dropLast(1))
        }
    }

    fun clearDial() {
        _uiState.update { it.copy(dialInput = "") }
    }

    fun prefillDialFromIntent(number: String) {
        val cleaned = PhoneDialUriParser.parseDialableNumber(number)
        if (cleaned.isNotEmpty()) {
            _uiState.update { it.copy(selectedTab = PhoneTab.KEYPAD, dialInput = cleaned, contactDetail = null) }
        }
    }

    fun toggleExpandedRecent(entryId: String) {
        toggleExpandedRecent(entryId) { true }
    }

    internal fun toggleExpandedRecent(entryId: String, current: (PhoneUiState) -> Boolean): PhoneUiState? {
        while (true) {
            val before = _uiState.value
            if (!current(before)) return null
            val after = before.copy(expandedRecentId = entryId.takeUnless { before.expandedRecentId == it })
            if (_uiState.compareAndSet(before, after)) return after
        }
    }

    internal fun canUseRecentRows(state: PhoneUiState): Boolean =
        state.selectedTab == PhoneTab.RECENTS && state.recentsSource == PhoneDataSource.SYSTEM_PROVIDER &&
            state.permissions.readCallLog && state.contactDetail == null && state.newContactDraft == null &&
            state.activeCall == null && TelecomCallBridge.liveCall.value == null && systemProvider.permissionsSnapshot().readCallLog

    internal fun canReadContactRows(state: PhoneUiState): Boolean =
        state.selectedTab == PhoneTab.CONTACTS && state.contactsSource == PhoneDataSource.SYSTEM_PROVIDER &&
            state.permissions.readContacts && state.newContactDraft == null && state.activeCall == null &&
            TelecomCallBridge.liveCall.value == null && systemProvider.permissionsSnapshot().readContacts

    fun openContactDetail(contact: ContactEntry) {
        openContactDetail { contact }
    }

    internal fun openRecentContactDetail(
        target: RecentContactTarget,
        matches: (PhoneUiState) -> Boolean = { true },
    ): PhoneContactDetail? = openContactDetail { state ->
        if (state.contactDetail != null || !matches(state)) null else state.expandedRecentContact(target)
    }

    internal fun openListedContactDetail(
        position: ContactRowPosition,
        entry: ContactEntry,
        current: (PhoneUiState) -> Boolean,
    ): PhoneContactDetail? = openContactDetail { state ->
        if (state.contactDetail != null || !canReadContactRows(state) || !current(state)) null
        else positionedContacts(state.contacts, state.searchQuery).at(position)?.takeIf { it == entry }
    }

    private fun openContactDetail(findContact: (PhoneUiState) -> ContactEntry?): PhoneContactDetail? {
        val visit = ++nextContactVisit
        _uiState.update { state ->
            if (!state.showsPhoneSearch || state.activeCall != null || state.newContactDraft != null) state
            else findContact(state)?.let { state.copy(contactDetail = PhoneContactDetail(visit, it)) } ?: state
        }
        return _uiState.value.contactDetail?.takeIf { it.visit == visit }
    }

    fun closeContactDetail(visit: Long, matches: (PhoneUiState) -> Boolean = { true }): Boolean {
        val before = _uiState.getAndUpdate { state ->
            if (state.contactDetail?.visit == visit && matches(state)) state.copy(contactDetail = null) else state
        }
        return before.contactDetail?.visit == visit && matches(before) && _uiState.value.contactDetail == null
    }

    fun openNewContactDraft(): Boolean {
        val draft = NewContactDraft(visit = ++nextContactVisit)
        _uiState.update { state ->
            if (state.selectedTab != PhoneTab.CONTACTS || state.activeCall != null ||
                state.contactDetail != null || state.newContactDraft != null
            ) state else state.copy(newContactDraft = draft)
        }
        return _uiState.value.newContactDraft === draft
    }

    internal fun canOpenContactDraft(state: PhoneUiState, source: ContactDraftSource): Boolean =
        contactDraftNumber(state, source) != null

    internal fun startAddContactFromNumber(
        source: ContactDraftSource,
        stillDrawn: (PhoneUiState) -> Boolean = { true },
    ): NewContactDraft? {
        val visit = ++nextContactVisit
        _uiState.update { state ->
            if (!stillDrawn(state)) return@update state
            val number = contactDraftNumber(state, source) ?: return@update state
            state.copy(
                selectedTab = PhoneTab.CONTACTS,
                expandedRecentId = null,
                newContactDraft = NewContactDraft(visit = visit, phone = T9DialMatcher.formatDialNumber(number.trim())),
            )
        }
        return _uiState.value.newContactDraft?.takeIf { it.visit == visit }
    }

    private fun contactDraftNumber(state: PhoneUiState, source: ContactDraftSource): String? {
        if (state.activeCall != null || TelecomCallBridge.liveCall.value != null ||
            state.contactDetail != null || state.newContactDraft != null
        ) return null
        return when (source) {
            is ContactDraftSource.Keypad -> source.dialInput.takeIf {
                state.selectedTab == PhoneTab.KEYPAD && it.isNotBlank() && it == state.dialInput &&
                    T9DialMatcher.matchContacts(it, state.contacts).isEmpty()
            }
            is ContactDraftSource.Recent -> {
                if (state.selectedTab != PhoneTab.RECENTS || state.expandedRecentId != source.entryId ||
                    !state.permissions.readCallLog || !systemProvider.permissionsSnapshot().readCallLog
                ) return null
                val query = state.searchQuery.trim().lowercase()
                val entry = state.recents.firstOrNull { it.id == source.entryId && it.matchesRecentSearch(query) } ?: return null
                entry.phoneNumber.takeIf {
                    it.isNotBlank() && it == source.phoneNumber && state.contacts.none { contact -> contact.id == entry.contactId }
                }
            }
        }
    }

    internal fun updateNewContactDraft(
        visit: Long,
        field: NewContactField,
        value: String,
        accepts: (PhoneUiState) -> Boolean = { true },
    ): NewContactDraft? {
        while (true) {
            val state = _uiState.value
            val draft = state.newContactDraft?.takeIf { it.visit == visit && accepts(state) } ?: return null
            if (draft.value(field) == value) return draft
            val edit = draft.edit + 1
            val written = when (field) {
                NewContactField.NAME -> draft.copy(name = value, edit = edit)
                NewContactField.PHONE -> draft.copy(phone = value, edit = edit)
                NewContactField.LABEL -> draft.copy(label = value, edit = edit)
            }
            if (_uiState.compareAndSet(state, state.copy(newContactDraft = written))) return written
        }
    }

    fun closeNewContactDraft(visit: Long): Boolean =
        _uiState.getAndUpdate { state ->
            if (state.newContactDraft?.visit == visit) state.copy(newContactDraft = null) else state
        }.newContactDraft?.visit == visit

    fun saveNewContactDraft(visit: Long) {
        val draft = _uiState.value.newContactDraft?.takeIf { it.visit == visit } ?: return
        addContact(name = draft.name, phoneNumber = draft.phone, role = draft.label)
    }

    fun toggleFavorite(contactId: String) {
        val target = _uiState.value.contacts.firstOrNull { it.id == contactId } ?: return
        val nextStarred = !target.isFavorite
        systemProvider.setContactStarred(contactId, nextStarred)
        _uiState.update { state ->
            val updated = state.contacts.map { contact ->
                if (contact.id == contactId) contact.copy(isFavorite = nextStarred) else contact
            }
            val updatedDetail = state.contactDetail?.let { prior ->
                updated.firstOrNull { it.id == prior.contact.id }?.let { prior.copy(contact = it) }
            }
            state.copy(contacts = updated, contactDetail = updatedDetail)
        }
    }

    fun addContact(name: String, phoneNumber: String, role: String = "", isFavorite: Boolean = false) {
        val cleanName = name.trim()
        val cleanNumber = T9DialMatcher.formatDialNumber(phoneNumber.trim())
        if (cleanName.isEmpty() || cleanNumber.isEmpty()) return

        val insertedInSystem = systemProvider.insertSystemContact(
            name = cleanName,
            phoneNumber = cleanNumber,
            role = role.trim().takeIf { it.isNotEmpty() },
            isFavorite = isFavorite,
        )
        if (insertedInSystem) {
            _uiState.update { it.copy(newContactDraft = null) }
            refreshFromSystemProviders()
            return
        }

        val entry = ContactEntry(
            id = "c-${++nextId}",
            name = cleanName,
            phoneNumber = cleanNumber,
            role = role.trim().takeIf { it.isNotEmpty() },
            isFavorite = isFavorite,
        )

        _uiState.update { state ->
            val newContacts = (state.contacts + entry).sortedBy { it.name.lowercase() }
            val updatedRecents = state.recents.map { log ->
                if (log.contactId == null && ContactsOrganizer.resolveContactByNumber(log.phoneNumber, listOf(entry)) != null) {
                    log.copy(contactId = entry.id, displayName = entry.name)
                } else {
                    log
                }
            }
            state.copy(
                contacts = newContacts,
                recents = updatedRecents,
                newContactDraft = null,
            )
        }
    }

    fun startCall(phoneNumber: String, displayName: String? = null) {
        val trimmed = phoneNumber.trim()
        if (trimmed.isEmpty()) return

        val resolvedContact = ContactsOrganizer.resolveContactByNumber(trimmed, _uiState.value.contacts)
        val formattedNumber = T9DialMatcher.formatDialNumber(trimmed)
        val label = displayName ?: resolvedContact?.name ?: formattedNumber

        val outcome = systemProvider.placeSystemCall(trimmed)
        val newLog = CallLogEntry(
            id = "log-${++nextId}",
            contactId = resolvedContact?.id,
            displayName = displayName ?: resolvedContact?.name,
            phoneNumber = formattedNumber,
            direction = CallDirection.OUTGOING,
            groupLabel = "Today",
            timeLabel = "Just now",
            durationLabel = if (outcome == CallPlaceOutcome.TELECOM_PLACED) "Telecom" else "Dialing",
        )

        _uiState.update { state ->
            state.copy(
                recents = listOf(newLog) + state.recents,
                activeCall = if (outcome == CallPlaceOutcome.TELECOM_PLACED) {
                    null
                } else {
                    ActiveCallState(displayName = label, phoneNumber = formattedNumber)
                },
                contactDetail = null,
            )
        }
    }

    fun toggleMute() {
        if (TelecomCallBridge.toggleMuted()) return
        _uiState.update { state ->
            val next = state.activeCall?.copy(isMuted = !state.activeCall.isMuted)
            if (next != null) TelecomCallBridge.setMuted(next.isMuted)
            state.copy(activeCall = next)
        }
    }

    fun toggleSpeaker() {
        if (TelecomCallBridge.toggleSpeaker()) return
        _uiState.update { state ->
            val next = state.activeCall?.copy(isSpeakerOn = !state.activeCall.isSpeakerOn)
            if (next != null) TelecomCallBridge.setSpeaker(next.isSpeakerOn)
            state.copy(activeCall = next)
        }
    }

    fun answerCall() {
        TelecomCallBridge.answerActiveCall()
        _uiState.update { state ->
            state.copy(activeCall = state.activeCall?.copy(isIncomingRinging = false))
        }
    }

    fun endCall() {
        TelecomCallBridge.endOrRejectActiveCall()
        _uiState.update { it.copy(activeCall = null) }
    }

    suspend fun enrichRecentInsight(entryId: String) {
        val snapshot = _uiState.value
        val target = snapshot.recents.firstOrNull { it.id == entryId } ?: return

        val matchingVoicemail = snapshot.voicemails.firstOrNull {
            PhoneBlockingUtils.numbersMatch(it.phoneNumber, target.phoneNumber)
        }
        val isBlocked = PhoneBlockingUtils.isBlocked(target.phoneNumber, snapshot.blockedNumbers)
        val cachedContact = target.contactId?.let { id -> snapshot.contacts.firstOrNull { it.id == id } }
            ?: ContactsOrganizer.resolveContactByNumber(target.phoneNumber, snapshot.contacts)
        val resolvedContact = cachedContact ?: withContext(ioDispatcher) {
            systemProvider.lookupContactByNumber(target.phoneNumber)
        }

        val insight = buildLocalRecentInsight(
            target = target,
            voicemail = matchingVoicemail,
            isBlocked = isBlocked,
            contact = resolvedContact,
        )
        val nextContactId = target.contactId ?: resolvedContact?.id
        val nextDisplayName = target.displayName ?: resolvedContact?.name
        val needsContactMerge = resolvedContact != null && snapshot.contacts.none { it.id == resolvedContact.id }
        if (target.agentInsight == insight &&
            target.contactId == nextContactId &&
            target.displayName == nextDisplayName &&
            !needsContactMerge
        ) {
            return
        }

        _uiState.update { state ->
            val mergedContacts = if (resolvedContact != null && state.contacts.none { it.id == resolvedContact.id }) {
                (state.contacts + resolvedContact).sortedBy { it.name.lowercase() }
            } else {
                state.contacts
            }
            state.copy(
                contacts = mergedContacts,
                recents = state.recents.map { log ->
                    if (log.id != entryId) {
                        log
                    } else {
                        log.copy(
                            contactId = log.contactId ?: resolvedContact?.id,
                            displayName = log.displayName ?: resolvedContact?.name,
                            agentInsight = insight,
                        )
                    }
                },
            )
        }
    }

    private fun buildLocalRecentInsight(
        target: CallLogEntry,
        voicemail: VoicemailEntry?,
        isBlocked: Boolean,
        contact: ContactEntry?,
    ): CallAgentInsight? {
        if (target.direction == CallDirection.VOICEMAIL && voicemail != null) {
            return buildVoicemailInsight(voicemail)
        }
        if (isBlocked) {
            return CallAgentInsight(
                label = "Blocked number",
                detail = "Blocked on this device",
                isVoicemailSummary = false,
            )
        }
        if (voicemail != null) {
            return buildVoicemailInsight(voicemail)
        }
        if (contact != null) {
            val detailParts = listOfNotNull(
                contact.role?.trim()?.takeIf { it.isNotEmpty() },
                contact.email?.trim()?.takeIf { it.isNotEmpty() },
            )
            if (detailParts.isNotEmpty()) {
                return CallAgentInsight(
                    label = contact.name,
                    detail = detailParts.joinToString(" - "),
                    isVoicemailSummary = false,
                )
            }
            if (target.displayName.isNullOrBlank()) {
                return CallAgentInsight(
                    label = contact.name,
                    detail = "Saved contact (${contact.phoneLabel})",
                    isVoicemailSummary = false,
                )
            }
        }
        return null
    }

    private fun buildVoicemailInsight(voicemail: VoicemailEntry): CallAgentInsight {
        val transcript = voicemail.transcript?.trim()?.takeIf { it.isNotEmpty() }
        val detail = transcript ?: "${voicemail.durationLabel} (${voicemail.timeLabel})"
        return CallAgentInsight(
            label = "Voicemail",
            detail = detail,
            isVoicemailSummary = true,
        )
    }

    fun updateVoicemailPlayback(playback: VoicemailPlaybackState) {
        _uiState.update { it.copy(voicemailPlayback = playback) }
    }

    fun markVoicemailRead(voicemailId: String) {
        systemProvider.markVoicemailRead(voicemailId)
        _uiState.update { state ->
            state.copy(
                voicemails = state.voicemails.map { vm ->
                    if (vm.id == voicemailId) vm.copy(isRead = true) else vm
                },
            )
        }
    }

    fun deleteVoicemail(voicemailId: String) {
        systemProvider.deleteSystemVoicemail(voicemailId)
        _uiState.update { state ->
            val clearedPlayback = if (state.voicemailPlayback.voicemailId == voicemailId) {
                VoicemailPlaybackState(speakerOn = state.voicemailPlayback.speakerOn)
            } else {
                state.voicemailPlayback
            }
            state.copy(
                voicemails = state.voicemails.filterNot { it.id == voicemailId },
                voicemailPlayback = clearedPlayback,
                phoneStatusMessage = "Voicemail deleted",
            )
        }
    }

    fun openBlockedNumbersSheet() {
        _uiState.update { state ->
            state.copy(
                showBlockedNumbersSheet = true,
                blockedNumbers = blockedNumbersStore.readBlockedNumbers(),
                canUseSystemBlocking = blockedNumbersStore.canUseSystemBlocking(),
                contactDetail = null,
            )
        }
    }

    fun closeBlockedNumbersSheet() {
        _uiState.update { it.copy(showBlockedNumbersSheet = false, blockedInput = "") }
    }

    fun updateBlockedInput(value: String) {
        _uiState.update { it.copy(blockedInput = value) }
    }

    fun blockNumber(phoneNumber: String, label: String? = null): Boolean {
        val trimmed = phoneNumber.trim()
        if (PhoneBlockingUtils.normalizeDigits(trimmed).length < 3) {
            _uiState.update { it.copy(phoneStatusMessage = "Enter a valid phone number to block.") }
            return false
        }
        val ok = blockedNumbersStore.blockNumber(trimmed, label)
        val refreshed = blockedNumbersStore.readBlockedNumbers()
        val formatted = T9DialMatcher.formatDialNumber(trimmed).ifEmpty { trimmed }
        _uiState.update { state ->
            state.copy(
                blockedNumbers = refreshed,
                canUseSystemBlocking = blockedNumbersStore.canUseSystemBlocking(),
                blockedInput = "",
                phoneStatusMessage = if (ok) "Blocked $formatted" else "Could not block number.",
            )
        }
        return ok
    }

    fun unblockNumber(phoneNumber: String): Boolean {
        val trimmed = phoneNumber.trim()
        val ok = blockedNumbersStore.unblockNumber(trimmed)
        val refreshed = blockedNumbersStore.readBlockedNumbers()
        val formatted = T9DialMatcher.formatDialNumber(trimmed).ifEmpty { trimmed }
        _uiState.update { state ->
            state.copy(
                blockedNumbers = refreshed,
                canUseSystemBlocking = blockedNumbersStore.canUseSystemBlocking(),
                phoneStatusMessage = if (ok) "Unblocked $formatted" else state.phoneStatusMessage,
            )
        }
        return ok
    }

    fun isNumberBlocked(phoneNumber: String): Boolean {
        return PhoneBlockingUtils.isBlocked(phoneNumber, _uiState.value.blockedNumbers)
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(phoneStatusMessage = null) }
    }
}

object PhoneContextBuilder {
    private fun looksLikePhoneNumber(value: String): Boolean =
        value.count { it.isDigit() } >= 7

    fun fromState(state: PhoneUiState): ForegroundContextSnapshot {
        val activeCall = state.activeCall
        if (activeCall != null) {
            val safeCallerLabel = activeCall.displayName
                .trim()
                .takeIf { it.isNotEmpty() && !looksLikePhoneNumber(it) && it != activeCall.phoneNumber.trim() }
                ?: "Active call"
            return ForegroundContextSnapshot(
                view = "phone",
                route = "/phone/call",
                screen = "active_call",
                summary = safeCallerLabel,
                sensitive = true,
                metadata = mapOf(
                    "muted" to activeCall.isMuted.toString(),
                    "speaker" to activeCall.isSpeakerOn.toString(),
                ),
            )
        }
        if (state.contactDetail != null) {
            return ForegroundContextSnapshot(
                view = "phone",
                route = "/phone/contacts",
                screen = "contact_detail",
                summary = CONTACT_DETAILS_TITLE,
                sensitive = false,
            )
        }
        val tabKey = state.selectedTab.name.lowercase(Locale.ROOT)
        return ForegroundContextSnapshot(
            view = "phone",
            route = "/phone/$tabKey",
            screen = tabKey,
            summary = "Phone ${state.selectedTab.label}",
            sensitive = false,
            metadata = mapOf(
                "tab" to tabKey,
                "contactCount" to state.contacts.size.toString(),
                "recentCount" to state.recents.size.toString(),
                "voicemailCount" to state.voicemails.size.toString(),
                "blockedCount" to state.blockedNumbers.size.toString(),
            ),
        )
    }
}

object PhoneAgentOpenHandler {
    fun apply(store: PhoneStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "phone")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val firstLower = target.firstSegment()?.lowercase(Locale.ROOT)
        if (firstLower == "blocked") {
            store.openBlockedNumbersSheet()
            verified.reply(true, """{"view":"phone","sheet":"blocked"}""", null)
            return true
        }
        val tabCandidate = when (firstLower) {
            "recents", "contacts", "keypad", "voicemail" -> firstLower
            else -> target.queryOrPayload("tab")
        }
        if (!tabCandidate.isNullOrBlank()) {
            store.selectTabByName(tabCandidate)
        }
        val dialNumber = when {
            firstLower == "dial" -> target.secondSegment() ?: target.queryOrPayload("number", "phone", "phoneNumber")
            else -> target.queryOrPayload("number", "phone", "phoneNumber")
        }
        if (!dialNumber.isNullOrBlank()) {
            store.prefillDialFromIntent(dialNumber)
            verified.reply(true, """{"view":"phone","action":"dial_prefill"}""", null)
            return true
        }
        val contactId = when {
            firstLower == "contact" || firstLower == "contacts" -> target.secondSegment()
            else -> target.queryOrPayload("contactId")
        }
        if (!contactId.isNullOrBlank()) {
            val contact = store.uiState.value.contacts.firstOrNull { it.id == contactId }
            if (contact == null) {
                verified.reply(false, null, "NotFound")
                return false
            }
            store.selectTab(PhoneTab.CONTACTS)
            store.openContactDetail(contact)
            verified.reply(true, """{"view":"phone","contactId":"${BinderJsonCodec.escape(contactId)}"}""", null)
            return true
        }
        val search = target.queryOrPayload("search", "q")
        if (!search.isNullOrBlank()) {
            store.updateSearch(search)
        }
        verified.reply(true, """{"view":"phone"}""", null)
        return true
    }
}
