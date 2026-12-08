package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val PHONE_SEARCH_LABEL = "Search contacts & places"
internal const val NEW_CONTACT_LABEL = "New contact"
internal const val CANCEL_CONTACT_LABEL = "Cancel"
internal const val DIAL_BACKSPACE_LABEL = "Backspace"
internal const val RECENT_CONTACT_LABEL = "Contact"
internal const val CONTACT_DETAILS_TITLE = "Contact details"
internal const val CLOSE_CONTACT_DETAILS_LABEL = "Close contact details"

internal class MountedRecentContact(val target: RecentContactTarget)
internal class MountedContactDraftSource(val source: ContactDraftSource)
internal class MountedContactDraft(val visit: Long)
internal class MountedContactDraftControl(val stillDrawn: () -> Boolean)

internal data class DrawnContactDraft(
    val mount: MountedContactDraft,
    val draft: NewContactDraft,
    val fields: Map<NewContactField, MountedContactDraftControl>,
    val cancel: MountedContactDraftControl?,
) {
    fun visible() = copy(fields = fields.filterValues { it.stillDrawn() }, cancel = cancel?.takeIf { it.stillDrawn() })
}

internal data class PhoneScreenAnchors(
    val recentContact: MountedRecentContact? = null,
    val contactDetailVisit: Long? = null,
    val contactDraftSource: MountedContactDraftSource? = null,
    val contactDraft: DrawnContactDraft? = null,
    val search: DrawnSearchPill<PhoneUiState>? = null,
)

class PhoneScreenFrame internal constructor(internal val state: PhoneUiState, internal val anchors: PhoneScreenAnchors)

internal class PhoneScreenMounts(private val canOpenContactDraft: (PhoneUiState, ContactDraftSource) -> Boolean) {
    private val placement = MutableStateFlow(PhoneScreenAnchors())
    val drawn: StateFlow<PhoneScreenAnchors> get() = placement
    private var presented: PhoneScreenFrame? = null
    val searchPills = SearchPillFrames<PhoneUiState>()

    fun frame(state: PhoneUiState?): PhoneScreenFrame? {
        val search = searchPills.capture(state?.takeIf {
            it.showsPhoneSearch && it.activeCall == null && it.contactDetail == null && it.newContactDraft == null
        })
        return state?.let { current ->
            val placement = drawn.value
            val source = placement.contactDraftSource?.takeIf { canOpenContactDraft(current, it.source) }
            val anchors = placement.copy(contactDraftSource = source, contactDraft = placement.contactDraft?.visible(), search = search)
            presented?.takeIf { it.state === current && it.anchors == anchors } ?: PhoneScreenFrame(current, anchors)
        }.also { presented = it }
    }

    fun recentContact(mounted: MountedRecentContact, visible: Boolean) {
        placement.update { it.copy(recentContact = if (visible) mounted else it.recentContact.takeUnless { previous -> previous === mounted }) }
    }

    fun contactDetail(visit: Long, visible: Boolean) {
        placement.update { it.copy(contactDetailVisit = if (visible) visit else it.contactDetailVisit.takeUnless { previous -> previous == visit }) }
    }

    fun contactDraftSource(mounted: MountedContactDraftSource, visible: Boolean) {
        placement.update {
            it.copy(contactDraftSource = if (visible) mounted else it.contactDraftSource.takeUnless { previous -> previous === mounted })
        }
    }

    fun contactDraft(drawn: DrawnContactDraft) {
        placement.update { it.copy(contactDraft = drawn) }
    }

    fun retireContactDraft(mount: MountedContactDraft) {
        placement.update { it.copy(contactDraft = it.contactDraft.takeUnless { previous -> previous?.mount === mount }) }
    }
}

internal val PhoneUiState.showsPhoneSearch: Boolean
    get() = selectedTab != PhoneTab.KEYPAD

internal fun PhoneStore.phoneScreenSurface(frame: PhoneScreenFrame, mounts: PhoneScreenMounts): ScreenSurface? {
    val state = frame.state
    val detail = state.contactDetail
    val draft = frame.anchors.contactDraft
    if (state.activeCall != null || state.showBlockedNumbersSheet || detail?.visit != frame.anchors.contactDetailVisit ||
        state.newContactDraft !== draft?.draft
    ) return null
    if (detail != null) {
        if (state.newContactDraft != null) return null
        return ScreenSurface("phone", "phone-contact-details", listOf(
            ScreenControl.Button(CLOSE_CONTACT_DETAILS_LABEL) {
                closeDrawnContactDetail(state, detail.visit, mounts)
            },
        ))
    }
    if (draft != null) {
        val controls = buildList {
            for ((field, mounted) in draft.fields) {
                add(ScreenControl.Field(field.label) { value -> fillDrawnContactField(state, draft, field, mounted, value, mounts) })
            }
            if (draft.cancel != null) add(ScreenControl.Button(CANCEL_CONTACT_LABEL) { closeNewContactDraft(draft.mount.visit) })
        }
        return controls.takeIf { it.isNotEmpty() }?.let { ScreenSurface("phone", "phone-new-contact", it) }
    }
    val layer = when (state.selectedTab) {
        PhoneTab.RECENTS -> "phone-recents"
        PhoneTab.CONTACTS -> "phone-contacts"
        PhoneTab.KEYPAD -> "phone-keypad"
        PhoneTab.VOICEMAIL -> "phone-voicemail"
    }
    val controls = buildList {
        if (state.showsPhoneSearch) {
            add(ScreenControl.Field(PHONE_SEARCH_LABEL) { value ->
                updateSearch(value)
                uiState.value.searchQuery == value
            })
            if (state.searchQuery.isNotEmpty()) frame.anchors.search?.clearButton(uiState, state.copy(searchQuery = ""))?.let(::add)
        }
        for (tab in PhoneTab.entries) {
            add(ScreenControl.Button(tab.label) {
                selectTab(tab)
                uiState.value.selectedTab == tab
            })
        }
        frame.anchors.recentContact?.takeIf { state.expandedRecentContact(it.target) != null }?.let { mounted ->
            add(ScreenControl.Button(RECENT_CONTACT_LABEL) { openDrawnRecentContact(state, mounted, mounts) })
        }
        frame.anchors.contactDraftSource?.let { mounted ->
            add(ScreenControl.Button(mounted.source.label) { openDrawnContactDraft(state, mounted, mounts) })
        }
        if (state.selectedTab == PhoneTab.CONTACTS) {
            add(ScreenControl.Button(NEW_CONTACT_LABEL) { openNewContactDraft() })
        }
        if (state.selectedTab == PhoneTab.KEYPAD) {
            if (state.dialInput.hasRoomForDialDigit) {
                for (key in keypadRows.flatten()) {
                    add(ScreenControl.Button(key.digit) {
                        appendDialChar(key.digit)
                        uiState.value.dialInput == state.dialInput + key.digit
                    })
                }
            }
            if (state.dialInput.isNotEmpty()) {
                add(ScreenControl.Button(DIAL_BACKSPACE_LABEL) {
                    backspaceDial()
                    uiState.value.dialInput == state.dialInput.dropLast(1)
                })
            }
        }
    }
    return ScreenSurface("phone", layer, controls)
}

