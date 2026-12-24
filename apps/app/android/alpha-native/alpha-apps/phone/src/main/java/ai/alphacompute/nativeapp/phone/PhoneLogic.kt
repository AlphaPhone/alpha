package ai.alphacompute.nativeapp.phone

import ai.alphacompute.ipc.AlphaDialHandoff
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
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
    VOICEMAIL("Voicemail");

    companion object {
        fun named(value: String?): PhoneTab? = when (value?.trim()?.lowercase(Locale.ROOT)) {
            "contacts" -> CONTACTS
            "keypad", "dialer" -> KEYPAD
            "recents" -> RECENTS
            "voicemail", "voicemails" -> VOICEMAIL
            else -> null
        }
    }
}

// spec/app/phone/index.md, "Story: See my recent calls"
enum class RecentsFilter(val label: String) {
    ALL("All calls"),
    MISSED("Missed"),
}

internal data class DialKeySpec(val digit: String, val letters: String)

internal val keypadRows = listOf(
    listOf(DialKeySpec("1", ""), DialKeySpec("2", "ABC"), DialKeySpec("3", "DEF")),
    listOf(DialKeySpec("4", "GHI"), DialKeySpec("5", "JKL"), DialKeySpec("6", "MNO")),
    listOf(DialKeySpec("7", "PQRS"), DialKeySpec("8", "TUV"), DialKeySpec("9", "WXYZ")),
    listOf(DialKeySpec("*", ""), DialKeySpec("0", "+"), DialKeySpec("#", "")),
)

// spec/app/phone/index.md, "The keypad holds at most forty dial characters, and is blank exactly when it holds none"
private const val INVALID_DIAL_NUMBER = "Couldn’t open this number. Check it and try again."
internal val String.hasRoomForDialDigit: Boolean get() = length < AlphaDialHandoff.MAX_DIGITS

enum class PhoneDataSource {
    SYSTEM_PROVIDER,
    PERMISSION_REQUIRED,
    LOADING,
    FAILED,
}

// spec/app/phone/index.md, "Story: See my recent calls", "Story: Give Alpha the call log"
internal enum class RecentsNotice(val message: String, val action: String? = null) {
    ALLOW("Allow Call Log access to show recent calls", "Allow"),
    SETTINGS("Allow Call Log access to show recent calls", "Open Settings"),
    LOADING("Loading call history…"),
    RETRY("Couldn’t load calls", "Retry call history"),
    EMPTY("No recent calls"),
    NO_MISSED("No missed calls"),
    NO_MATCHES("No matching calls"),
}

internal fun recentsNotice(
    source: PhoneDataSource,
    asked: Boolean,
    searchQuery: String,
    hasRows: Boolean,
    filter: RecentsFilter = RecentsFilter.ALL,
): RecentsNotice? = when (source) {
    PhoneDataSource.PERMISSION_REQUIRED -> if (asked) RecentsNotice.SETTINGS else RecentsNotice.ALLOW
    PhoneDataSource.LOADING -> RecentsNotice.LOADING
    PhoneDataSource.FAILED -> RecentsNotice.RETRY
    PhoneDataSource.SYSTEM_PROVIDER -> when {
        hasRows -> null
        searchQuery.isNotBlank() -> RecentsNotice.NO_MATCHES
        filter == RecentsFilter.MISSED -> RecentsNotice.NO_MISSED
        else -> RecentsNotice.EMPTY
    }
}

enum class CallDirection {
    INCOMING,
    OUTGOING,
    MISSED,
    REJECTED,
    BLOCKED,
    VOICEMAIL,
}

data class ContactNumber(val number: String, val label: String)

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
    val otherNumbers: List<ContactNumber> = emptyList(),
) {
    val numericContactId: Long?
        get() = id.removePrefix("sys-").toLongOrNull()

    val numbers: List<ContactNumber>
        get() = listOf(ContactNumber(phoneNumber, phoneLabel)) + otherNumbers

    fun labelOf(number: String): String =
        numbers.firstOrNull { PhoneBlockingUtils.numbersMatch(it.number, number) }?.label ?: phoneLabel
}

