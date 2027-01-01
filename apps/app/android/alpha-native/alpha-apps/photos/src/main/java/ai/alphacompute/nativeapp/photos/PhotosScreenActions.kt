package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import kotlin.math.abs

internal const val PHOTOS_SEARCH_LABEL = "Search photos and albums"
internal const val PHOTOS_CLOSE_VIEWER_LABEL = "Close photo"
internal const val PHOTOS_PREVIOUS_LABEL = "Previous item"
internal const val PHOTOS_NEXT_LABEL = "Next item"
internal const val PHOTOS_SHARE_LABEL = "Share"
internal const val PHOTOS_INFO_LABEL = "Photo info"
internal const val PHOTOS_CLOSE_INFO_LABEL = "Close photo info"
private const val VIDEO_CLOSE_INFO_LABEL = "Close video info"
internal const val PHOTOS_DELETE_LABEL = "Delete"
internal const val PHOTOS_BACK_ALBUM_LABEL = "Back to albums"
internal const val PHOTOS_OPEN_CAMERA_LABEL = "Open camera"
internal const val PHOTOS_GRANT_ACCESS_LABEL = "Grant photos access"
internal const val PHOTOS_TOOLS_LABEL = "Photos tools"
internal const val PHOTOS_POSITION_LABEL = "Video position"
private val positionSeconds = Regex("""([0-9]+)(?:\.([0-9]))?""")

internal val PhotoItem.closeLabel get() = if (kind == MediaKind.VIDEO) "Close video" else PHOTOS_CLOSE_VIEWER_LABEL
internal val PhotoItem.infoLabel get() = if (kind == MediaKind.VIDEO) "Video info" else PHOTOS_INFO_LABEL
internal val PhotoItem.closeInfoLabel get() = if (kind == MediaKind.VIDEO) VIDEO_CLOSE_INFO_LABEL else PHOTOS_CLOSE_INFO_LABEL

internal sealed interface PhotoTarget {
    data class Button(val label: String) : PhotoTarget
    data class Field(val text: String) : PhotoTarget
    data class Item(val position: Int, val uri: String) : PhotoTarget
    data class Album(val position: Int, val id: String) : PhotoTarget
    data class Decoded(val item: PhotoItem, val player: VideoSeeks? = null) : PhotoTarget
    data class Playback(val player: VideoSeeks, val label: String) : PhotoTarget
    data class Position(val player: VideoSeeks, val visit: Any, val shownMs: Int) : PhotoTarget
}

internal class VideoSeeks(
    val uri: String,
    private val durationMs: Int,
    private val pausedPosition: () -> Int?,
    private val write: (Int) -> Unit,
    private val show: (Int) -> Unit,
) {
    private var visit by mutableStateOf(Any())
    private var pending by mutableStateOf(false)
    private var queued: Int? = null

    fun retire() { visit = Any() }

    fun target(shownMs: Int) = if (pending || durationMs <= 0) null else PhotoTarget.Position(this, visit, shownMs)

    fun paused(): Boolean = !pending && durationMs > 0 && pausedPosition()?.let { it in 0..durationMs } == true

    fun current(target: PhotoTarget.Position): Boolean =
        target.player === this && target.visit === visit && !pending &&
            target.shownMs in 0..durationMs && pausedPosition() == target.shownMs

    fun milliseconds(text: String): Int? {
        val match = positionSeconds.matchEntire(text) ?: return null
        val seconds = match.groupValues[1].toIntOrNull() ?: return null
        val ms = seconds * 1000L + (match.groupValues[2].toIntOrNull() ?: 0) * 100
        return ms.takeIf { it <= durationMs }?.toInt()
    }

    fun seek(ms: Int): Any? {
        if (ms !in 0..durationMs) return null
        retire()
        if (pending) queued = ms else if (!start(ms)) return null
        show(ms)
        return visit
    }

    private fun start(ms: Int): Boolean {
        pending = true
        if (runCatching { write(ms) }.isSuccess) return true
        pending = false
        retire()
        return false
    }

    fun completed() {
        if (!pending) return
        val next = queued
        queued = null
        if (next != null && start(next)) return
        pausedPosition()?.let(show)
        pending = false
    }
}

internal class PhotoMount(val playback: (() -> Boolean)? = null)

internal class PhotoPlacements(private val changed: () -> Unit) {
    private data class Placed(
        val mount: PhotoMount,
        val coordinates: LayoutCoordinates,
        val bottomInset: Float,
        val current: () -> Boolean,
    )
    private val placed = mutableMapOf<PhotoTarget, Placed>()

    fun report(
        target: PhotoTarget,
        mount: PhotoMount,
        coordinates: LayoutCoordinates?,
        bottomInset: Float = 0f,
        current: () -> Boolean = { true },
    ) {
        if (coordinates != null) placed[target] = Placed(mount, coordinates, bottomInset, current)
        else if (placed[target]?.mount === mount) placed.remove(target)
        else return
        changed()
    }