private suspend fun PhoneStore.openDrawnContactDraft(
    before: PhoneUiState,
    mounted: MountedContactDraftSource,
    mounts: PhoneScreenMounts,
): Boolean? {
    val opened = startAddContactFromNumber(mounted.source) {
        it === before && mounts.drawn.value.contactDraftSource === mounted
    } ?: return false
    return awaitDrawnContactDraft(opened, mounts) { drawn ->
        drawn.fields[NewContactField.PHONE]?.stillDrawn()?.takeIf { it }
    }
}

private suspend fun PhoneStore.fillDrawnContactField(
    before: PhoneUiState,
    source: DrawnContactDraft,
    field: NewContactField,
    mounted: MountedContactDraftControl,
    value: String,
    mounts: PhoneScreenMounts,
): Boolean? {
    val written = updateNewContactDraft(source.mount.visit, field, value) { state ->
        val drawn = mounts.drawn.value.contactDraft
        state === before && state.activeCall == null && TelecomCallBridge.liveCall.value == null &&
            drawn != null && drawn.mount === source.mount && drawn.draft === source.draft &&
            drawn.fields[field] === mounted && mounted.stillDrawn()
    } ?: return false
    return awaitDrawnContactDraft(written, mounts) { drawn ->
        val placed = drawn.fields[field]
        if (drawn.mount !== source.mount || (placed != null && placed !== mounted)) false
        else mounted.stillDrawn().takeIf { it && placed === mounted }
    }
}

private suspend fun PhoneStore.awaitDrawnContactDraft(
    expected: NewContactDraft,
    mounts: PhoneScreenMounts,
    confirms: (DrawnContactDraft) -> Boolean?,
): Boolean? {
    fun mountedDraft(state: PhoneUiState, drawn: PhoneScreenAnchors, call: ActiveCallState?): Boolean? =
        if (state.newContactDraft !== expected || state.selectedTab != PhoneTab.CONTACTS || state.activeCall != null || call != null) false
        else drawn.contactDraft?.takeIf { it.draft === expected }?.let(confirms)

    val settled = combine(uiState, mounts.drawn, TelecomCallBridge.liveCall, ::mountedDraft).first { it != null }
    return true.takeIf { settled == true && mountedDraft(uiState.value, mounts.drawn.value, TelecomCallBridge.liveCall.value) == true }
}

private suspend fun PhoneStore.openDrawnRecentContact(
    before: PhoneUiState,
    mounted: MountedRecentContact,
    mounts: PhoneScreenMounts,
): Boolean? {
    val opened = openRecentContactDetail(mounted.target) {
        it.searchQuery == before.searchQuery && mounts.drawn.value.recentContact === mounted && TelecomCallBridge.liveCall.value == null
    } ?: return false
    return combine(uiState, mounts.drawn, TelecomCallBridge.liveCall) { state, drawn, call ->
        if (state.contactDetail !== opened || state.searchQuery != before.searchQuery ||
            state.expandedRecentContact(mounted.target) == null || state.activeCall != null ||
            state.newContactDraft != null || call != null) false
        else if (drawn.contactDetailVisit == opened.visit) true
        else null
    }.first { it != null }?.takeIf { it }
}

private suspend fun PhoneStore.closeDrawnContactDetail(
    before: PhoneUiState,
    visit: Long,
    mounts: PhoneScreenMounts,
): Boolean? {
    fun stayedAtSource(state: PhoneUiState): Boolean =
        state.selectedTab == before.selectedTab && state.searchQuery == before.searchQuery &&
            state.expandedRecentId == before.expandedRecentId && state.activeCall == null && state.newContactDraft == null

    if (mounts.drawn.value.contactDetailVisit != visit || TelecomCallBridge.liveCall.value != null ||
        !closeContactDetail(visit) { stayedAtSource(it) }) return false
    return combine(uiState, mounts.drawn, TelecomCallBridge.liveCall) { state, drawn, call ->
        if (!stayedAtSource(state) || state.contactDetail != null || call != null) false
        else if (drawn.contactDetailVisit == null) true
        else null
    }.first { it != null }?.takeIf { it }
}
