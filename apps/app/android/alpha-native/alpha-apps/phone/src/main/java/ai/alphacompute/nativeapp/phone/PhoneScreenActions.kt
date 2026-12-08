package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val PHONE_SEARCH_LABEL = "Search contacts & places"
internal const val NEW_CONTACT_LABEL = "New contact"
internal const val CANCEL_CONTACT_LABEL = "Cancel"
internal const val DIAL_BACKSPACE_LABEL = "Backspace"
internal const val CONTACT_DETAILS_TITLE = "Contact details"
internal const val CLOSE_CONTACT_DETAILS_LABEL = "Close contact details"

internal val PhoneUiState.showsPhoneSearch: Boolean
    get() = selectedTab != PhoneTab.KEYPAD

internal fun PhoneStore.phoneScreenSurface(state: PhoneUiState, detailDrawn: StateFlow<Long?>): ScreenSurface? {
    if (state.activeCall != null || state.showBlockedNumbersSheet) return null
    val detail = state.contactDetail
    if (detail != null) {
        if (state.newContactDraft != null || detailDrawn.value != detail.visit) return null
        return ScreenSurface("phone", "phone-contact-details", listOf(
            ScreenControl.Button(CLOSE_CONTACT_DETAILS_LABEL) {
                closeDrawnContactDetail(state, detail.visit, detailDrawn)
            },
        ))
    }
    if (detailDrawn.value != null) return null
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
        PhoneTab.VOICEMAIL -> "phone-voicemail"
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

private suspend fun PhoneStore.closeDrawnContactDetail(
    before: PhoneUiState,
    visit: Long,
    detailDrawn: StateFlow<Long?>,
): Boolean? {
    fun stayedAtSource(state: PhoneUiState): Boolean =
        state.selectedTab == before.selectedTab && state.searchQuery == before.searchQuery &&
            state.expandedRecentId == before.expandedRecentId && state.activeCall == null && state.newContactDraft == null

    if (detailDrawn.value != visit || TelecomCallBridge.liveCall.value != null ||
        !closeContactDetail(visit) { stayedAtSource(it) }) return false
    return combine(uiState, detailDrawn, TelecomCallBridge.liveCall) { state, drawn, call ->
        if (!stayedAtSource(state) || state.contactDetail != null || call != null) false
        else if (drawn == null) true
        else null
    }.first { it != null }?.takeIf { it }
}
