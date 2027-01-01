package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow

internal const val CONTACTS_PERMISSION_HEADING = "Contacts off"
internal const val CONTACTS_SEARCH_LABEL = "Search contacts"
internal const val NEW_CONTACT_LABEL = "New contact"
internal const val CLOSE_CONTACT_LABEL = "Back to contacts"
internal const val EDIT_CONTACT_LABEL = "Edit contact"
internal const val CANCEL_DRAFT_LABEL = "Cancel"

internal enum class ContactsRegion { DIRECTORY, ROWS, DETAIL, DRAFT_HEADER, DRAFT_FIELDS }

internal sealed interface ContactsPlacement {
    data class Viewport(val region: ContactsRegion) : ContactsPlacement

    sealed interface Target : ContactsPlacement {
        val region: ContactsRegion
    }

    data object PermissionHeading : Target {
        override val region = ContactsRegion.DIRECTORY
    }

    enum class Button(override val region: ContactsRegion) : Target {
        FILTERS(ContactsRegion.DIRECTORY),
        NEW(ContactsRegion.DIRECTORY),
        BACK(ContactsRegion.DETAIL),
        EDIT(ContactsRegion.DETAIL),
        CANCEL(ContactsRegion.DRAFT_HEADER),
    }

    data class Field(val field: ContactDraftField) : Target {
        override val region = ContactsRegion.DRAFT_FIELDS
    }

    data class PhoneType(val kind: PhoneKind) : Target {
        override val region = ContactsRegion.DRAFT_FIELDS
        val label: String get() = "Phone ${kind.label}"
    }

    data class EmailType(val kind: EmailKind) : Target {
        override val region = ContactsRegion.DRAFT_FIELDS
        val label: String get() = "Email ${kind.label}"
    }

    data class Row(val contactId: String, val position: Int) : Target {
        override val region = ContactsRegion.ROWS
    }
}

internal class ContactsPlacements(private val changed: () -> Unit) {
    private class Placed(val mount: Any, val coordinates: LayoutCoordinates, val current: () -> Boolean)
    private val placed = mutableMapOf<ContactsPlacement, Placed>()

    fun report(key: ContactsPlacement, mount: Any, coordinates: LayoutCoordinates?, current: () -> Boolean = { true }) {
        if (coordinates != null) {
            placed[key] = Placed(mount, coordinates, current)
        } else if (placed[key]?.mount === mount) {
            placed.remove(key)
        } else {
            return
        }
        changed()
    }

    fun visibleTargets(rowBottom: Float): Set<ContactsPlacement.Target> =
        placed.keys.filterIsInstance<ContactsPlacement.Target>().filterTo(mutableSetOf()) { target ->
            val coordinates = placed[target]?.takeIf { it.current() }?.coordinates?.takeIf { it.isAttached } ?: return@filterTo false
            val viewport = placed[ContactsPlacement.Viewport(target.region)]?.coordinates?.takeIf { it.isAttached }
                ?: return@filterTo false
            val bounds = coordinates.boundsInWindow()
            if (target is ContactsPlacement.Row && bounds.bottom > rowBottom) return@filterTo false
            val visible = viewport.boundsInWindow()
            !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width && bounds.height + 1 >= coordinates.size.height &&
                bounds.left >= visible.left && bounds.top >= visible.top && bounds.right <= visible.right && bounds.bottom <= visible.bottom
        }
}

class ContactsScreenFrame internal constructor(
    internal val state: ContactsUiState,
    internal val search: DrawnSearchPill<ContactsUiState>?,
    internal val targets: Set<ContactsPlacement.Target>,
)

internal fun ContactsUiState.canOfferControls(): Boolean =
    permissions.readContacts && !isPickerMode && pendingDeleteContactId == null && pendingDisambiguation == null

internal fun ContactsUiState.showsPermissionNotice(): Boolean =
    !permissions.readContacts && dataSource == ContactsDataSource.PERMISSION_REQUIRED && contacts.isEmpty() &&
        !isPickerMode && draft == null && selectedContactId == null && pendingDeleteContactId == null &&
        pendingDisambiguation == null && statusBanner == null

