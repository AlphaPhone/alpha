package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal const val FILES_SEARCH_LABEL = "Search files"
internal const val FILES_OPEN_SAF_LABEL = "Pick document"
internal const val FILES_SCAN_DOCUMENT_LABEL = "Scan document"
internal const val FILES_OPEN_DOCUMENT_LABEL = "Open a file"
internal const val FILES_UP_FOLDER_LABEL = "Parent folder"
internal const val FILES_BROWSE_STORAGE_LABEL = "Browse storage"
internal const val FILES_NEW_FOLDER_LABEL = "New folder"
internal const val FILES_CLOSE_PREVIEW_LABEL = "Close preview"
internal const val FILES_PREV_PAGE_LABEL = "Previous page"
internal const val FILES_NEXT_PAGE_LABEL = "Next page"
internal const val FILES_CLOSE_INFO_LABEL = "Close"
internal const val FILES_PREVIEW_LABEL = "Preview"
internal const val FILES_SHARE_LABEL = "Share"
internal const val FILES_RENAME_LABEL = "Rename"
internal const val FILES_DELETE_LABEL = "Delete"
internal const val FILES_TOOLS_LABEL = "Files tools"
internal const val FILES_OPTIONS_LABEL = "Files options"
internal const val FILES_SELECT_LABEL = "Select"
internal const val FILES_SELECT_ALL_LABEL = "Select all"
internal const val FILES_CANCEL_SELECTION_LABEL = "Cancel selection"
internal const val FILES_SELECTION_BAR = "files-selection-bar"
internal const val FILES_SELECTION_STATUS = "files-selection-status"
internal const val FILES_FILTER_LABEL = "Filter files"
internal const val FILES_CLEAR_FILTER_LABEL = "Clear filter"
internal const val FILES_CLOSE_FILTER_LABEL = "Close filter"
internal const val FILES_PREVIEW_MENU_LABEL = "File actions"
internal const val FILES_DETAILS_LABEL = "Details"
internal const val FILES_ALL_LABEL = "All files"
internal const val FILES_INTERNAL_LABEL = "Internal storage"
internal const val FILES_REFRESH_LABEL = "Refresh"
internal const val FILES_GRID_LABEL = "Grid view"
internal const val FILES_LIST_LABEL = "List view"
internal const val FILES_FOLDER_NAME_LABEL = "Folder name"
internal const val FILES_NAME_LABEL = "Name"
internal const val FILES_CANCEL_LABEL = "Cancel"

internal fun breadcrumbLabel(index: Int): String =
    if (index == 0) FILES_INTERNAL_LABEL else "Open breadcrumb in position ${index + 1}"

internal val FileEntry.isListedText: Boolean
    get() = !isDirectory && kind == FileKind.TEXT && mimeType == "text/plain" &&
        name.endsWith(".txt", ignoreCase = true) && path?.substringAfterLast('/') == name &&
        sizeBytes in 1L..AndroidFilesRepository.MAX_TEXT_PREVIEW_BYTES.toLong() &&
        uriString == null && !isMediaStore && trashOrigin == null && trashRevision == null

internal enum class FilesRow(private val prefix: String) {
    FOLDER("Open folder in position "),
    PDF("Open PDF in position "),
    IMAGE("Open image in position "),
    TEXT("Open text in position "),
    ITEM("Toggle item in position ");

    fun label(index: Int): String? = if (index + 1 in screenRowPositions) prefix + (index + 1) else null

    companion object {
        fun position(label: String): Int? {
            val row = entries.firstOrNull { label.startsWith(it.prefix) } ?: return null
            return label.substring(row.prefix.length).toIntOrNull()?.takeIf { it in screenRowPositions }
        }

        fun forEntry(entry: FileEntry): FilesRow? {
            if (entry.path == null || entry.uriString != null ||
                entry.isMediaStore || entry.trashOrigin != null || entry.trashRevision != null
            ) return null
            return when {
                entry.isDirectory -> FOLDER
                entry.previewIdentity == null -> null
                entry.kind == FileKind.PDF -> PDF
                entry.kind == FileKind.IMAGE -> IMAGE
                entry.isListedText -> TEXT
                else -> null
            }
        }
    }
}

