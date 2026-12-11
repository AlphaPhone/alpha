package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates

internal const val PHOTOS_SEARCH_LABEL = "Search photos and albums"
internal const val PHOTOS_CLOSE_VIEWER_LABEL = "Close photo"
internal const val PHOTOS_PREVIOUS_LABEL = "Previous photo"
internal const val PHOTOS_NEXT_LABEL = "Next photo"
internal const val PHOTOS_SHARE_LABEL = "Share"
internal const val PHOTOS_INFO_LABEL = "Photo info"
internal const val PHOTOS_CLOSE_INFO_LABEL = "Close info"
internal const val PHOTOS_DELETE_LABEL = "Delete"
internal const val PHOTOS_BACK_ALBUM_LABEL = "Back to albums"
internal const val PHOTOS_OPEN_CAMERA_LABEL = "Open camera"
internal const val PHOTOS_GRANT_ACCESS_LABEL = "Grant photos access"
internal const val PHOTOS_TOOLS_LABEL = "Photos tools"

internal sealed interface PhotoTarget {
    data class Button(val label: String) : PhotoTarget
    data class Field(val text: String) : PhotoTarget
    data class Item(val position: Int, val uri: String) : PhotoTarget
    data class Album(val position: Int, val id: String) : PhotoTarget
}

internal class PhotoMount(val playback: (() -> Boolean)? = null)

internal class PhotoPlacements(private val changed: () -> Unit) {
    private data class Placed(val mount: PhotoMount, val coordinates: LayoutCoordinates, val bottomInset: Float)
    private val placed = mutableMapOf<PhotoTarget, Placed>()

    fun report(target: PhotoTarget, mount: PhotoMount, coordinates: LayoutCoordinates?, bottomInset: Float = 0f) {
        if (coordinates != null) placed[target] = Placed(mount, coordinates, bottomInset)
        else if (placed[target]?.mount === mount) placed.remove(target)
        else return
        changed()
    }

    fun visible(): Map<PhotoTarget, PhotoMount> = buildMap {
        for ((target, placement) in placed) {
            val (mount, coordinates, bottomInset) = placement
            if (!coordinates.isAttached) continue
            val bounds = coordinates.boundsInWindow()
            if (bounds.isEmpty || bounds.width + 1 < coordinates.size.width || bounds.height + 1 < coordinates.size.height) continue
            if (bottomInset > 0) {
                if (bounds.bottom > coordinates.findRootCoordinates().boundsInWindow().bottom - bottomInset) continue
            }
            put(target, mount)
        }
    }
}

class PhotosScreenFrame internal constructor(
    internal val state: PhotosUiState,
    internal val mounted: Map<PhotoTarget, PhotoMount>,
) {
    internal fun shows(label: String) = PhotoTarget.Button(label) in mounted
    internal fun showsField() = PhotoTarget.Field(state.searchQuery) in mounted
}

internal class PhotosScreenFrames {
    private var current: PhotosScreenFrame? = null