// spec/app/contacts/index.md, "Story: Add or change a contact"
internal fun ContactsStore.contactsScreenSurface(
    frame: ContactsScreenFrame,
    confirm: suspend (ContactsUiState, (ContactsScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (state.showsPermissionNotice()) {
        if (state !== uiState.value || ContactsPlacement.PermissionHeading !in frame.targets) return null
        return ScreenSurface("contacts", "contacts-permission", listOf(ScreenControl.Heading(CONTACTS_PERMISSION_HEADING)))
    }
    if (!state.canOfferControls()) return null

    suspend fun confirmChange(matches: (ContactsScreenFrame) -> Boolean): Boolean? = confirm(uiState.value, matches)
    fun ContactsScreenFrame.isDirectory() = this.state.draft == null && this.state.selectedContactId == null &&
        this.state.canOfferControls()
    fun ContactsScreenFrame.hasDirectoryAnchor() = search != null || ContactsPlacement.Button.NEW in targets
    fun ContactsScreenFrame.showsSameDirectory() = isDirectory() &&
        this.state.filter == frame.state.filter && this.state.searchQuery == frame.state.searchQuery && hasDirectoryAnchor()

    state.draft?.let { draft ->
        if (!state.permissions.writeContacts) return null
        val controls = buildList {
            for (field in ContactDraftField.entries) {
                val target = ContactsPlacement.Field(field)
                if (target !in frame.targets) continue
                add(ScreenControl.Field(field.label, multiline = field == ContactDraftField.NOTES) { value ->
                    if (!updateDraftField(draft.visit, field, value)) return@Field false
                    confirmChange { after ->
                        val same = after.state.draft
                        same != null && same.visit == draft.visit && target in after.targets && field.read(same) == value
                    }
                })
            }
            if (!draft.isEditing) {
                fun pickKind(target: ContactsPlacement.Target, label: String, expected: ContactDraft, change: () -> Boolean) {
                    if (target !in frame.targets) return
                    add(if (expected == draft) ScreenControl.SelectedOption(label) else ScreenControl.Button(label) {
                        if (uiState.value !== state || !change()) return@Button false
                        confirmChange { after ->
                            after.state.draft == expected && target in after.targets && after.state.permissions.writeContacts
                        }
                    })
                }
                for (kind in PhoneKind.entries) {
                    val target = ContactsPlacement.PhoneType(kind)
                    pickKind(target, target.label, draft.copy(phoneKind = kind)) { updateDraftPhoneKind(draft.visit, kind) }
                }
                for (kind in EmailKind.entries) {
                    val target = ContactsPlacement.EmailType(kind)
                    pickKind(target, target.label, draft.copy(emailKind = kind)) { updateDraftEmailKind(draft.visit, kind) }
                }
            }
            if (ContactsPlacement.Button.CANCEL in frame.targets) {
                add(ScreenControl.Button(CANCEL_DRAFT_LABEL) {
                    if (!closeDraft(draft.visit)) return@Button false
                    confirmChange { after ->
                        after.state.draft == null && (if (state.selectedContactId == null) {
                            after.showsSameDirectory()
                        } else {
                            after.state.selectedContact?.id == state.selectedContactId &&
                                ContactsPlacement.Button.BACK in after.targets
                        })
                    }
                })
            }
        }
        return ScreenSurface("contacts", if (draft.isEditing) "contacts-edit" else "contacts-new", controls)
    }

    state.selectedContact?.let { selected ->
        val controls = buildList {
            if (ContactsPlacement.Button.BACK in frame.targets) {
                add(ScreenControl.Button(CLOSE_CONTACT_LABEL) {
                    closeDetail()
                    confirmChange { it.showsSameDirectory() }
                })
            }
            if (state.permissions.writeContacts && ContactsPlacement.Button.EDIT in frame.targets) {
                add(ScreenControl.Button(EDIT_CONTACT_LABEL) {
                    val visit = openEditContactDraft(selected.id) ?: return@Button false
                    confirmChange {
                        it.state.draft?.let { draft -> draft.visit == visit && draft.editingContactId == selected.id } == true &&
                            ContactsPlacement.Button.CANCEL in it.targets
                    }
                })
            }
        }
        return ScreenSurface("contacts", "contacts-detail", controls)
    }

    if (!frame.isDirectory()) return null
    val controls = buildList {
        frame.search?.let { search ->
            add(search.fillField(CONTACTS_SEARCH_LABEL, uiState, ::replaceSearchOnScreen))
            search.clearButton(uiState, ::replaceSearchOnScreen)?.let(::add)
        }
        if (ContactsPlacement.Button.FILTERS in frame.targets) {
            for (filter in ContactsFilter.entries) {
                if (state.filter == filter) add(ScreenControl.SelectedOption(filter.label))
                else add(ScreenControl.Button(filter.label) {
                    if (uiState.value !== state) return@Button false
                    selectFilter(filter)
                    confirmChange { after ->
                        val mounted = ContactsPlacement.Button.FILTERS in after.targets
                        after.isDirectory() && after.state.filter == filter && after.state.searchQuery == state.searchQuery &&
                            mounted == after.state.showsFilters && (mounted || after.hasDirectoryAnchor())
                    }
                })
            }
        }
        if (state.permissions.writeContacts && ContactsPlacement.Button.NEW in frame.targets) {
            add(ScreenControl.Button(NEW_CONTACT_LABEL) {
                val visit = openNewContactDraft()
                confirmChange { it.state.draft?.visit == visit && ContactsPlacement.Button.CANCEL in it.targets }
            })
        }
        val rows = frame.targets.filterIsInstance<ContactsPlacement.Row>()
            .filter { it.position in screenRowPositions }.sortedBy { it.position }
        for (row in rows) {
            if (size >= SCREEN_CONTROL_LIMIT) break
            add(ScreenControl.Button("Open contact in position ${row.position}") {
                if (!openContact(row.contactId)) return@Button false
                confirmChange { it.state.selectedContact?.id == row.contactId && ContactsPlacement.Button.BACK in it.targets }
            })
        }
    }
    return ScreenSurface("contacts", if (state.filter == ContactsFilter.FAVORITES) "contacts-favorites" else "contacts-list", controls)
}

private fun ContactDraftField.read(draft: ContactDraft): String = when (this) {
    ContactDraftField.NAME -> draft.displayName
    ContactDraftField.PHONE -> draft.phoneNumber
    ContactDraftField.SECONDARY_PHONE -> draft.secondaryPhoneNumber
    ContactDraftField.EMAIL -> draft.email
    ContactDraftField.COMPANY -> draft.company
    ContactDraftField.JOB_TITLE -> draft.jobTitle
    ContactDraftField.ADDRESS -> draft.address
    ContactDraftField.NOTES -> draft.notes
}
