package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

enum class PhoneTab(val label: String) {
    RECENTS("Recents"),
    CONTACTS("Contacts"),
    KEYPAD("Keypad"),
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
    LOCAL_PREVIEW,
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
)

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

data class ActiveCallState(
    val displayName: String,
    val phoneNumber: String,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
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
)

data class PhoneContactDetail(val visit: Long, val contact: ContactEntry)

data class PhoneUiState(
    val selectedTab: PhoneTab = PhoneTab.RECENTS,
    val searchQuery: String = "",
    val dialInput: String = "",
    val contacts: List<ContactEntry> = defaultContacts(),
    val recents: List<CallLogEntry> = defaultCallLogs(),
    val contactsSource: PhoneDataSource = PhoneDataSource.LOCAL_PREVIEW,
    val recentsSource: PhoneDataSource = PhoneDataSource.LOCAL_PREVIEW,
    val permissions: PhonePermissionsSnapshot = PhonePermissionsSnapshot(),
    val expandedRecentId: String? = null,
    val contactDetail: PhoneContactDetail? = null,
    val newContactDraft: NewContactDraft? = null,
    val activeCall: ActiveCallState? = null,
)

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
        val target = T9DialMatcher.digitsOnly(phoneNumber)
        if (target.length < 7) return null
        val suffix = target.takeLast(7)
        return contacts.firstOrNull { T9DialMatcher.digitsOnly(it.phoneNumber).endsWith(suffix) }
    }
}

fun defaultContacts(): List<ContactEntry> = listOf(
    ContactEntry(
        id = "c-maya",
        name = "Maya Lin",
        phoneNumber = "(415) 555-0142",
        phoneLabel = "Mobile",
        email = "maya.lin@studio.example",
        role = "Product Design",
        isFavorite = true,
    ),
    ContactEntry(
        id = "c-sam",
        name = "Sam Patel",
        phoneNumber = "(415) 555-0188",
        phoneLabel = "Mobile",
        email = "sam@oaklandlabs.example",
        role = "Systems Engineering",
        isFavorite = true,
    ),
    ContactEntry(
        id = "c-priya",
        name = "Dr. Priya Nair",
        phoneNumber = "(415) 555-0194",
        phoneLabel = "Office",
        email = "frontdesk@missionclinic.example",
        role = "Primary Care",
        isFavorite = false,
    ),
    ContactEntry(
        id = "c-elena",
        name = "Elena Rostova",
        phoneNumber = "(650) 555-0131",
        phoneLabel = "Mobile",
        email = "elena@rostova.example",
        role = "Hardware Lead",
        isFavorite = true,
    ),
    ContactEntry(
        id = "c-david",
        name = "David Chen",
        phoneNumber = "(415) 555-0167",
        phoneLabel = "Mobile",
        email = "david.chen@fastmail.example",
        role = "Brother",
        isFavorite = true,
    ),
    ContactEntry(
        id = "c-jordan",
        name = "Jordan Brooks",
        phoneNumber = "(510) 555-0129",
        phoneLabel = "Work",
        email = "jordan@kestrel.example",
        role = "Logistics",
        isFavorite = false,
    ),
    ContactEntry(
        id = "c-noah",
        name = "Noah Alvarez",
        phoneNumber = "(415) 555-0175",
        phoneLabel = "Mobile",
        email = "noah@alvarez.example",
        role = "Audio Engineer",
        isFavorite = false,
    ),
)

fun defaultCallLogs(): List<CallLogEntry> = listOf(
    CallLogEntry(
        id = "log-1",
        contactId = "c-maya",
        displayName = "Maya Lin",
        phoneNumber = "(415) 555-0142",
        direction = CallDirection.INCOMING,
        groupLabel = "Today",
        timeLabel = "12 min ago",
        durationLabel = "4m 18s",
    ),
    CallLogEntry(
        id = "log-2",
        contactId = "c-priya",
        displayName = "Dr. Priya Nair",
        phoneNumber = "(415) 555-0194",
        direction = CallDirection.VOICEMAIL,
        groupLabel = "Today",
        timeLabel = "1:42 PM",
        durationLabel = "0:38",
        agentInsight = CallAgentInsight(
            label = "Voicemail summary",
            detail = "Lab results are ready; call front desk before 5:00 PM to confirm pharmacy.",
            isVoicemailSummary = true,
        ),
    ),
    CallLogEntry(
        id = "log-3",
        contactId = null,
        displayName = null,
        phoneNumber = "(415) 890-2410",
        direction = CallDirection.MISSED,
        groupLabel = "Today",
        timeLabel = "11:18 AM",
        agentInsight = CallAgentInsight(
            label = "Blue Bottle Roasters",
            detail = "Verified local pickup line · Called about espresso beans order",
            isVoicemailSummary = false,
        ),
    ),
    CallLogEntry(
        id = "log-4",
        contactId = "c-sam",
        displayName = "Sam Patel",
        phoneNumber = "(415) 555-0188",
        direction = CallDirection.OUTGOING,
        groupLabel = "Today",
        timeLabel = "9:30 AM",
        durationLabel = "11m 04s",
    ),
    CallLogEntry(
        id = "log-5",
        contactId = "c-elena",
        displayName = "Elena Rostova",
        phoneNumber = "(650) 555-0131",
        direction = CallDirection.INCOMING,
        groupLabel = "Yesterday",
        timeLabel = "6:45 PM",
        durationLabel = "7m 52s",
    ),
    CallLogEntry(
        id = "log-6",
        contactId = "c-david",
        displayName = "David Chen",
        phoneNumber = "(415) 555-0167",
        direction = CallDirection.OUTGOING,
        groupLabel = "Yesterday",
        timeLabel = "2:15 PM",
        durationLabel = "19m 10s",
    ),
)

