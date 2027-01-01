package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenDock
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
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

internal val PhoneTab.screenDock get() = if (this == PhoneTab.KEYPAD) ScreenDock.STOWED_ABOVE_BAR else ScreenDock.WIDE

internal fun ScreenPlacements<PhoneTab>.visibleButtons(tab: PhoneTab, bottom: Float) =
    visible(tab) { _, bounds -> tab != PhoneTab.KEYPAD || bounds.bottom <= bottom }

internal enum class RecentPanel(val verb: String) { CLOSED("Expand"), OPEN("Collapse") }
internal class PhoneForegroundVisit
internal class MountedRecentRow(
    val entryId: String,
    val position: Int,
    val headlineStillVisible: (Float) -> Boolean,
    val panelStillDrawn: (RecentPanel, Float) -> Boolean,
)
internal data class DrawnRecentRow(
    val mount: MountedRecentRow,
    val headlineVisible: Boolean,
    val panel: RecentPanel?,
    val panelDrawn: Boolean,
)
internal class MountedRecentContact(val target: RecentContactTarget, val stillVisible: (Float) -> Boolean)
internal class MountedContactRow(val source: PositionedContact, val stillVisible: (Float) -> Boolean)
internal data class DrawnContactDetail(val visit: Long, val closeVisible: Boolean, val bodyVisible: Boolean)
internal data class PhoneContactOrigin(
    val detail: PhoneContactDetail,
    val row: MountedContactRow,
    val query: String,
    val foreground: PhoneForegroundVisit,
)
internal class MountedContactDraftSource(val source: ContactDraftSource, val stillVisible: (Float) -> Boolean)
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
    val recentRows: Map<Int, DrawnRecentRow> = emptyMap(),
    val visibleButtons: Set<String> = emptySet(),
    val foreground: PhoneForegroundVisit? = null,
    val recentContact: MountedRecentContact? = null,
    val contactRows: Map<ContactRowPosition, MountedContactRow> = emptyMap(),
    val contactDetail: DrawnContactDetail? = null,
    val contactDraftSource: MountedContactDraftSource? = null,
    val contactDraft: DrawnContactDraft? = null,
    val search: DrawnSearchPill<PhoneUiState>? = null,
) {
    val contactDetailVisit: Long? get() = contactDetail?.takeIf { it.closeVisible }?.visit
}

class PhoneScreenFrame internal constructor(internal val state: PhoneUiState, internal val anchors: PhoneScreenAnchors)

