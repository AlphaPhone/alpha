package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val PHOTOS_SEARCH_LABEL = "Search photos and albums"
internal const val PHOTOS_CLOSE_VIEWER_LABEL = "Close photo"
internal const val PHOTOS_PREVIOUS_LABEL = "Previous photo"
internal const val PHOTOS_NEXT_LABEL = "Next photo"
internal const val PHOTOS_SHARE_LABEL = "Share"
internal const val PHOTOS_ASK_ALPHA_LABEL = "Ask Alpha about photo"
internal const val PHOTOS_INFO_LABEL = "Photo info"
internal const val PHOTOS_CLOSE_INFO_LABEL = "Close info"
internal const val PHOTOS_DELETE_LABEL = "Delete"
internal const val PHOTOS_BACK_ALBUM_LABEL = "Back to albums"
internal const val PHOTOS_OPEN_CAMERA_LABEL = "Open camera"
internal const val PHOTOS_GRANT_ACCESS_LABEL = "Grant photos access"

internal fun PhotosStore.photosScreenSurface(
    state: PhotosUiState,
    onShare: (PhotoItem) -> Boolean,
    onAskAlpha: (PhotoItem) -> Boolean,
    onRequestDelete: (PhotoItem) -> Boolean,
    onOpenCamera: () -> Boolean,
    onRequestPermission: () -> Boolean,
): ScreenSurface? {
    if (state.permissionState == PhotosPermissionState.DENIED && state.externalViewItem == null) {
        return ScreenSurface(
            view = "photos",
            layer = "photos-permission",
            controls = listOf(
                ScreenControl.Button(PHOTOS_GRANT_ACCESS_LABEL) { onRequestPermission() },
            ),
        )
    }

    val viewerItem = state.activeViewerItem
    if (viewerItem != null) {
        if (state.isInfoSheetOpen) {
            return ScreenSurface(
                view = "photos",
                layer = "photos-info",
                controls = listOf(
                    ScreenControl.Button(PHOTOS_CLOSE_INFO_LABEL) {
                        setInfoSheetOpen(false)
                        !uiState.value.isInfoSheetOpen
                    },
                ),
            )
        }
        val list = state.visibleItems
        val idx = list.indexOfFirst { it.uriString == viewerItem.uriString }
        val controls = buildList {
            add(ScreenControl.Button(PHOTOS_CLOSE_VIEWER_LABEL) {
                closeViewer()
                uiState.value.activeViewerUri == null
            })
            if (idx > 0) {
                add(ScreenControl.Button(PHOTOS_PREVIOUS_LABEL) {
                    stepViewer(-1) != null
                })
            }
            if (idx >= 0 && idx < list.lastIndex) {
                add(ScreenControl.Button(PHOTOS_NEXT_LABEL) {
                    stepViewer(1) != null
                })
            }
            add(ScreenControl.Button(PHOTOS_SHARE_LABEL) { onShare(viewerItem) })
            if (viewerItem.kind == MediaKind.IMAGE) {
                add(ScreenControl.Button(PHOTOS_ASK_ALPHA_LABEL) { onAskAlpha(viewerItem) })
            }
            add(ScreenControl.Button(PHOTOS_INFO_LABEL) {
                setInfoSheetOpen(true)
                uiState.value.isInfoSheetOpen
            })
            add(ScreenControl.Button(PHOTOS_DELETE_LABEL) { onRequestDelete(viewerItem) })
        }
        return ScreenSurface(view = "photos", layer = "photos-viewer", controls = controls)
    }

    val layer = when {
        state.selectedAlbumId != null -> "photos-album"
        else -> "photos-${state.selectedTab.wireId}"
    }
    val controls = buildList {
        if (state.selectedAlbumId != null) {
            add(ScreenControl.Button(PHOTOS_BACK_ALBUM_LABEL) {
                closeAlbum()
                uiState.value.selectedAlbumId == null
            })
        }
        add(ScreenControl.Field(PHOTOS_SEARCH_LABEL) { value ->
            updateSearch(value)
            uiState.value.searchQuery == value
        })
        if (!state.isPickMode) {
            for (tab in PhotosTab.entries) {
                add(ScreenControl.Button(tab.label) {
                    selectTab(tab)
                    uiState.value.selectedTab == tab
                })
            }
            add(ScreenControl.Button(PHOTOS_OPEN_CAMERA_LABEL) { onOpenCamera() })
        }
    }
    return ScreenSurface(view = "photos", layer = layer, controls = controls)
}