internal class FilesControlGroup {
    companion object {
        val MAIN = FilesControlGroup()
        val LIBRARY_MENU = FilesControlGroup()
        val SELECTION = FilesControlGroup()
        val PREVIEW_MENU = FilesControlGroup()
        val INFO = FilesControlGroup()
        val OWNER = FilesControlGroup()
    }
}

internal val FilesUiState.controlGroup: FilesControlGroup
    get() = when {
        nameDraft != null -> nameDraft.group
        hasOwnerDialog -> FilesControlGroup.OWNER
        selectedInfoEntry != null -> FilesControlGroup.INFO
        menu == FilesMenu.PREVIEW -> FilesControlGroup.PREVIEW_MENU
        menu == FilesMenu.LIBRARY -> FilesControlGroup.LIBRARY_MENU
        selection != null -> FilesControlGroup.SELECTION
        else -> FilesControlGroup.MAIN
    }

internal class FilesVisit

class FilesScreenFrame internal constructor(
    internal val state: FilesUiState,
    internal val visible: Set<String>,
    internal val previewReady: Boolean = false,
    internal val visit: FilesVisit = FilesVisit(),
)

internal suspend fun FilesStore.confirmFilesFrame(
    original: FilesVisit,
    visit: StateFlow<FilesVisit?>,
    expected: FilesUiState,
    mounted: StateFlow<FilesScreenFrame?>,
    current: () -> FilesScreenFrame?,
    matches: (FilesScreenFrame) -> Boolean,
): Boolean? {
    fun confirmed(active: FilesVisit?, live: FilesUiState, frame: FilesScreenFrame?): Boolean? {
        if (active !== original || live !== expected) return false
        return true.takeIf {
            frame != null && frame.visit === original && frame.state === expected &&
                frame.visible.isNotEmpty() && matches(frame)
        }
    }
    val drawn = combine(visit, uiState, mounted, ::confirmed).first { it != null }
    return true.takeIf { drawn == true && confirmed(visit.value, uiState.value, current()) == true }
}

internal class FilesScreenHandlers(
    val selectSection: (FilesSection) -> Unit,
    val openDirectory: (String) -> Unit,
    val openFolder: (FileEntry) -> Unit,
    val browseStorage: (FilesUiState) -> Boolean,
    val navigateBack: () -> Unit,
    val refresh: () -> Unit,
    val readPreviewSource: suspend (FilesScreenFrame, String) -> FileEntry?,
    val readListedText: suspend (FilesScreenFrame, FileEntry) -> TextPreviewLoaded?,
    val openPreview: (FileEntry) -> Unit,
    val closePreview: () -> Unit,
    val stepPage: (Int) -> Boolean,
    val scanDocument: () -> Boolean,
    val openDocument: () -> Boolean,
    val reviewDelete: suspend (FileEntry) -> Unit,
    val newFolder: () -> Unit,
)

// spec/app/files/index.md, "The owner selects items of the place showing, all of them, or none, and a changed selection closes the sheets, telling the owner a share sheet sent nothing, and voids the delete confirmation"
private fun FilesUiState.volumeRootListing(): Boolean =
    currentDirectoryPath == rootPath && rootPath.startsWith('/') && rootPath.length > 1 &&
        rootPath == FilesOrganizer.normalizePath(rootPath) && entries.all { row ->
            row.name.isNotEmpty() && '/' !in row.name && row.name != "." && row.name != ".." &&
                row.path == "$rootPath/${row.name}"
        }

private fun FilesUiState.selectionListing(): Boolean =
    hasAllFilesAccess && !isOpenDocumentMode && !isHomeScreen && section == FilesSection.BROWSE &&
        listing == FilesListing.READY && !showsFilter && kindFilter == null && previewState == null && entries.isNotEmpty() &&
        (FilesOrganizer.parentPath(rootPath, currentDirectoryPath) != null || volumeRootListing()) &&
        currentDirectoryPath.split('/').none { it == "." || it == ".." }