internal class PhoneScreenMounts(
    val rowViewportBottom: () -> Float,
    private val canOpenContactDraft: (PhoneUiState, ContactDraftSource) -> Boolean,
) {
    private val placement = MutableStateFlow(PhoneScreenAnchors())
    val drawn: StateFlow<PhoneScreenAnchors> get() = placement
    private var presented: PhoneScreenFrame? = null
    private var contactOrigin: PhoneContactOrigin? = null
    val searchPills = SearchPillFrames<PhoneUiState> { it.searchQuery }

    fun frame(
        state: PhoneUiState?,
        allowsRecentRows: Boolean = false,
        allowsContactRows: Boolean = false,
        visibleButtons: Set<String> = emptySet(),
    ): PhoneScreenFrame? {
        val search = searchPills.capture(state?.takeIf {
            it.showsPhoneSearch && it.activeCall == null && TelecomCallBridge.liveCall.value == null &&
                it.contactDetail == null && it.newContactDraft == null
        })
        return state?.let { current ->
            val placement = drawn.value
            val bottom = rowViewportBottom()
            val source = placement.contactDraftSource?.takeIf { it.stillVisible(bottom) && canOpenContactDraft(current, it.source) }
            val rows = if (allowsRecentRows && placement.foreground != null) placement.recentRows.filterValues {
                it.headlineVisible && it.panel != null && it.mount.headlineStillVisible(bottom) &&
                    (it.panel != RecentPanel.CLOSED || it.panelDrawn && it.mount.panelStillDrawn(RecentPanel.CLOSED, bottom))
            } else emptyMap()
            val contacts = if (allowsContactRows && current.contactDetail == null && placement.foreground != null) {
                placement.contactRows.filterValues { it.stillVisible(bottom) }
            } else emptyMap()
            val anchors = placement.copy(
                recentContact = placement.recentContact?.takeIf { it.stillVisible(bottom) },
                visibleButtons = if (placement.foreground != null && (allowsRecentRows || current.selectedTab == PhoneTab.KEYPAD)) {
                    visibleButtons
                } else emptySet(),
                recentRows = rows, contactRows = contacts, contactDraftSource = source, contactDraft = placement.contactDraft?.visible(), search = search,
            )
            presented?.takeIf { it.state === current && it.anchors == anchors } ?: PhoneScreenFrame(current, anchors)
        }.also { presented = it }
    }

    fun foregroundChanged(visible: Boolean) {
        placement.update { it.copy(foreground = if (visible) it.foreground ?: PhoneForegroundVisit() else null) }
        searchPills.foregroundChanged(visible)
    }

    fun recentRow(mount: MountedRecentRow, row: DrawnRecentRow?) {
        placement.update {
            val previous = it.recentRows[mount.position]
            val rows = when {
                row != null && row.mount === mount -> it.recentRows + (mount.position to row)
                row == null && previous?.mount === mount -> it.recentRows - mount.position
                else -> it.recentRows
            }
            it.copy(recentRows = rows)
        }
    }

    fun recentContact(mounted: MountedRecentContact, visible: Boolean) {
        placement.update { it.copy(recentContact = if (visible) mounted else it.recentContact.takeUnless { previous -> previous === mounted }) }
    }

    fun contactRow(mounted: MountedContactRow, visible: Boolean) {
        val position = mounted.source.position
        placement.update {
            val rows = when {
                visible -> it.contactRows + (position to mounted)
                it.contactRows[position] === mounted -> it.contactRows - position
                else -> it.contactRows
            }
            it.copy(contactRows = rows)
        }
    }

    fun contactDetail(visit: Long, detail: DrawnContactDetail?) {
        placement.update {
            it.copy(contactDetail = detail ?: it.contactDetail.takeUnless { previous -> previous?.visit == visit })
        }
        if (detail == null && contactOrigin?.detail?.visit == visit) contactOrigin = null
    }

    fun openedContact(origin: PhoneContactOrigin) {
        contactOrigin = origin
    }

    fun originOf(detail: PhoneContactDetail): PhoneContactOrigin? =
        contactOrigin?.takeIf { it.detail.visit == detail.visit }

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
    if (state.activeCall != null || state.showBlockedNumbersSheet || detail?.visit != frame.anchors.contactDetail?.visit ||
        state.newContactDraft !== draft?.draft
    ) return null
    if (detail != null) {
        if (state.newContactDraft != null || frame.anchors.contactDetailVisit != detail.visit) return null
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
        frame.anchors.search?.let { search ->
            add(search.fillField(PHONE_SEARCH_LABEL, uiState, ::replaceSearch))
            search.clearButton(uiState, ::replaceSearch)?.let(::add)
        }
        for (tab in PhoneTab.entries) {
            if (tab == PhoneTab.VOICEMAIL && !state.voicemailReady) continue
            add(ScreenControl.Button(tab.label) {
                selectTab(tab)
                uiState.value.selectedTab == tab
            })
        }
        if (canUseRecentRows(state) && RecentsFilter.entries.all { it.label in frame.anchors.visibleButtons }) {
            for (filter in RecentsFilter.entries) {
                if (state.recentsFilter == filter) add(ScreenControl.SelectedOption(filter.label))
                else add(ScreenControl.Button(filter.label) { selectRecentsFilter(filter, state) })
            }
        }
        frame.anchors.recentContact?.takeIf { state.expandedRecentContact(it.target) != null }?.let { mounted ->
            add(ScreenControl.Button(RECENT_CONTACT_LABEL) { openDrawnRecentContact(state, mounted, mounts) })
        }
        frame.anchors.contactDraftSource?.let { mounted ->
            add(ScreenControl.Button(mounted.source.label) { openDrawnContactDraft(state, mounted, mounts) })
        }
        if (state.selectedTab == PhoneTab.CONTACTS) {
            add(ScreenControl.Button(NEW_CONTACT_LABEL) { openNewContactDraft() })
            val foreground = frame.anchors.foreground
            if (foreground != null && frame.anchors.contactRows.isNotEmpty() && canReadContactRows(state)) {
                val order = positionedContacts(state.contacts, state.searchQuery)
                val rows = frame.anchors.contactRows.values.filter { row ->
                    row.source.position.number in screenRowPositions && order.at(row.source.position) == row.source.contact
                }.sortedWith(compareBy({ it.source.position.section }, { it.source.position.number }))
                for (row in rows.take((SCREEN_CONTROL_LIMIT - size).coerceAtLeast(0))) {
                    val position = row.source.position
                    add(ScreenControl.Button("${position.section.action} in position ${position.number}") {
                        openDrawnContactRow(state, row, foreground, mounts)
                    })
                }
            }
        }
        if (state.selectedTab == PhoneTab.KEYPAD) {
            if (state.dialInput.hasRoomForDialDigit) {
                for (key in keypadRows.flatten()) {
                    if (key.digit !in frame.anchors.visibleButtons) continue
                    add(ScreenControl.Button(key.digit) {
                        appendDialChar(key.digit)
                        uiState.value.dialInput == state.dialInput + key.digit
                    })
                }
            }
            if (state.dialInput.isNotEmpty() && DIAL_BACKSPACE_LABEL in frame.anchors.visibleButtons) {
                add(ScreenControl.Button(DIAL_BACKSPACE_LABEL) {
                    backspaceDial()
                    uiState.value.dialInput == state.dialInput.dropLast(1)
                })
            }
        }
        val recentVisit = frame.anchors.foreground
        if (recentVisit != null && frame.anchors.recentRows.isNotEmpty() && canUseRecentRows(state)) {
            val grouped = recentCallGroups(state.recents, state.searchQuery)
            val order = grouped.values.flatten()
            val recentControls = frame.anchors.recentRows.values.mapNotNull { row ->
                val panel = row.panel ?: return@mapNotNull null
                val position = row.mount.position
                if (position !in screenRowPositions
                    || order.getOrNull(position - 1)?.entry?.id != row.mount.entryId
                    || (state.expandedRecentId == row.mount.entryId) != (panel == RecentPanel.OPEN)) return@mapNotNull null
                row to panel
            }.sortedWith(compareBy({ it.second == RecentPanel.CLOSED }, { it.first.mount.position }))
            for ((row, panel) in recentControls.take((SCREEN_CONTROL_LIMIT - size).coerceAtLeast(0))) {
                add(ScreenControl.Button("${panel.verb} recent call in position ${row.mount.position}") {
                    toggleDrawnRecentRow(state, row, panel, recentVisit, mounts)
                })
            }
        }
    }
    return ScreenSurface("phone", layer, controls)
}

