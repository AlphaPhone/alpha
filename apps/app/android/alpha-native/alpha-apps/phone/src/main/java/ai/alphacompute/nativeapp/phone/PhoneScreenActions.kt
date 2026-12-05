package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val PHONE_SEARCH_LABEL = "Search contacts & places"

internal val PhoneUiState.showsPhoneSearch: Boolean
    get() = selectedTab != PhoneTab.KEYPAD

internal fun PhoneStore.phoneScreenSurface(state: PhoneUiState): ScreenSurface? {
    if (state.activeCall != null || state.selectedContact != null || state.showAddContactDialog) return null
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
    }
    return ScreenSurface("phone", layer, controls)
}
