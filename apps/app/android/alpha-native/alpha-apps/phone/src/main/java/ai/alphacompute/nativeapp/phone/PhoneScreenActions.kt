package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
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

internal data class PhoneScreenAnchors(
    val recentContact: MountedRecentContact? = null,
    val contactDetailVisit: Long? = null,
)

class PhoneScreenFrame internal constructor(internal val state: PhoneUiState, internal val anchors: PhoneScreenAnchors)

internal class PhoneScreenMounts {
    private val placement = MutableStateFlow(PhoneScreenAnchors())
    val drawn: StateFlow<PhoneScreenAnchors> get() = placement
    private var presented: PhoneScreenFrame? = null

    fun frame(state: PhoneUiState?): PhoneScreenFrame? {
        val anchors = drawn.value
        return state?.let {
            presented?.takeIf { frame -> frame.state === it && frame.anchors == anchors } ?: PhoneScreenFrame(it, anchors)
        }.also { presented = it }
    }

    fun recentContact(mounted: MountedRecentContact, visible: Boolean) {
        placement.update { it.copy(recentContact = if (visible) mounted else it.recentContact.takeUnless { previous -> previous === mounted }) }
    }

    fun contactDetail(visit: Long, visible: Boolean) {
        placement.update { it.copy(contactDetailVisit = if (visible) visit else it.contactDetailVisit.takeUnless { previous -> previous == visit }) }
    }
}

internal val PhoneUiState.showsPhoneSearch: Boolean
    get() = selectedTab != PhoneTab.KEYPAD

internal fun PhoneStore.phoneScreenSurface(frame: PhoneScreenFrame, mounts: PhoneScreenMounts): ScreenSurface? {
    val state = frame.state
    val detail = state.contactDetail
    if (state.activeCall != null || detail?.visit != frame.anchors.contactDetailVisit) return null
    if (detail != null) {
        if (state.newContactDraft != null) return null
        return ScreenSurface("phone", "phone-contact-details", listOf(
            ScreenControl.Button(CLOSE_CONTACT_DETAILS_LABEL) {
                closeDrawnContactDetail(state, detail.visit, mounts)
            },
        ))
    }
    state.newContactDraft?.let { draft ->
        return ScreenSurface("phone", "phone-new-contact", listOf(
            ScreenControl.Field(NewContactField.NAME.label) { updateNewContactDraft(draft.visit, NewContactField.NAME, it) },
            ScreenControl.Field(NewContactField.PHONE.label) { updateNewContactDraft(draft.visit, NewContactField.PHONE, it) },
            ScreenControl.Field(NewContactField.LABEL.label) { value ->
                updateNewContactDraft(draft.visit, NewContactField.LABEL, value) &&
                    uiState.value.newContactDraft?.let { it.visit == draft.visit && it.label == value } == true
            },
            ScreenControl.Button(CANCEL_CONTACT_LABEL) { closeNewContactDraft(draft.visit) },
        ))
    }
    val layer = when (state.selectedTab) {
        PhoneTab.RECENTS -> "phone-recents"
        PhoneTab.CONTACTS -> "phone-contacts"
        PhoneTab.KEYPAD -> "phone-keypad"
    }
    val controls = buildList {
        if (state.showsPhoneSearch) {
            add(ScreenControl.Field(PHONE_SEARCH_LABEL) { value ->
                updateSearch(value)
                uiState.value.searchQuery == value
            })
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