private suspend fun PhoneStore.toggleDrawnRecentRow(
    before: PhoneUiState,
    source: DrawnRecentRow,
    original: RecentPanel,
    visit: PhoneForegroundVisit,
    mounts: PhoneScreenMounts,
): Boolean? {
    val mount = source.mount
    val after = toggleExpandedRecent(mount.entryId) {
        val placed = mounts.drawn.value
        val bottom = mounts.rowViewportBottom()
        it === before && canUseRecentRows(it) && placed.foreground === visit &&
            placed.recentRows[mount.position] == source && mount.headlineStillVisible(bottom) &&
            (original != RecentPanel.CLOSED || mount.panelStillDrawn(original, bottom))
    } ?: return false
    val expected = if (original == RecentPanel.OPEN) RecentPanel.CLOSED else RecentPanel.OPEN
    fun confirms(state: PhoneUiState, placement: PhoneScreenAnchors, call: ActiveCallState?): Boolean? {
        val row = placement.recentRows[mount.position]
        val bottom = mounts.rowViewportBottom()
        return when {
            state !== after || call != null || !canUseRecentRows(state) || placement.foreground !== visit || row == null || row.mount !== mount ||
                !row.headlineVisible || !mount.headlineStillVisible(bottom) -> false
            row.panel == expected && row.panelDrawn && mount.panelStillDrawn(expected, bottom) -> true
            else -> null
        }
    }
    val rendered = combine(uiState, mounts.drawn, TelecomCallBridge.liveCall, ::confirms).first { it != null }
    return true.takeIf { rendered == true && confirms(uiState.value, mounts.drawn.value, TelecomCallBridge.liveCall.value) == true }
}