internal const val UNKNOWN_CALLER = "Unknown caller"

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
) {
    internal val recentTitle: String
        get() = displayName ?: agentInsight?.label ?: phoneNumber.ifBlank { UNKNOWN_CALLER }

    internal fun recentSubtitle(phoneLabel: String?): String = buildString {
        when {
            direction == CallDirection.VOICEMAIL -> append("Voicemail")
            displayName != null -> append(phoneLabel ?: "Mobile")
            recentTitle != phoneNumber -> append(phoneNumber)
        }
        if (isNotEmpty()) append(" · ")
        append(timeLabel)
        if (durationLabel != null && direction != CallDirection.VOICEMAIL) {
            append(" · ")
            append(durationLabel)
        }
    }
}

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
    val token: Long = 0L,
    val isHeld: Boolean = false,
    val connectedAtMs: Long? = null,
    /** The SIMs Android waits for the owner to choose between, and empty for a call that needs no choice. */
    val lines: List<String> = emptyList(),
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
    val dialRevision: Long = 0,
    val checkingDialTarget: Boolean = false,
    val contacts: List<ContactEntry> = emptyList(),
    val recents: List<CallLogEntry> = emptyList(),
    val voicemails: List<VoicemailEntry> = emptyList(),
    val contactsSource: PhoneDataSource = PhoneDataSource.PERMISSION_REQUIRED,
    val recentsSource: PhoneDataSource = PhoneDataSource.LOADING,
    val recentsFilter: RecentsFilter = RecentsFilter.ALL,
    val providerRead: Long? = null,
    val voicemailSource: PhoneDataSource = PhoneDataSource.PERMISSION_REQUIRED,
    val voicemailPlayback: VoicemailPlaybackState = VoicemailPlaybackState(),
    val pendingVoicemailDelete: VoicemailEntry? = null,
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
    val callHandoff: Long? = null,
    val callNotice: String? = null,
)

internal val PhoneUiState.canRequestCall: Boolean
    get() = callHandoff == null && !checkingDialTarget && activeCall == null

internal val PhoneUiState.voicemailReady: Boolean
    get() = voicemailSource != PhoneDataSource.PERMISSION_REQUIRED

internal fun PhoneUiState.acceptsRecentsAction(notice: RecentsNotice, asked: Boolean): Boolean =
    selectedTab == PhoneTab.RECENTS && contactDetail == null && newContactDraft == null &&
        !showBlockedNumbersSheet && activeCall == null && notice.action != null &&
        recentsNotice(recentsSource, asked, searchQuery, recents.isNotEmpty(), recentsFilter) == notice

internal fun PhoneUiState.expandedRecentContact(target: RecentContactTarget): ContactEntry? {
    if (selectedTab != PhoneTab.RECENTS || expandedRecentId != target.recentId) return null
    val query = searchQuery.trim().lowercase()
    val recent = recents.firstOrNull { it.id == target.recentId } ?: return null
    if (recent.contactId != target.contactId || !recent.matchesRecentSearch(query)) return null
    return contacts.firstOrNull { it.id == target.contactId }
}

object PhoneDialUriParser {
    fun parseDialableNumber(raw: String): String {
        val trimmed = raw.trim()
        val part = if (trimmed.startsWith("tel:", ignoreCase = true)) trimmed.substring(4) else trimmed
        return AlphaDialHandoff.fromEncodedPart(part)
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
        return AlphaDialHandoff.fromEncodedPart(raw)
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
     * (whole name or individual word prefixes such as first/last name). A contact matched only by one
     * of its other numbers is returned with that number as its [ContactEntry.phoneNumber].
     */
    fun matchContacts(dialInput: String, contacts: List<ContactEntry>): List<ContactEntry> {
        val cleanQuery = dialInput.filter { it.isDigit() }
        if (cleanQuery.isEmpty()) return emptyList()

        return contacts.mapNotNull { contact ->
            val phoneDigits = digitsOnly(contact.phoneNumber)
            if (phoneDigits.contains(cleanQuery)) return@mapNotNull contact

            val fullT9 = encodeNameToT9(contact.name)
            if (fullT9.contains(cleanQuery)) return@mapNotNull contact

            val namedByWord = contact.name
                .split(Regex("\\s+"))
                .any { token -> encodeNameToT9(token).startsWith(cleanQuery) }
            if (namedByWord) return@mapNotNull contact

            contact.otherNumbers
                .firstOrNull { digitsOnly(it.number).contains(cleanQuery) }
                ?.let { contact.copy(phoneNumber = it.number, phoneLabel = it.label) }
        }.sortedWith(
            compareByDescending<ContactEntry> { contact ->
                val words = contact.name.split(Regex("\\s+"))
                words.any { encodeNameToT9(it).startsWith(cleanQuery) }
            }.thenBy { it.name.lowercase() },
        )
    }

    fun formatDialNumber(raw: String): String {
        val digits = AlphaDialHandoff.dialText(raw)
        if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return raw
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
 * Contacts directory queries shared by the Contacts tab and Phone search bar.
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
                (digitQuery.isNotEmpty() && c.numbers.any { T9DialMatcher.digitsOnly(it.number).contains(digitQuery) })
        }.sortedBy { it.name.lowercase() }
    }

