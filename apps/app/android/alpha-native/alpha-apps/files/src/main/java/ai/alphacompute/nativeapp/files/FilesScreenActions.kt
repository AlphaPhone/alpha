package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val FILES_SEARCH_LABEL = "Search files"
internal const val FILES_SCAN_DOCUMENT_LABEL = "Scan document"
internal const val FILES_OPEN_SAF_LABEL = "Pick document"
internal const val FILES_UP_FOLDER_LABEL = "Parent folder"
internal const val FILES_NEW_FOLDER_LABEL = "New folder"
internal const val FILES_CLOSE_PREVIEW_LABEL = "Close preview"
internal const val FILES_OPEN_EXTERNAL_LABEL = "Open with"
internal const val FILES_PREV_PAGE_LABEL = "Previous page"
internal const val FILES_NEXT_PAGE_LABEL = "Next page"
internal const val FILES_CLOSE_INFO_LABEL = "Close info"
internal const val FILES_PREVIEW_LABEL = "Preview"
internal const val FILES_SHARE_LABEL = "Share"
internal const val FILES_RENAME_LABEL = "Rename"
internal const val FILES_DELETE_LABEL = "Delete"

internal fun FilesStore.filesScreenSurface(
    state: FilesUiState,
    onScanDocument: () -> Boolean = { false },
    onOpenSafPicker: () -> Boolean,
    onOpenExternal: (FileEntry) -> Boolean,
    onShare: (FileEntry) -> Boolean,
    onPreview: (FileEntry) -> Boolean,
    onPdfPageStep: (Int) -> Boolean,
    onSelectSection: (FilesSection) -> Boolean,
    onNavigateUp: () -> Boolean,
): ScreenSurface? {
    val preview = state.previewState
    if (preview != null) {
        val controls = buildList {
            add(ScreenControl.Button(FILES_CLOSE_PREVIEW_LABEL) {
                closePreview()
                uiState.value.previewState == null
            })
            add(ScreenControl.Button(FILES_OPEN_EXTERNAL_LABEL) { onOpenExternal(preview.entry) })
            if (preview is QuickPreviewState.Pdf) {
                if (preview.pageIndex > 0) {
                    add(ScreenControl.Button(FILES_PREV_PAGE_LABEL) { onPdfPageStep(-1) })
                }
                if (preview.pageIndex < preview.pageCount - 1) {
                    add(ScreenControl.Button(FILES_NEXT_PAGE_LABEL) { onPdfPageStep(1) })
                }
            }
        }
        return ScreenSurface(view = "files", layer = "files-preview", controls = controls)
    }

    val info = state.selectedInfoEntry
    if (info != null) {
        val controls = buildList {
            add(ScreenControl.Button(FILES_CLOSE_INFO_LABEL) {
                closeInfo()
                uiState.value.selectedInfoEntry == null
            })
            if (FilesOrganizer.supportsBuiltInPreview(info)) {
                add(ScreenControl.Button(FILES_PREVIEW_LABEL) { onPreview(info) })
            }
            if (!info.isDirectory) {
                add(ScreenControl.Button(FILES_OPEN_EXTERNAL_LABEL) { onOpenExternal(info) })
                add(ScreenControl.Button(FILES_SHARE_LABEL) { onShare(info) })
            }
            if (info.canWrite) {
                add(ScreenControl.Button(FILES_RENAME_LABEL) {
                    openRenameDialog(info)
                    uiState.value.renameTarget?.id == info.id
                })
                add(ScreenControl.Button(FILES_DELETE_LABEL) {
                    openDeleteDialog(info)
                    uiState.value.deleteTarget?.id == info.id
                })
            }
        }
        return ScreenSurface(view = "files", layer = "files-info", controls = controls)
    }

    if (state.needsPermissionGate) {
        val choices = state.mediaSections.map { section ->
            ScreenControl.Button(section.label) { onSelectSection(section) }
        } + ScreenControl.Button(FILES_OPEN_SAF_LABEL) { onOpenSafPicker() }
        return ScreenSurface(view = "files", layer = "files-access", controls = choices)
    }
    val controls = buildList {
        add(ScreenControl.Field(FILES_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        })
        for (section in if (state.hasAllFilesAccess) FilesSection.entries else state.mediaSections) {
            add(ScreenControl.Button(section.label) { onSelectSection(section) })
        }
        for (sort in FileSortField.entries) {
            add(ScreenControl.Button("Sort by ${sort.label}") {
                selectSort(sort)
                true
            })
        }
        add(ScreenControl.Button(FILES_SCAN_DOCUMENT_LABEL) { onScanDocument() })
        add(ScreenControl.Button(FILES_OPEN_SAF_LABEL) { onOpenSafPicker() })
        if (state.canNavigateUp) {
            add(ScreenControl.Button(FILES_UP_FOLDER_LABEL) { onNavigateUp() })
        }
        if (state.section == FilesSection.BROWSE && state.hasAllFilesAccess) {
            add(ScreenControl.Button(FILES_NEW_FOLDER_LABEL) {
                setNewFolderDialogOpen(true)
                uiState.value.isNewFolderDialogOpen
            })
        }
    }
    return ScreenSurface(
        view = "files",
        layer = "files-${state.section.wireId}",
        controls = controls.take(16),
    )
}
