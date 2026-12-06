package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val PHONE_SEARCH_LABEL = "Search contacts & places"
internal const val NEW_CONTACT_LABEL = "New contact"
internal const val CANCEL_CONTACT_LABEL = "Cancel"
internal const val DIAL_BACKSPACE_LABEL = "Backspace"

internal val PhoneUiState.showsPhoneSearch: Boolean
    get() = selectedTab != PhoneTab.KEYPAD

internal fun PhoneStore.phoneScreenSurface(state: PhoneUiState): ScreenSurface? {
    if (state.activeCall != null || state.selectedContact != null) return null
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