    fun groupAlphabetically(contacts: List<ContactEntry>): Map<Char, List<ContactEntry>> {
        return contacts
            .sortedBy { it.name.lowercase() }
            .groupBy { entry ->
                val first = Normalizer.normalize(entry.name.trim().take(1), Normalizer.Form.NFD).firstOrNull()?.uppercaseChar()
                if (first != null && first in 'A'..'Z') first else '#'
            }
            .toSortedMap(compareBy({ it == '#' }, { it }))
    }

    internal fun contactIndex(contacts: List<ContactEntry>): Map<String, ContactEntry?> {
        val unique = HashMap<String, ContactEntry?>()
        for (contact in contacts) {
            for (entry in contact.numbers) {
                val key = PhoneBlockingUtils.normalizeDigits(entry.number)
                if (key.length < 7) continue
                unique[key] = if (key in unique && unique[key]?.id != contact.id) null else contact
            }
        }
        return unique
    }

    fun resolveContactByNumber(phoneNumber: String, contacts: List<ContactEntry>): ContactEntry? {
        val key = PhoneBlockingUtils.normalizeDigits(phoneNumber)
        if (key.length < 7) return null
        return contacts.singleOrNull { contact ->
            contact.numbers.any { PhoneBlockingUtils.normalizeDigits(it.number) == key }
        }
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
    private val transport: AlphaAgentTransport? = null,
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
            blockedNumbers = if (initialRecents.isEmpty()) emptyList() else blockedNumbersStore.readBlockedNumbers(),
            canUseSystemBlocking = initialRecents.isNotEmpty() && blockedNumbersStore.canUseSystemBlocking(),
        ),
    )
    val uiState: StateFlow<PhoneUiState> = _uiState.asStateFlow()

    private var nextContactVisit = 0L
    private val nextRead = AtomicLong()
    private val nextCall = AtomicLong()

    private fun PhoneUiState.clearRecents() = copy(
        recents = emptyList(),
        recentsSource = PhoneDataSource.LOADING,
        expandedRecentId = null,
    )

    internal fun beginProviderRead(): Long {
        val ticket = nextRead.incrementAndGet()
        _uiState.update { it.clearRecents().copy(providerRead = ticket) }
        return ticket
    }

    internal fun leavePhone() {
        _uiState.update { state ->
            state.clearRecents().copy(
                providerRead = null,
                callHandoff = null,
                callNotice = null,
                voicemailPlayback = VoicemailPlaybackState(),
                pendingVoicemailDelete = null,
                searchQuery = if (state.selectedTab == PhoneTab.RECENTS) "" else state.searchQuery,
            )
        }
    }

    private fun PhoneUiState.switchTab(tab: PhoneTab): PhoneUiState {
        if (tab == selectedTab || (tab == PhoneTab.VOICEMAIL && !voicemailReady)) return this
        val read = tab == PhoneTab.RECENTS || tab == PhoneTab.VOICEMAIL
        return clearRecents().copy(
            selectedTab = tab,
            contactDetail = null,
            voicemailPlayback = VoicemailPlaybackState(),
            pendingVoicemailDelete = null,
            providerRead = if (read && providerRead != null) nextRead.incrementAndGet() else providerRead,
        )
    }

    private fun PhoneUiState.withoutUnavailableTab(): PhoneUiState =
        if (!voicemailReady && selectedTab == PhoneTab.VOICEMAIL) switchTab(PhoneTab.RECENTS) else this

    internal fun selectRecentsFilter(filter: RecentsFilter, before: PhoneUiState = uiState.value): Boolean {
        if (before.recentsFilter == filter || before.showBlockedNumbersSheet || !canUseRecentRows(before)) return false
        val next = before.clearRecents().copy(recentsFilter = filter, providerRead = nextRead.incrementAndGet())
        return _uiState.compareAndSet(before, next)
    }

    fun discardRevokedRows() {
        val perms = systemProvider.permissionsSnapshot()
        val canReadVoicemail = systemProvider.canReadVoicemail()
        val canBlock = blockedNumbersStore.canUseSystemBlocking()
        _uiState.update { state ->
            val lostContacts = state.permissions.readContacts && !perms.readContacts
            val lostCalls = state.permissions.readCallLog && !perms.readCallLog
            val lostVoicemail = state.voicemailReady && !canReadVoicemail
            val lostBlocking = state.canUseSystemBlocking && !canBlock
            if (!lostCalls && !lostContacts && !lostVoicemail && !lostBlocking) return@update state
            state.copy(
                permissions = perms,
                canUseSystemBlocking = state.canUseSystemBlocking && canBlock,
                blockedNumbers = if (lostBlocking) emptyList() else state.blockedNumbers,
                contacts = if (lostContacts) emptyList() else state.contacts,
                contactDetail = state.contactDetail.takeUnless { lostContacts },
                contactsSource = if (lostContacts) PhoneDataSource.PERMISSION_REQUIRED else state.contactsSource,
                expandedRecentId = null,
                recents = emptyList(),
                recentsSource = if (!perms.readCallLog) PhoneDataSource.PERMISSION_REQUIRED else PhoneDataSource.LOADING,
                providerRead = if (lostCalls && state.providerRead != null) nextRead.incrementAndGet() else state.providerRead,
                voicemails = emptyList(),
                voicemailPlayback = VoicemailPlaybackState(),
                pendingVoicemailDelete = null,
                voicemailSource = if (lostVoicemail) PhoneDataSource.PERMISSION_REQUIRED else state.voicemailSource,
            ).withoutUnavailableTab()
        }
    }

    /** An answer can arrive after a newer read, a tab change or a trip to Settings. */
    fun refreshFromSystemProviders(ticket: Long = beginProviderRead()) {
        val requested = uiState.value
        if (requested.providerRead != ticket) return
        val perms = systemProvider.permissionsSnapshot()
        val sysContacts = if (perms.readContacts) systemProvider.readSystemContacts().orEmpty() else null
        val activeContacts = sysContacts.orEmpty()

        val sysCallLogs = if (requested.selectedTab == PhoneTab.RECENTS && perms.readCallLog) {
            try {
                systemProvider.readSystemCallLogs(activeContacts)
            } catch (_: RuntimeException) {
                null
            }
        } else null
        val carrierReady = systemProvider.voicemailReady()
        val sysVoicemails = if (carrierReady) systemProvider.readSystemVoicemails(activeContacts) else null
        val blocked = blockedNumbersStore.readBlockedNumbers()
        val canSystemBlock = blockedNumbersStore.canUseSystemBlocking()
        val current = systemProvider.permissionsSnapshot()
        if (uiState.value.providerRead != ticket) return
        if (perms != current || (carrierReady && !systemProvider.canReadVoicemail())) {
            discardRevokedRows()
            _uiState.update { state ->
                if (state.providerRead != ticket) state else state.clearRecents().copy(
                    permissions = current,
                    recentsSource = when {
                        !current.readCallLog -> PhoneDataSource.PERMISSION_REQUIRED
                        !perms.readCallLog -> PhoneDataSource.LOADING
                        else -> PhoneDataSource.FAILED
                    },
                    providerRead = if (!perms.readCallLog && current.readCallLog) nextRead.incrementAndGet() else ticket,
                )
            }
            return
        }

        _uiState.update { state ->
            if (state.providerRead != ticket) return@update state
            val calls = when {
                state.selectedTab != PhoneTab.RECENTS -> null
                state.recentsFilter == RecentsFilter.MISSED -> sysCallLogs?.filter { it.direction == CallDirection.MISSED }
                else -> sysCallLogs
            }
            state.copy(
                permissions = perms,
                contacts = activeContacts,
                contactDetail = state.contactDetail?.let { detail ->
                    activeContacts.firstOrNull {
                        it.id == detail.contact.id && PhoneBlockingUtils.numbersMatch(it.phoneNumber, detail.contact.phoneNumber)
                    }?.let { detail.copy(contact = it) }
                },
                expandedRecentId = state.expandedRecentId?.takeIf { id -> calls?.any { it.id == id } == true },
                contactsSource = if (sysContacts != null) PhoneDataSource.SYSTEM_PROVIDER else PhoneDataSource.PERMISSION_REQUIRED,
                recents = calls.orEmpty(),
                recentsSource = when {
                    state.selectedTab != PhoneTab.RECENTS -> PhoneDataSource.LOADING
                    !perms.readCallLog -> PhoneDataSource.PERMISSION_REQUIRED
                    calls == null -> PhoneDataSource.FAILED
                    else -> PhoneDataSource.SYSTEM_PROVIDER
                },
                voicemails = sysVoicemails.orEmpty(),
                voicemailPlayback = state.voicemailPlayback.takeIf { play ->
                    play.voicemailId == null || sysVoicemails?.any { it.id == play.voicemailId } == true
                } ?: VoicemailPlaybackState(),
                pendingVoicemailDelete = state.pendingVoicemailDelete?.takeIf { asked -> sysVoicemails?.any(asked::isSameVoicemail) == true },
                voicemailSource = when {
                    !carrierReady -> PhoneDataSource.PERMISSION_REQUIRED
                    sysVoicemails == null -> PhoneDataSource.FAILED
                    else -> PhoneDataSource.SYSTEM_PROVIDER
                },
                blockedNumbers = if (canSystemBlock) blocked else blocked.filter { it.source == BlockedNumberSource.LOCAL },
                canUseSystemBlocking = canSystemBlock,
            ).withoutUnavailableTab()
        }
    }

    fun selectTab(tab: PhoneTab) {
        _uiState.update { it.switchTab(tab) }
    }

    internal fun openVoicemailTab() {
        _uiState.update { state ->
            if (state.voicemailReady) state.switchTab(PhoneTab.VOICEMAIL)
            else state.copy(phoneStatusMessage = "Voicemail is unavailable.")
        }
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

    private fun PhoneUiState.editDial(number: String) = copy(
        dialInput = number,
        dialRevision = dialRevision + 1,
        phoneStatusMessage = phoneStatusMessage.takeUnless { it == INVALID_DIAL_NUMBER },
        callNotice = callNotice.takeIf { callHandoff != null },
    )

    fun appendDialChar(ch: String) {
        if (ch.length != 1 || !AlphaDialHandoff.isDialCharacter(ch[0])) return
        _uiState.update { state ->
            if (state.dialInput.hasRoomForDialDigit) state.editDial(state.dialInput + ch) else state
        }
    }

    fun backspaceDial() {
        _uiState.update { state ->
            if (state.dialInput.isEmpty()) state else state.editDial(state.dialInput.dropLast(1))
        }
    }

    fun clearDial() {
        _uiState.update { it.editDial("") }
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    internal fun openDialIntent(action: String?, scheme: String?, rawNumber: String?, hasFragment: Boolean = false) {
        val dial = action == "android.intent.action.DIAL"
        if (!dial && (action != "android.intent.action.VIEW" || !scheme.equals("tel", true))) return
        val bare = dial && rawNumber.isNullOrEmpty() && (scheme.isNullOrEmpty() || scheme.equals("tel", true))
        val number = if (hasFragment) "" else PhoneDialUriParser.extractDialableFromIntent(action, scheme, rawNumber)
        showDialInput(number, bare && !hasFragment)
    }

    fun prefillDialFromIntent(number: String): Boolean {
        val cleaned = PhoneDialUriParser.parseDialableNumber(number)
        return cleaned.isNotEmpty() && showDialInput(cleaned, false)
    }

    internal fun openAgentKeypad(numbers: List<String>, allowBlank: Boolean): Boolean {
        val number = numbers.map(AlphaDialHandoff::dialText).distinct().singleOrNull().orEmpty()
        return showDialInput(number, allowBlank && numbers.isEmpty())
    }

    private fun showDialInput(number: String, emptyKeypad: Boolean): Boolean {
        val accepted = number.isNotEmpty() || emptyKeypad
        _uiState.update { state ->
            val keypad = state.switchTab(PhoneTab.KEYPAD).editDial(number).copy(contactDetail = null)
            if (accepted) keypad else keypad.copy(phoneStatusMessage = INVALID_DIAL_NUMBER)
        }
        return accepted
    }

    internal fun checkingDialTarget(waiting: Boolean) {
        _uiState.update { it.copy(checkingDialTarget = waiting) }
    }

    internal fun canCallFromScreen(shown: PhoneUiState, target: String, name: String?): Boolean =
        uiState.value === shown && shown.canRequestCall && target.isNotBlank() &&
            (shown.selectedTab != PhoneTab.KEYPAD || name != null || target == shown.dialInput)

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
            state.switchTab(PhoneTab.CONTACTS).copy(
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
        saveNewContactDraft(draft)
    }

    internal fun saveNewContactDraft(draft: NewContactDraft) {
        if (_uiState.value.newContactDraft !== draft) return
        insertContact(draft.name, draft.phone, draft.label, false, draft)
    }

    fun toggleFavorite(contactId: String) {
        val target = _uiState.value.contacts.firstOrNull { it.id == contactId } ?: return
        val nextStarred = !target.isFavorite
        if (!systemProvider.setContactStarred(contactId, nextStarred)) {
            _uiState.update { it.copy(phoneStatusMessage = "Could not update this favorite.") }
            return
        }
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
        insertContact(name, phoneNumber, role, isFavorite, null)
    }

    private fun insertContact(
        name: String,
        phoneNumber: String,
        role: String,
        isFavorite: Boolean,
        originalDraft: NewContactDraft?,
    ) {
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
            _uiState.update { state ->
                when {
                    originalDraft == null -> state
                    state.newContactDraft === originalDraft -> state.copy(newContactDraft = null, phoneStatusMessage = null)
                    state.newContactDraft?.visit == originalDraft.visit ->
                        state.copy(phoneStatusMessage = "Contact saved. Newer edits remain in the form.")
                    else -> state
                }
            }
            uiState.value.providerRead?.let { refreshFromSystemProviders(it) }
            return
        }

        _uiState.update { state ->
            if (originalDraft != null && state.newContactDraft !== originalDraft) state
            else state.copy(phoneStatusMessage = "Contact save not confirmed. Check Contacts and permissions before retrying.")
        }
    }

    fun startCall(phoneNumber: String, displayName: String? = null) {
        val shown = _uiState.value
        val trimmed = phoneNumber.trim()
        if (!shown.canRequestCall || trimmed.isEmpty() || TelecomCallBridge.liveCall.value != null) return
        val destination = AlphaDialHandoff.dialText(trimmed)
        if (destination.isEmpty()) {
            _uiState.update { it.copy(phoneStatusMessage = INVALID_DIAL_NUMBER) }
            return
        }
        val ticket = nextCall.incrementAndGet()
        if (!_uiState.compareAndSet(shown, shown.copy(callHandoff = ticket, callNotice = null))) return
        val outcome = try {
            systemProvider.placeSystemCall(destination)
        } catch (_: RuntimeException) {
            CallPlaceOutcome.UNKNOWN
        }
        _uiState.update { state ->
            if (state.callHandoff != ticket) return@update state
            val placed = outcome == CallPlaceOutcome.TELECOM_PLACED
            val clear = placed && state.selectedTab == PhoneTab.KEYPAD && shown.selectedTab == PhoneTab.KEYPAD &&
                state.dialRevision == shown.dialRevision && state.dialInput == trimmed
            val result = if (clear) state.editDial("") else state
            result.copy(
                callHandoff = ticket.takeUnless { outcome == CallPlaceOutcome.FAILED },
                callNotice = when (outcome) {
                    CallPlaceOutcome.UNKNOWN -> "Alpha can’t tell whether the call started. Check Phone before trying again."
                    CallPlaceOutcome.FAILED -> if (displayName.isNullOrBlank()) "Could not start the call."
                        else "Could not start the call to $displayName."
                    else -> null
                },
                contactDetail = if (placed && state.contactDetail === shown.contactDetail) null else state.contactDetail,
            )
        }
    }

    internal fun onTelecomChanged(call: ActiveCallState?) {
        _uiState.update { state ->
            if (call != null) state.copy(activeCall = call, callHandoff = null, callNotice = null)
            else state.copy(activeCall = null)
        }
    }

    fun toggleMute() {
        TelecomCallBridge.toggleMuted()
    }

    fun toggleSpeaker() {
        TelecomCallBridge.toggleSpeaker()
    }

    fun answerCall() {
        TelecomCallBridge.answerActiveCall()
    }

    fun chooseLine(index: Int) {
        TelecomCallBridge.chooseLine(index)
    }

    fun endCall() {
        TelecomCallBridge.endOrRejectActiveCall()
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

        val current = systemProvider.permissionsSnapshot()
        if ((snapshot.permissions.readContacts && !current.readContacts) ||
            (snapshot.permissions.readCallLog && !current.readCallLog)
        ) {
            discardRevokedRows()
            return
        }
        _uiState.update { state ->
            if (state.providerRead != snapshot.providerRead || state.recents.none { it === target } ||
                state.contacts !== snapshot.contacts ||
                state.blockedNumbers != snapshot.blockedNumbers || state.voicemails != snapshot.voicemails
            ) return@update state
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
                    detail = "Saved contact (${contact.labelOf(target.phoneNumber)})",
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
        _uiState.update { state ->
            if (playback.voicemailId != null && state.voicemails.none { it.id == playback.voicemailId }) state
            else state.copy(voicemailPlayback = playback)
        }
    }

    fun markVoicemailRead(voicemailId: String) {
        if (!systemProvider.markVoicemailRead(voicemailId)) {
            _uiState.update { it.copy(phoneStatusMessage = "Could not mark this voicemail as read.") }
            return
        }
        _uiState.update { state ->
            state.copy(
                voicemails = state.voicemails.map { vm ->
                    if (vm.id == voicemailId) vm.copy(isRead = true) else vm
                },
            )
        }
    }

    // spec/app/phone/voicemail.md, "Delete asks first, stops playback, and Keep closes the question"
    internal fun askDeleteVoicemail(voicemail: VoicemailEntry) {
        _uiState.update { state ->
            if (state.voicemails.none(voicemail::isSameVoicemail)) state
            else state.copy(
                pendingVoicemailDelete = voicemail,
                voicemailPlayback = VoicemailPlaybackState(speakerOn = state.voicemailPlayback.speakerOn),
            )
        }
    }

    internal fun keepVoicemail() {
        _uiState.update { it.copy(pendingVoicemailDelete = null) }
    }

    // spec/app/phone/voicemail.md, "A voicemail is removed only by confirming, once"
    internal fun confirmDeleteVoicemail(voicemail: VoicemailEntry) {
        val before = _uiState.getAndUpdate { state ->
            if (state.pendingVoicemailDelete == voicemail) state.copy(pendingVoicemailDelete = null) else state
        }
        if (before.pendingVoicemailDelete == voicemail && before.voicemails.any(voicemail::isSameVoicemail)) {
            deleteVoicemail(voicemail.id)
        }
    }

    fun deleteVoicemail(voicemailId: String) {
        if (!systemProvider.deleteSystemVoicemail(voicemailId)) {
            _uiState.update { it.copy(phoneStatusMessage = "Could not delete this voicemail.") }
            return
        }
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
                blockedInput = if (ok && state.blockedInput.trim() == trimmed) "" else state.blockedInput,
                phoneStatusMessage = when {
                    !ok -> "Could not block number."
                    refreshed.any { it.source == BlockedNumberSource.SYSTEM && PhoneBlockingUtils.numbersMatch(it.phoneNumber, trimmed) } ->
                        "Blocked $formatted"
                    else -> "Marked $formatted locally. Android has not confirmed blocking calls."
                },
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
                phoneStatusMessage = when {
                    PhoneBlockingUtils.isBlocked(trimmed, refreshed) || !ok -> "Could not unblock $formatted."
                    else -> "Unblocked $formatted"
                },
            )
        }
        return ok
    }

    fun isNumberBlocked(phoneNumber: String): Boolean {
        return PhoneBlockingUtils.isBlocked(phoneNumber, _uiState.value.blockedNumbers)
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(phoneStatusMessage = null, callNotice = null) }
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
            metadata = buildMap {
                put("tab", tabKey)
                put("contactCount", state.contacts.size.toString())
                if (state.selectedTab == PhoneTab.RECENTS && state.recentsSource == PhoneDataSource.SYSTEM_PROVIDER) {
                    put("recentCount", state.recents.size.toString())
                }
                if (state.voicemailSource == PhoneDataSource.SYSTEM_PROVIDER) {
                    put("voicemailCount", state.voicemails.size.toString())
                }
                put("blockedCount", state.blockedNumbers.size.toString())
            },
        )
    }
}

