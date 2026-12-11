package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val CONTACTS_SEARCH_LABEL = "Search contacts"
internal const val NEW_CONTACT_LABEL = "New contact"
internal const val CLOSE_CONTACT_LABEL = "Close contact"
internal const val EDIT_CONTACT_LABEL = "Edit contact"
internal const val CANCEL_DRAFT_LABEL = "Cancel"

internal fun ContactsStore.contactsScreenSurface(
    state: ContactsUiState,
    changeFavorite: suspend (String) -> Boolean = { toggleFavorite(it) },
): ScreenSurface? {
    if (state.pendingDeleteContactId != null) return null

    state.pendingDisambiguation?.let { disambig ->
        val nameCounts = disambig.choices.groupingBy { it.contact.displayName }.eachCount()
        val controls = buildList {
            for (choice in disambig.choices) {
                val label = if ((nameCounts[choice.contact.displayName] ?: 0) > 1 && choice.phone != null) {
                    "${choice.contact.displayName} (${choice.phone.number})"
                } else {
                    choice.contact.displayName
                }
                add(
                    ScreenControl.Button(label) {
                        selectDisambiguatedContact(choice.contact.id)
                    },
                )
            }
            add(
                ScreenControl.Button(CANCEL_DRAFT_LABEL) {
                    dismissDisambiguation()
                    uiState.value.pendingDisambiguation == null
                },
            )
        }
        return ScreenSurface(
            view = "contacts",
            layer = "contacts-disambiguation",
            controls = controls,
        )
    }

    state.draft?.let { draft ->
        return ScreenSurface(
            view = "contacts",
            layer = if (draft.isEditing) "contacts-edit" else "contacts-new",
            controls = listOf(
                ScreenControl.Field(ContactDraftField.NAME.label) { value ->
                    updateDraftField(draft.visit, ContactDraftField.NAME, value)
                },
                ScreenControl.Field(ContactDraftField.PHONE.label) { value ->
                    updateDraftField(draft.visit, ContactDraftField.PHONE, value)
                },
                ScreenControl.Field(ContactDraftField.EMAIL.label) { value ->
                    updateDraftField(draft.visit, ContactDraftField.EMAIL, value)
                },
                ScreenControl.Field(ContactDraftField.COMPANY.label) { value ->
                    updateDraftField(draft.visit, ContactDraftField.COMPANY, value)
                },
                ScreenControl.Field(ContactDraftField.JOB_TITLE.label) { value ->
                    updateDraftField(draft.visit, ContactDraftField.JOB_TITLE, value)
                },
                ScreenControl.Field(ContactDraftField.NOTES.label, multiline = true) { value ->
                    updateDraftField(draft.visit, ContactDraftField.NOTES, value)
                },
                ScreenControl.Button(CANCEL_DRAFT_LABEL) {
                    closeDraft(draft.visit)
                },
            ),
        )
    }

    state.selectedContact?.let { selected ->
        return ScreenSurface(
            view = "contacts",
            layer = "contacts-detail",
            controls = listOf(
                ScreenControl.Button(CLOSE_CONTACT_LABEL) {
                    closeDetail()
                    uiState.value.selectedContactId == null
                },
                ScreenControl.Button(EDIT_CONTACT_LABEL) {
                    openEditContactDraft(selected.id) != null
                },
                ScreenControl.Button(if (selected.isFavorite) "Remove favorite" else "Add favorite") {
                    changeFavorite(selected.id)
                },
            ),
        )
    }

    val controls = buildList {
        add(
            ScreenControl.Field(CONTACTS_SEARCH_LABEL) { value ->
                updateSearch(value)
                uiState.value.searchQuery == value
            },
        )
        for (filter in ContactsFilter.entries) {
            add(
                ScreenControl.Button(filter.label) {
                    selectFilter(filter)
                    uiState.value.filter == filter
                },
            )
        }
        if (!state.isPickerMode) {
            add(
                ScreenControl.Button(NEW_CONTACT_LABEL) {
                    openNewContactDraft()
                    uiState.value.draft != null
                },
            )
        }
    }
    val layer = when {
        state.isPickerMode -> "contacts-picker"
        state.filter == ContactsFilter.FAVORITES -> "contacts-favorites"
        else -> "contacts-list"
    }
    return ScreenSurface("contacts", layer, controls)
}