    fun capture(state: PhotosUiState?, mounted: Map<PhotoTarget, PhotoMount>): PhotosScreenFrame? {
        current = when {
            state == null || state.isPickMode || state.externalViewItem != null ||
                state.permissionState == PhotosPermissionState.DENIED || state.isLoadingLibrary -> null
            !state.toolsOpen && (PhotoTarget.Button("Search") in mounted || PhotoTarget.Button("Hide search") in mounted) -> null
            !state.isInfoSheetOpen && PhotoTarget.Button(PHOTOS_CLOSE_INFO_LABEL) in mounted -> null
            else -> current?.takeIf { it.state === state && it.mounted == mounted } ?: PhotosScreenFrame(state, mounted)
        }
        return current
    }
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal fun PhotosStore.photosScreenSurface(
    frame: PhotosScreenFrame,
    openInfo: (PhotoItem) -> Unit,
    confirm: suspend (PhotosUiState, (PhotosScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    val controls = mutableListOf<ScreenControl>()
    fun button(label: String, change: () -> Unit, shown: (PhotosScreenFrame) -> Boolean) {
        if (frame.shows(label)) controls.add(ScreenControl.Button(label) {
            change()
            confirm(uiState.value, shown)
        })
    }
    fun gallery(after: PhotosScreenFrame) = after.shows(PHOTOS_TOOLS_LABEL) && !after.state.toolsOpen
    fun viewer(after: PhotosScreenFrame) = after.shows(PHOTOS_CLOSE_VIEWER_LABEL) && !after.state.isInfoSheetOpen
    val item = state.activeViewerItem
    val layer = when {
        item != null && state.isInfoSheetOpen -> {
            button(PHOTOS_CLOSE_INFO_LABEL, { setInfoSheetOpen(false) }, ::viewer)
            "photos-info"
        }
        item != null -> {
            button(PHOTOS_CLOSE_VIEWER_LABEL, ::closeViewer, ::gallery)
            val list = state.visibleItems
            val index = list.indexOfFirst { it.uriString == item.uriString }
            if (index >= 0) {
                for ((label, delta) in listOf(PHOTOS_PREVIOUS_LABEL to -1, PHOTOS_NEXT_LABEL to 1)) {
                    val next = list.getOrNull(index + delta) ?: continue
                    button(label, { stepViewer(delta) }) { viewer(it) && it.state.activeViewerUri == next.uriString }
                }
            }
            for (label in listOf(PHOTOS_INFO_LABEL, "Info")) {
                button(label, { openInfo(item) }) { it.shows(PHOTOS_CLOSE_INFO_LABEL) && it.state.activeViewerUri == item.uriString }
            }
            if (item.kind == MediaKind.VIDEO) {
                for ((label, next) in listOf("Play" to "Pause", "Pause" to "Play", "Mute" to "Unmute", "Unmute" to "Mute")) {
                    val press = frame.mounted[PhotoTarget.Button(label)]?.playback ?: continue
                    controls.add(ScreenControl.Button(label) {
                        if (!press()) false else confirm(state) {
                            it.shows(next) && it.state.activeViewerUri == item.uriString
                        }
                    })
                }
            }
            "photos-viewer"
        }
        state.toolsOpen -> {
            if (state.showSearchField) {
                button("Hide search", { setSearchExpanded(false) }) { gallery(it) && !it.state.showSearchField }
            } else {
                button("Search", { setSearchExpanded(true) }) { gallery(it) && it.showsField() }
            }
            "photos-tools"
        }
        else -> {
            button(PHOTOS_TOOLS_LABEL, { setToolsOpen(true) }) {
                it.state.toolsOpen && it.shows(if (state.showSearchField) "Hide search" else "Search")
            }
            if (state.showSearchField) {
                if (frame.showsField()) controls.add(ScreenControl.Field(PHOTOS_SEARCH_LABEL) { value ->
                    updateSearch(value)
                    confirm(uiState.value) { gallery(it) && it.showsField() && it.state.searchQuery == value }
                })
                button(CLEAR_SEARCH_LABEL, { setSearchExpanded(false) }) { gallery(it) && !it.state.showSearchField }
            }
            if (state.selectedAlbumId != null) {
                button(PHOTOS_BACK_ALBUM_LABEL, ::closeAlbum) { gallery(it) && it.shows(PhotosTab.ALBUMS.label) }
            } else {
                for (tab in PhotosTab.entries) {
                    if (tab != state.selectedTab) button(tab.label, { selectTab(tab) }) {
                        gallery(it) && it.shows(tab.label) && it.state.selectedTab == tab
                    }
                }
            }
            if (state.selectedTab == PhotosTab.ALBUMS && state.selectedAlbumId == null) {
                val albums = state.albums
                for (row in frame.mounted.keys.filterIsInstance<PhotoTarget.Album>().sortedBy { it.position }.take(16 - controls.size)) {
                    if (row.position !in 1..60 || albums.getOrNull(row.position - 1)?.bucketId != row.id) continue
                    controls.add(ScreenControl.Button("Open album in position ${row.position}") {
                        openAlbum(row.id)
                        confirm(uiState.value) { it.shows(PHOTOS_BACK_ALBUM_LABEL) && it.state.selectedAlbumId == row.id }
                    })
                }
            } else {
                val items = state.visibleItems
                for (row in frame.mounted.keys.filterIsInstance<PhotoTarget.Item>().sortedBy { it.position }.take(16 - controls.size)) {
                    if (row.position !in 1..60 || items.getOrNull(row.position - 1)?.uriString != row.uri) continue
                    controls.add(ScreenControl.Button("Open item in position ${row.position}") {
                        openViewer(row.uri)
                        confirm(uiState.value) { viewer(it) && it.state.activeViewerUri == row.uri }
                    })
                }
            }
            if (state.selectedAlbumId != null) "photos-album" else "photos-${state.selectedTab.wireId}"
        }
    }
    return ScreenSurface("photos", layer, controls).takeIf { controls.isNotEmpty() }
}