// spec/app/phone/index.md, "Story: See my recent calls"; spec/app/phone/voicemail.md, "Story: See my voicemail"
internal class PendingPhoneOpen(private val store: PhoneStore) {
    private data class Position(
        val tab: PhoneTab, val filter: RecentsFilter, val search: String, val dial: String, val revision: Long,
    )
    private class Request(val position: Position, val handoff: (() -> VerifiedAgentOpen?)?)
    private var pending: Request? = null

    private fun position() = with(store.uiState.value) {
        if (activeCall != null || newContactDraft != null || contactDetail != null || showBlockedNumbersSheet || expandedRecentId != null) null
        else Position(selectedTab, recentsFilter, searchQuery, dialInput, dialRevision)
    }

    fun cancel() {
        val request = pending ?: return
        pending = null
        store.checkingDialTarget(false)
        request.handoff?.invoke()?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
    }

    fun waitForRead(handoff: (() -> VerifiedAgentOpen?)? = null): Boolean {
        cancel()
        val position = position()
        if (position == null) {
            handoff?.invoke()?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        pending = Request(position, handoff)
        store.checkingDialTarget(handoff != null && position.tab == PhoneTab.KEYPAD)
        return true
    }

    fun finish(ticket: Long) {
        val request = pending ?: return
        if (store.uiState.value.providerRead != ticket) return
        if (request.position != position()) return cancel()
        pending = null
        if (request.handoff == null) {
            store.openVoicemailTab()
            return
        }
        val verified = try {
            request.handoff.invoke()
        } finally {
            if (pending == null) store.checkingDialTarget(false)
        }
        if (verified == null) return
        if (pending != null || request.position != position() || store.uiState.value.providerRead != ticket) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return
        }
        PhoneAgentOpenHandler.apply(store, verified)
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
        val tab = PhoneTab.named(tabCandidate)
        if (!tabCandidate.isNullOrBlank() && tab == null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        if (tab == PhoneTab.VOICEMAIL && !store.uiState.value.voicemailReady) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val numbers = buildList<String> {
            if (firstLower == "dial") target.secondSegment()?.let(::add)
            for (key in listOf("number", "phone", "phoneNumber")) {
                target.queryParams[key]?.let(::add)
                target.payloadString(key)?.let(::add)
            }
        }
        if (numbers.isNotEmpty() || firstLower == "dial" || tab == PhoneTab.KEYPAD) {
            val query = verified.uri.substringAfter('?', "").substringBefore('#')
            val pathLimit = if (firstLower == "dial") 2 else 1
            val unambiguous = '#' !in verified.uri && '+' !in query && target.pathSegments.size <= pathLimit &&
                query.split('&').count { it.isNotEmpty() } == target.queryParams.size
            val accepted = store.openAgentKeypad(
                if (unambiguous) numbers else emptyList(),
                unambiguous && tab == PhoneTab.KEYPAD && firstLower != "dial",
            )
            when {
                !accepted -> verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                numbers.isEmpty() -> verified.reply(true, """{"view":"phone"}""", null)
                else -> verified.reply(true, """{"view":"phone","action":"dial_prefill"}""", null)
            }
            return accepted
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
        if (tab != null) store.selectTab(tab)
        val search = target.queryOrPayload("search", "q")
        if (!search.isNullOrBlank()) {
            store.updateSearch(search)
        }
        verified.reply(true, """{"view":"phone"}""", null)
        return true
    }
}