class PhoneStore(
    private val transport: AlphaAgentTransport,
    private val systemProvider: PhoneSystemProvider = NoOpPhoneSystemProvider(),
    initialContacts: List<ContactEntry> = defaultContacts(),
    initialRecents: List<CallLogEntry> = defaultCallLogs(),
) {
    private val _uiState = MutableStateFlow(
        PhoneUiState(
            contacts = initialContacts,
            recents = initialRecents,
        ),
    )
    val uiState: StateFlow<PhoneUiState> = _uiState.asStateFlow()

    private var nextId = 100
    private var nextContactVisit = 0L

    /**
     * Queries real Android `ContactsContract` and `CallLog.Calls` providers.
     * Uses real system contacts/call logs whenever permissions are granted and rows exist,
     * keeping clean fallback state only when ungranted or empty.
     */
    fun refreshFromSystemProviders() {
        val perms = systemProvider.permissionsSnapshot()
        val sysContacts = if (perms.readContacts) systemProvider.readSystemContacts() else null
        val useSystemContacts = !sysContacts.isNullOrEmpty()
        val activeContacts = if (useSystemContacts) sysContacts!! else _uiState.value.contacts

        val sysCallLogs = if (perms.readCallLog) systemProvider.readSystemCallLogs(activeContacts) else null
        val useSystemLogs = !sysCallLogs.isNullOrEmpty()

        _uiState.update { state ->
            state.copy(
                permissions = perms,
                contacts = if (useSystemContacts) sysContacts!! else state.contacts,
                contactsSource = if (useSystemContacts) PhoneDataSource.SYSTEM_PROVIDER else PhoneDataSource.LOCAL_PREVIEW,
                recents = if (useSystemLogs) sysCallLogs!! else state.recents,
                recentsSource = if (useSystemLogs) PhoneDataSource.SYSTEM_PROVIDER else PhoneDataSource.LOCAL_PREVIEW,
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
            else -> null
        }
        if (target != null) selectTab(target)
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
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
        val cleaned = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (cleaned.isNotEmpty()) {
            _uiState.update { it.copy(selectedTab = PhoneTab.KEYPAD, dialInput = cleaned, contactDetail = null) }
        }
    }

    fun toggleExpandedRecent(entryId: String) {
        _uiState.update { state ->
            state.copy(expandedRecentId = if (state.expandedRecentId == entryId) null else entryId)
        }
    }

    fun openContactDetail(contact: ContactEntry) {
        val detail = PhoneContactDetail(visit = ++nextContactVisit, contact = contact)
        _uiState.update { state ->
            if (!state.showsPhoneSearch || state.activeCall != null || state.newContactDraft != null) state
            else state.copy(contactDetail = detail)
        }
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

    fun updateNewContactDraft(visit: Long, field: NewContactField, value: String): Boolean =
        _uiState.getAndUpdate { state ->
            val draft = state.newContactDraft?.takeIf { it.visit == visit } ?: return@getAndUpdate state
            state.copy(newContactDraft = when (field) {
                NewContactField.NAME -> draft.copy(name = value)
                NewContactField.PHONE -> draft.copy(phone = value)
                NewContactField.LABEL -> draft.copy(label = value)
            })
        }.newContactDraft?.visit == visit

    fun closeNewContactDraft(visit: Long): Boolean =
        _uiState.getAndUpdate { state ->
            if (state.newContactDraft?.visit == visit) state.copy(newContactDraft = null) else state
        }.newContactDraft?.visit == visit

    fun saveNewContactDraft(visit: Long) {
        val draft = _uiState.value.newContactDraft?.takeIf { it.visit == visit } ?: return
        addContact(name = draft.name, phoneNumber = draft.phone, role = draft.label)
    }

    fun toggleFavorite(contactId: String) {
        _uiState.update { state ->
            val updated = state.contacts.map { contact ->
                if (contact.id == contactId) contact.copy(isFavorite = !contact.isFavorite) else contact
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
        _uiState.update { state ->
            val next = state.activeCall?.copy(isMuted = !state.activeCall.isMuted)
            if (next != null) TelecomCallBridge.setMuted(next.isMuted)
            state.copy(activeCall = next)
        }
    }

    fun toggleSpeaker() {
        _uiState.update { state ->
            val next = state.activeCall?.copy(isSpeakerOn = !state.activeCall.isSpeakerOn)
            if (next != null) TelecomCallBridge.setSpeaker(next.isSpeakerOn)
            state.copy(activeCall = next)
        }
    }

    fun endCall() {
        TelecomCallBridge.disconnectActiveCall()
        _uiState.update { it.copy(activeCall = null) }
    }

    suspend fun enrichRecentInsight(entryId: String) {
        val target = _uiState.value.recents.firstOrNull { it.id == entryId } ?: return
        val insight = transport.lookupCallerOrVoicemail(target.phoneNumber, target.displayName) ?: return
        _uiState.update { state ->
            state.copy(
                recents = state.recents.map { log ->
                    if (log.id == entryId) log.copy(agentInsight = insight) else log
                },
            )
        }
    }
}