private suspend fun PhoneStore.openDrawnContactDraft(
    before: PhoneUiState,
    mounted: MountedContactDraftSource,
    mounts: PhoneScreenMounts,
): Boolean? {
    val opened = startAddContactFromNumber(mounted.source) {
        it === before && mounts.drawn.value.contactDraftSource === mounted && mounted.stillVisible(mounts.rowViewportBottom())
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
        it.searchQuery == before.searchQuery && mounts.drawn.value.recentContact === mounted &&
            mounted.stillVisible(mounts.rowViewportBottom()) && TelecomCallBridge.liveCall.value == null
    } ?: return false
    return combine(uiState, mounts.drawn, TelecomCallBridge.liveCall) { state, drawn, call ->
        if (state.contactDetail !== opened || state.searchQuery != before.searchQuery ||
            state.expandedRecentContact(mounted.target) == null || state.activeCall != null ||
            state.newContactDraft != null || call != null) false
        else if (drawn.contactDetailVisit == opened.visit) true
        else null
    }.first { it != null }?.takeIf { it }
}

private suspend fun PhoneStore.openDrawnContactRow(
    before: PhoneUiState,
    row: MountedContactRow,
    foreground: PhoneForegroundVisit,
    mounts: PhoneScreenMounts,
): Boolean? {
    val (contact, position) = row.source
    val opened = openListedContactDetail(position, contact) {
        val drawn = mounts.drawn.value
        it === before && drawn.foreground === foreground && drawn.contactRows[position] === row && row.stillVisible(mounts.rowViewportBottom())
    } ?: return false
    val origin = PhoneContactOrigin(opened, row, before.searchQuery, foreground)
    mounts.openedContact(origin)
    fun confirms(state: PhoneUiState, drawn: PhoneScreenAnchors, call: ActiveCallState?): Boolean? {
        val sheet = drawn.contactDetail
        return when {
            state.contactDetail !== opened || call != null || !contactOriginIsCurrent(state, drawn, origin) -> false
            sheet?.visit == opened.visit && sheet.closeVisible && sheet.bodyVisible -> true
            else -> null
        }
    }
    val visible = combine(uiState, mounts.drawn, TelecomCallBridge.liveCall, ::confirms).first { it != null }
    return true.takeIf { visible == true && confirms(uiState.value, mounts.drawn.value, TelecomCallBridge.liveCall.value) == true }
}

private fun PhoneStore.contactOriginIsCurrent(
    state: PhoneUiState,
    drawn: PhoneScreenAnchors,
    origin: PhoneContactOrigin,
): Boolean =
    drawn.foreground === origin.foreground && state.searchQuery == origin.query && canReadContactRows(state) &&
        positionedContacts(state.contacts, state.searchQuery).at(origin.row.source.position) == origin.detail.contact

private suspend fun PhoneStore.closeDrawnContactDetail(
    before: PhoneUiState,
    visit: Long,
    mounts: PhoneScreenMounts,
): Boolean? {
    val origin = before.contactDetail?.let(mounts::originOf)
    fun stayedAtSource(state: PhoneUiState): Boolean =
        state.selectedTab == before.selectedTab && state.searchQuery == before.searchQuery &&
            state.expandedRecentId == before.expandedRecentId && state.activeCall == null && state.newContactDraft == null

    if (mounts.drawn.value.contactDetailVisit != visit || TelecomCallBridge.liveCall.value != null ||
        !closeContactDetail(visit) { stayedAtSource(it) }) return false
    fun confirms(state: PhoneUiState, drawn: PhoneScreenAnchors, call: ActiveCallState?): Boolean? {
        if (!stayedAtSource(state) || state.contactDetail != null || call != null) return false
        if (origin != null && !contactOriginIsCurrent(state, drawn, origin)) return false
        if (drawn.contactDetail != null) return null
        return true.takeIf { origin == null ||
            drawn.contactRows[origin.row.source.position] === origin.row && origin.row.stillVisible(mounts.rowViewportBottom()) }
    }
    val returned = combine(uiState, mounts.drawn, TelecomCallBridge.liveCall, ::confirms).first { it != null }
    return true.takeIf { returned == true && confirms(uiState.value, mounts.drawn.value, TelecomCallBridge.liveCall.value) == true }
}