    fun visible(rowBottom: Float): Map<PhotoTarget, PhotoMount> = buildMap {
        for ((target, placement) in placed) {
            val (mount, coordinates, bottomInset) = placement
            if (!coordinates.isAttached || !placement.current()) continue
            val bounds = coordinates.boundsInWindow()
            if (bounds.isEmpty || bounds.width + 1 < coordinates.size.width || bounds.height + 1 < coordinates.size.height) continue
            if ((target is PhotoTarget.Item || target is PhotoTarget.Album) && bounds.bottom > rowBottom) continue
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

    internal fun decoded(item: PhotoItem): PhotoTarget.Decoded? {
        if (state.activeViewerItem != item || state.isInfoSheetOpen || !shows(item.closeLabel)) return null
        return mounted.keys.filterIsInstance<PhotoTarget.Decoded>().singleOrNull()?.takeIf {
            it.item == item && (if (item.kind == MediaKind.IMAGE) it.player == null else it.player?.uri == item.uriString)
        }
    }

    // spec/app/photos/viewer.md, "Story: Look at a photo or video"
    internal fun opened(item: PhotoItem): Boolean {
        val shown = decoded(item) ?: return false
        val player = shown.player ?: return true
        return player.paused() && PhotoTarget.Playback(player, "Play") in mounted &&
            PhotoTarget.Playback(player, "Pause") !in mounted
    }
}

internal class PhotosScreenFrames {
    private var current: PhotosScreenFrame? = null

    fun capture(state: PhotosUiState?, mounted: Map<PhotoTarget, PhotoMount>): PhotosScreenFrame? {
        current = when {
            state == null || state.isPickMode || state.externalViewItem != null ||
                !state.permissionState.readable || state.libraryLoad != PhotosLibraryLoad.READY -> null
            !state.toolsOpen && (PhotoTarget.Button("Search") in mounted || PhotoTarget.Button("Hide search") in mounted) -> null
            !state.isInfoSheetOpen && (PhotoTarget.Button(PHOTOS_CLOSE_INFO_LABEL) in mounted ||
                PhotoTarget.Button(VIDEO_CLOSE_INFO_LABEL) in mounted) -> null
            else -> current?.takeIf { it.state === state && it.mounted == mounted } ?: PhotosScreenFrame(state, mounted)
        }
        return current
    }
}

private fun PhotosScreenFrame.pausedPosition(item: PhotoItem): PhotoTarget.Position? {
    if (!opened(item)) return null
    val player = decoded(item)?.player ?: return null
    return mounted.keys.filterIsInstance<PhotoTarget.Position>().singleOrNull()
        ?.takeIf { it.player === player && player.current(it) }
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
    val item = state.activeViewerItem
    val layer = when {
        item != null && state.isInfoSheetOpen -> {
            button(item.closeInfoLabel, { setInfoSheetOpen(false) }) { it.decoded(item) != null }
            if (item.kind == MediaKind.VIDEO) "photos-video-info" else "photos-info"
        }
        item != null -> {
            button(item.closeLabel, ::closeViewer, ::gallery)
            val list = state.visibleItems
            val index = list.indexOfFirst { it.uriString == item.uriString }
            if (index >= 0) {
                for ((label, delta) in listOf(PHOTOS_PREVIOUS_LABEL to -1, PHOTOS_NEXT_LABEL to 1)) {
                    val next = list.getOrNull(index + delta) ?: continue
                    button(label, { stepViewer(delta) }) { it.opened(next) }
                }
            }
            val decoded = frame.decoded(item)
            if (decoded != null) for (label in listOf(item.infoLabel, "Info")) {
                button(label, { openInfo(item) }) { it.shows(item.closeInfoLabel) && it.state.activeViewerItem == item }
            }
            decoded?.player?.let { player ->
                frame.pausedPosition(item)?.let { thumb ->
                    controls.add(ScreenControl.Field(PHOTOS_POSITION_LABEL) { text ->
                        val ms = thumb.player.milliseconds(text) ?: return@Field false
                        if (uiState.value !== state || !thumb.player.current(thumb)) return@Field false
                        val receipt = thumb.player.seek(ms) ?: return@Field null
                        confirm(state) { after ->
                            val drawn = after.pausedPosition(item)
                            drawn != null && drawn.player === thumb.player && drawn.visit === receipt && abs(drawn.shownMs - ms) < 50
                        }
                    })
                }
                for ((label, next) in listOf("Play" to "Pause", "Pause" to "Play", "Mute" to "Unmute", "Unmute" to "Mute")) {
                    val press = frame.mounted[PhotoTarget.Playback(player, label)]?.playback ?: continue
                    controls.add(ScreenControl.Button(label) {
                        if (!press()) false else confirm(state) {
                            it.decoded(item)?.player === player && PhotoTarget.Playback(player, next) in it.mounted
                        }
                    })
                }
            }
            if (item.kind == MediaKind.VIDEO) "photos-video-viewer" else "photos-viewer"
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
                for (row in frame.mounted.keys.filterIsInstance<PhotoTarget.Album>().sortedBy { it.position }) {
                    if (controls.size >= SCREEN_CONTROL_LIMIT) break
                    if (row.position !in screenRowPositions || albums.getOrNull(row.position - 1)?.bucketId != row.id) continue
                    controls.add(ScreenControl.Button("Open album in position ${row.position}") {
                        openAlbum(row.id)
                        confirm(uiState.value) { it.shows(PHOTOS_BACK_ALBUM_LABEL) && it.state.selectedAlbumId == row.id }
                    })
                }
            } else {
                val items = state.visibleItems
                for (row in frame.mounted.keys.filterIsInstance<PhotoTarget.Item>().sortedBy { it.position }) {
                    if (controls.size >= SCREEN_CONTROL_LIMIT) break
                    val target = items.getOrNull(row.position - 1) ?: continue
                    if (row.position !in screenRowPositions || target.uriString != row.uri) continue
                    controls.add(ScreenControl.Button("Open item in position ${row.position}") {
                        openViewer(row.uri)
                        confirm(uiState.value) { it.opened(target) }
                    })
                }
            }
            if (state.selectedAlbumId != null) "photos-album" else "photos-${state.selectedTab.wireId}"
        }
    }
    return ScreenSurface("photos", layer, controls).takeIf { controls.isNotEmpty() }
}