private fun FilesUiState.isLocalChild(entry: FileEntry): Boolean =
    entry.uriString == null && !entry.isMediaStore && entry.trashOrigin == null && entry.trashRevision == null &&
        entry.name.isNotEmpty() && '/' !in entry.name && entry.name != "." && entry.name != ".." &&
        entry.path == "$currentDirectoryPath/${entry.name}"

internal fun FilesUiState.singleListedSelection(): FileEntry? {
    val entry = selection?.singleOrNull() ?: return null
    return entry.takeIf { menu == null && selectionListing() && isLocalChild(entry) && entries.any { it === entry } }
}

internal fun FilesUiState.rowLabel(entry: FileEntry, index: Int): String? {
    if (selection == null) return FilesRow.forEntry(entry)?.label(index)
    if (currentDirectoryPath == rootPath || !canChooseFiles || menu != null || !selectionListing() || !isLocalChild(entry)) return null
    return FilesRow.ITEM.label(index)
}

private fun FilesScreenFrame.visibleRows(): List<Pair<String, FileEntry>> {
    val positions = visible.mapNotNull { FilesRow.position(it) }.toSortedSet()
    if (positions.isEmpty()) return emptyList()
    val entries = state.selectionEntries
    return positions.mapNotNull { position ->
        val entry = entries.getOrNull(position - 1) ?: return@mapNotNull null
        val label = state.rowLabel(entry, position - 1) ?: return@mapNotNull null
        if (label in visible) label to entry else null
    }
}

private fun FilesUiState.sameSelectionListing(before: FilesUiState) =
    selectionListing() && menu == null && currentDirectoryPath == before.currentDirectoryPath &&
        rootPath == before.rootPath && entries === before.entries && sortField == before.sortField &&
        sortDirection == before.sortDirection && layoutMode == before.layoutMode

internal fun FilesStore.filesScreenSurface(
    frame: FilesScreenFrame,
    handlers: FilesScreenHandlers,
    confirm: suspend ((FilesScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (!state.hasAllFilesAccess || state.isOpenDocumentMode || state.resolvingDocument ||
        state.deleteTarget != null || state.selectionOperation != null || state.reviewingErase) return null
    if (state.isLoading && state.previewState == null && state.selectedInfoEntry == null) return null

    val controls = mutableListOf<ScreenControl>()
    val preview = state.previewState
    val info = state.selectedInfoEntry
    val draft = state.nameDraft
    val selected = state.singleListedSelection()
    if (state.selection != null && (state.menu != null || (info != null && info !== selected) ||
        (draft != null && (draft !is RenameDraft || draft.entry !== selected)))
    ) return null
    fun button(label: String, action: suspend () -> Boolean?) {
        if (label in frame.visible) controls.add(ScreenControl.Button(label, action))
    }
    fun change(label: String, action: () -> Unit, matches: (FilesScreenFrame) -> Boolean) =
        button(label) {
            action()
            confirm(matches)
        }
    fun menu(label: String, target: FilesMenu) =
        change(label, { setMenu(target) }) { it.state.menu == target && it.visible.isNotEmpty() }
    // spec/app/files/preview.md, "Story: Look at a file"
    suspend fun verifiedPreviewChange(entry: FileEntry, action: () -> Unit, matches: (FilesScreenFrame) -> Boolean): Boolean? {
        val path = entry.path ?: return false
        if (handlers.readPreviewSource(frame, path) != entry) return false
        action()
        var drawn: FilesScreenFrame? = null
        val loaded = confirm { rendered ->
            drawn = rendered
            rendered.previewReady && rendered.state.previewState?.entry === entry && matches(rendered)
        }
        return if (loaded != true) loaded else true.takeIf { drawn?.let { handlers.readPreviewSource(it, path) } == entry }
    }
    fun previewRow(label: String, entry: FileEntry) = button(label) {
        if (uiState.value !== state) return@button false
        fun previewDrawn(rendered: FilesScreenFrame) =
            rendered.state.controlGroup === FilesControlGroup.MAIN && rendered.state.entries === state.entries &&
                FILES_CLOSE_PREVIEW_LABEL in rendered.visible
        if (entry.kind == FileKind.TEXT) {
            val content = handlers.readListedText(frame, entry) ?: return@button false
            if (content.truncated || uiState.value !== state) return@button false
            val card = QuickPreviewState.Text(entry, content.text, truncated = false, fromListing = true)
            var result: Boolean? = null
            try {
                result = verifiedPreviewChange(entry, { setPreviewState(card) }) {
                    it.state.previewState === card && previewDrawn(it)
                }
                return@button result
            } finally {
                if (result != true && uiState.value.previewState === card) closePreview()
            }
        }
        verifiedPreviewChange(entry, { handlers.openPreview(entry) }) { rendered ->
            val page = rendered.state.previewState
            previewDrawn(rendered) &&
                when (page) {
                    is QuickPreviewState.Pdf -> entry.kind == FileKind.PDF && page.pageIndex == 0 && page.pageCount > 0
                    is QuickPreviewState.Image -> entry.kind == FileKind.IMAGE && page.width > 0 && page.height > 0
                    else -> false
                }
        }
    }
    // spec/app/files/index.md, "The owner sees a listed item's details: what it is, how big it is, when it last changed and where it is; they close when the owner closes them or moves, or when the item is no longer listed"
    suspend fun changeSelectedItem(action: () -> Unit, matches: (FilesScreenFrame) -> Boolean): Boolean? {
        if (uiState.value !== state) return false
        action()
        val expected = uiState.value
        return confirm {
            it.visit === frame.visit && it.state === expected && expected.sameSelectionListing(state) &&
                expected.selection === state.selection && matches(it)
        }
    }
    // spec/app/files/index.md, "Story: Change my files"
    suspend fun changeName(action: () -> Unit, matches: (FilesScreenFrame) -> Boolean): Boolean? {
        if (selected != null) return changeSelectedItem(action, matches)
        if (preview?.entry?.previewIdentity == null) {
            action()
            return confirm(matches)
        }
        if (!frame.previewReady) return false
        return verifiedPreviewChange(preview.entry, action) { it.state.previewState === preview && matches(it) }
    }
    fun listingMatches(candidate: FilesUiState, section: FilesSection, path: String): Boolean =
        candidate.section == section && candidate.currentDirectoryPath == path &&
            !candidate.atHome && candidate.menu == null && !candidate.isLoading && candidate.previewState == null &&
            candidate.selectedInfoEntry == null

    fun ownerOptions(entry: FileEntry) {
        if (!entry.canWrite) return
        if (preview !is QuickPreviewState.Text) button(FILES_RENAME_LABEL) {
            changeName({ openRenameDialog(entry) }) {
                val opened = it.state.nameDraft
                opened is RenameDraft && opened.entry === entry && FILES_RENAME_LABEL in it.visible &&
                    (selected == null || (opened.listing?.matches(it.state) == true && FILES_NAME_LABEL in it.visible))
            }
        }
        if (selected == null) button(FILES_DELETE_LABEL) {
            handlers.reviewDelete(entry)
            if (uiState.value.deleteTarget !== entry) false
            else confirm { it.state.deleteTarget === entry && FILES_DELETE_LABEL in it.visible }
        }
    }

    fun selectionChange(label: String, select: () -> Boolean, marked: () -> Set<FileEntry>?) {
        button(label) {
            if (uiState.value !== state || !select()) return@button false
            val expected = uiState.value
            val selection = marked()
            val target = if (selection == null) FILES_OPTIONS_LABEL else FILES_CANCEL_SELECTION_LABEL
            confirm { drawn ->
                drawn.visit === frame.visit && drawn.state === expected && expected.sameSelectionListing(state) &&
                    !expected.hasOwnerDialog && expected.selectedInfoEntry == null && expected.selection == selection &&
                    target in drawn.visible && (FilesRow.position(label) == null || label in drawn.visible)
            }
        }
    }

    val layer = when {
        state.controlGroup === FilesControlGroup.SELECTION -> {
            if (!state.selectionListing() || FILES_CANCEL_SELECTION_LABEL !in frame.visible) return null
            selectionChange(FILES_CANCEL_SELECTION_LABEL, ::cancelSelection) { null }
            if (state.currentDirectoryPath != state.rootPath && state.canSelectAll) {
                selectionChange(FILES_SELECT_ALL_LABEL, ::selectAll) { state.entries.toSet() }
            }
            if (selected != null) button(FILES_DETAILS_LABEL) {
                changeSelectedItem({ openInfo(selected) }) {
                    it.state.selectedInfoEntry === selected && it.state.controlGroup === FilesControlGroup.INFO &&
                        it.visible.isNotEmpty()
                }
            }
            val marked = requireNotNull(state.selection)
            if (state.currentDirectoryPath != state.rootPath) {
                for ((label, entry) in frame.visibleRows()) {
                    if (controls.size >= SCREEN_CONTROL_LIMIT) break
                    selectionChange(label, { toggleSelection(entry) }) {
                        if (entry in marked) marked - entry else marked + entry
                    }
                }
            }
            "files-selection"
        }
        draft != null -> {
            if (info != null || state.menu != null || draft.title !in frame.visible) return null
            val dialog = when (draft) {
                is NewFolderDraft -> {
                    if (preview != null || state.section != FilesSection.BROWSE || state.atHome) return null
                    "files-folder-draft"
                }
                is RenameDraft -> {
                    if (draft.listing?.matches(state) != true || (preview != null && !frame.previewReady)) return null
                    "files-rename-draft"
                }
            }
            if (draft.fieldLabel in frame.visible) {
                controls.add(ScreenControl.Field(draft.fieldLabel) { value ->
                    if (value.length > 255 || (value.isNotEmpty() && FilesOrganizer.validateFileName(value) != null)) {
                        false
                    } else {
                        changeName({ updateDraftName(value) }) {
                            val shown = it.state.nameDraft
                            shown?.name == value && shown.fieldLabel == draft.fieldLabel && draft.fieldLabel in it.visible &&
                                it.state.currentDirectoryPath == state.currentDirectoryPath &&
                                (draft !is RenameDraft || (shown is RenameDraft && shown.entry === draft.entry && shown.listing === draft.listing))
                        }
                    }
                })
            }
            button(FILES_CANCEL_LABEL) {
                changeName({ dismissNameDraft(draft) }) {
                    !it.state.hasOwnerDialog && when (draft) {
                        is NewFolderDraft -> listingMatches(it.state, FilesSection.BROWSE, state.currentDirectoryPath)
                        is RenameDraft -> draft.listing?.matches(it.state) == true && it.state.selectedInfoEntry == null &&
                            it.state.menu == null && (preview == null || FILES_CLOSE_PREVIEW_LABEL in it.visible) &&
                            (selected == null || FILES_CANCEL_SELECTION_LABEL in it.visible)
                    }
                }
            }
            dialog
        }
        info != null && selected != null -> {
            button(FILES_CLOSE_INFO_LABEL) {
                changeSelectedItem(::closeInfo) {
                    it.state.controlGroup === FilesControlGroup.SELECTION && FILES_CANCEL_SELECTION_LABEL in it.visible
                }
            }
            if (FilesOrganizer.supportsBuiltInPreview(selected) && FilesRow.forEntry(selected) != null) {
                previewRow(FILES_PREVIEW_LABEL, selected)
            }
            ownerOptions(selected)
            "files-info"
        }
        info != null -> {
            change(FILES_CLOSE_INFO_LABEL, ::closeInfo) {
                val next = it.state
                next.selectedInfoEntry == null && next.previewState === preview &&
                    next.menu == null && it.visible.isNotEmpty()
            }
            if (info.kind == FileKind.TEXT) {
                if (preview == null && state.section == FilesSection.BROWSE && !state.atHome &&
                    state.listing == FilesListing.READY && FilesRow.forEntry(info) == FilesRow.TEXT &&
                    state.entries.any { it === info } &&
                    FilesOrganizer.parentPath(state.rootPath, requireNotNull(info.path)) == state.currentDirectoryPath
                ) previewRow(FILES_PREVIEW_LABEL, info)
            } else if (preview?.entry?.id != info.id && FilesOrganizer.supportsBuiltInPreview(info)) {
                change(FILES_PREVIEW_LABEL, { handlers.openPreview(info) }) {
                    it.previewReady && it.state.previewState?.entry?.id == info.id &&
                        it.state.selectedInfoEntry == null && FILES_CLOSE_PREVIEW_LABEL in it.visible
                }
            }
            ownerOptions(info)
            "files-info"
        }
        state.menu == FilesMenu.PREVIEW && preview != null -> {
            change(FILES_DETAILS_LABEL, { openInfo(preview.entry) }) {
                it.state.selectedInfoEntry?.id == preview.entry.id && it.state.previewState === preview &&
                    it.state.menu == null && it.visible.isNotEmpty()
            }
            ownerOptions(preview.entry)
            "files-preview-actions"
        }
        preview != null -> {
            change(FILES_CLOSE_PREVIEW_LABEL, handlers.closePreview) {
                it.state.previewState == null && it.state.selectedInfoEntry == null && it.visible.isNotEmpty() &&
                    (preview !is QuickPreviewState.Text || !preview.fromListing ||
                        (it.visit === frame.visit && it.state.entries === state.entries &&
                            it.state.rootPath == state.rootPath && listingMatches(it.state, FilesSection.BROWSE, state.currentDirectoryPath)))
            }
            menu(FILES_PREVIEW_MENU_LABEL, FilesMenu.PREVIEW)
            if (preview is QuickPreviewState.Pdf && frame.previewReady) {
                listOf(FILES_PREV_PAGE_LABEL to -1, FILES_NEXT_PAGE_LABEL to 1).forEach { (label, step) ->
                    val page = preview.pageIndex + step
                    if (page in 0 until preview.pageCount) {
                        button(label) {
                            if (!handlers.stepPage(step)) {
                                false
                            } else {
                                confirm {
                                    val rendered = it.state.previewState as? QuickPreviewState.Pdf
                                    it.previewReady && rendered?.entry?.id == preview.entry.id &&
                                        rendered.pageIndex == page && it.state.selectedInfoEntry == null &&
                                        it.state.menu == null && FILES_CLOSE_PREVIEW_LABEL in it.visible
                                }
                            }
                        }
                    }
                }
            }
            "files-preview"
        }
        state.menu == FilesMenu.LIBRARY -> {
            if (state.canStartSelection && state.selectionListing()) {
                selectionChange(FILES_SELECT_LABEL, ::beginSelection) { emptySet() }
            }
            if (state.canBrowseStorage) {
                button(FILES_BROWSE_STORAGE_LABEL) {
                    if (!handlers.browseStorage(state)) false else confirm {
                        it.state.atHome && it.state.menu == null && it.state.listing == FilesListing.READY &&
                            it.state.storageSummary === state.storageSummary && FILES_ALL_LABEL in it.visible
                    }
                }
            }
            change(FILES_FILTER_LABEL, ::openFilter) {
                it.state.menu == null && FILES_SEARCH_LABEL in it.visible && it.state.showsFilter
            }
            if (state.atHome || state.section == FilesSection.BROWSE) {
                change(FILES_NEW_FOLDER_LABEL, handlers.newFolder) {
                    it.state.newFolderDraft?.name == "" && FILES_NEW_FOLDER_LABEL in it.visible &&
                        it.state.currentDirectoryPath == (if (state.atHome) state.rootPath else state.currentDirectoryPath)
                }
            }
            if (state.atHome) {
                button(FILES_SCAN_DOCUMENT_LABEL) {
                    setMenu(null)
                    handlers.scanDocument()
                }
                button(FILES_OPEN_DOCUMENT_LABEL) {
                    setMenu(null)
                    handlers.openDocument()
                }
            } else {
                val target = if (state.layoutMode == FilesLayoutMode.LIST) FilesLayoutMode.GRID else FilesLayoutMode.LIST
                change(if (target == FilesLayoutMode.GRID) FILES_GRID_LABEL else FILES_LIST_LABEL, ::toggleLayoutMode) {
                    it.state.menu == null && it.state.layoutMode == target &&
                        listingMatches(it.state, state.section, state.currentDirectoryPath)
                }
                for (sort in FileSortField.entries) {
                    val direction = when {
                        state.sortField == sort -> state.sortDirection.flipped()
                        sort == FileSortField.NAME -> SortDirection.ASC
                        else -> SortDirection.DESC
                    }
                    change(sort.label, { selectSort(sort) }) {
                        it.state.menu == null && it.state.sortField == sort && it.state.sortDirection == direction &&
                            listingMatches(it.state, state.section, state.currentDirectoryPath)
                    }
                }
            }
            "files-tools"
        }
        else -> {
            if (state.showsFilter) {
                if (FILES_SEARCH_LABEL in frame.visible) {
                    controls.add(ScreenControl.Field(FILES_SEARCH_LABEL) { value ->
                        updateSearch(value)
                        confirm {
                            it.state.showsFilter && it.state.searchQuery == value &&
                                it.state.section == state.section && it.state.currentDirectoryPath == state.currentDirectoryPath &&
                                FILES_SEARCH_LABEL in it.visible
                        }
                    })
                }
                if (state.searchQuery.isNotEmpty()) {
                    change(FILES_CLEAR_FILTER_LABEL, { updateSearch("") }) {
                        it.state.showsFilter && it.state.searchQuery.isEmpty() && FILES_SEARCH_LABEL in it.visible
                    }
                }
                change(FILES_CLOSE_FILTER_LABEL, ::closeFilter) {
                    !it.state.showsFilter && it.state.searchQuery.isEmpty() && it.visible.isNotEmpty()
                }
            } else if (state.atHome) {
                change(FILES_SEARCH_LABEL, ::openFilter) {
                    it.state.showsFilter && FILES_SEARCH_LABEL in it.visible
                }
            }
            if (state.atHome) {
                menu(FILES_TOOLS_LABEL, FilesMenu.LIBRARY)
                change(FILES_ALL_LABEL, { handlers.openDirectory(state.rootPath) }) { listingMatches(it.state, FilesSection.BROWSE, state.rootPath) }
                for (section in FilesSection.entries) {
                    change(section.label, { handlers.selectSection(section) }) {
                        listingMatches(it.state, section, state.currentDirectoryPath)
                    }
                }
            } else {
                menu(FILES_OPTIONS_LABEL, FilesMenu.LIBRARY)
                val parent = FilesOrganizer.parentPath(state.rootPath, state.currentDirectoryPath)
                    .takeIf { state.canNavigateUp }
                change(FILES_UP_FOLDER_LABEL, handlers.navigateBack) {
                    if (parent == null) {
                        it.state.atHome && it.visible.isNotEmpty()
                    } else {
                        listingMatches(it.state, FilesSection.BROWSE, parent)
                    }
                }
                change(FILES_REFRESH_LABEL, handlers.refresh) {
                    listingMatches(it.state, state.section, state.currentDirectoryPath)
                }
                if (state.section == FilesSection.BROWSE) {
                    val trail = state.breadcrumbs
                    for (index in 0 until trail.lastIndex) {
                        if (controls.size >= SCREEN_CONTROL_LIMIT) break
                        val ancestor = trail[index]
                        if (ancestor.label == "." || ancestor.label == "..") break
                        change(breadcrumbLabel(index), { handlers.openDirectory(ancestor.path) }) {
                            listingMatches(it.state, FilesSection.BROWSE, ancestor.path) &&
                                it.state.listing == FilesListing.READY && !it.state.showsFilter
                        }
                    }
                    for ((label, entry) in frame.visibleRows()) {
                        if (controls.size >= SCREEN_CONTROL_LIMIT) break
                        val path = entry.path ?: continue
                        if (FilesOrganizer.parentPath(state.rootPath, path) != state.currentDirectoryPath ||
                            FilesOrganizer.normalizePath(path) != path || path.substringAfterLast('/') in setOf(".", "..")
                        ) continue
                        if (entry.isDirectory) {
                            change(label, { handlers.openFolder(entry) }) {
                                listingMatches(it.state, FilesSection.BROWSE, path) && !it.state.showsFilter
                            }
                        } else if (state.listing == FilesListing.READY) {
                            previewRow(label, entry)
                        }
                    }
                }
            }
            when {
                state.showsFilter -> "files-filter"
                state.atHome -> "files-home"
                else -> "files-library"
            }
        }
    }
    return if (controls.isEmpty()) null else ScreenSurface(view = "files", layer = layer, controls = controls)
}
