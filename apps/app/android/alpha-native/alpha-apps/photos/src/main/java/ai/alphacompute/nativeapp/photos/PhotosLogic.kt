package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AgentOpenTarget
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PhotosTab(val label: String, val wireId: String) {
    ALL("Library", "all"),
    ALBUMS("Albums", "albums"),
    VIDEOS("Videos", "videos"),
}

enum class MediaKind(val wireId: String) {
    IMAGE("image"),
    VIDEO("video"),
}

internal enum class PhotosAccess { ASK, RESELECT, SETTINGS }

enum class PhotosPermissionState(val readable: Boolean) {
    FULL(true),
    PARTIAL(true),
    DENIED(false),
    LOCKED(false),
}

internal data class PhotosScope(val images: Boolean, val videos: Boolean, val selected: Boolean = false) {
    val permission: PhotosPermissionState
        get() = when {
            images && videos -> PhotosPermissionState.FULL
            images || videos || selected -> PhotosPermissionState.PARTIAL
            else -> PhotosPermissionState.DENIED
        }
}

enum class PhotosLibraryLoad { PENDING, READY, FAILED }

internal enum class PhotosEmptyReason { SEARCH, LIMITED, ALBUMS, VIDEOS, LIBRARY }

data class PhotoItem(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val kind: MediaKind,
    val dateTakenMs: Long,
    val sizeBytes: Long,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L,
    val bucketId: String = "default",
    val bucketName: String = "Library",
    val relativePath: String = "",
    val modifiedVersion: Long = 0,
) {
    internal fun bitmapKey(px: Int): String = "$px:$modifiedVersion:$sizeBytes:$uriString"
}

data class PhotoAlbum(
    val bucketId: String,
    val name: String,
    val coverItem: PhotoItem,
    val itemCount: Int,
    val videoCount: Int,
)

data class PhotoExifMetadata(
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val aperture: String? = null,
    val shutterSpeed: String? = null,
    val iso: String? = null,
    val focalLength: String? = null,
    val dateTimeOriginal: String? = null,
    val gpsSummary: String? = null,
    val dimensionsLabel: String? = null,
    val megapixelsLabel: String? = null,
) {
    val cameraSummary: String?
        get() {
            val make = cameraMake?.trim().orEmpty()
            val model = cameraModel?.trim().orEmpty()
            return when {
                make.isEmpty() && model.isEmpty() -> null
                model.startsWith(make, ignoreCase = true) -> model
                make.isEmpty() -> model
                model.isEmpty() -> make
                else -> "$make $model"
            }
        }
}

data class PhotosDateGroup(
    val label: String,
    val items: List<PhotoItem>,
)

data class PhotosUiState(
    val items: List<PhotoItem> = emptyList(),
    val selectedTab: PhotosTab = PhotosTab.ALL,
    val selectedAlbumId: String? = null,
    val searchQuery: String = "",
    val toolsOpen: Boolean = false,
    val searchExpanded: Boolean = false,
    val activeViewerUri: String? = null,
    val externalViewItem: PhotoItem? = null,
    val isPickMode: Boolean = false,
    val isInfoSheetOpen: Boolean = false,
    val activeExif: PhotoExifMetadata? = null,
    val isLoadingExif: Boolean = false,
    val infoRequest: Long = 0,
    val libraryLoad: PhotosLibraryLoad = PhotosLibraryLoad.PENDING,
    val permissionState: PhotosPermissionState = PhotosPermissionState.DENIED,
    val askedLibrary: Boolean = false,
    val supportsReselection: Boolean = false,
    val statusMessage: String? = null,
) {
    // spec/app/photos/index.md, "Story: Give Photos access"
    internal val access: PhotosAccess?
        get() = when (permissionState) {
            PhotosPermissionState.FULL, PhotosPermissionState.LOCKED -> null
            PhotosPermissionState.PARTIAL -> if (supportsReselection) PhotosAccess.RESELECT else PhotosAccess.SETTINGS
            PhotosPermissionState.DENIED -> if (askedLibrary) PhotosAccess.SETTINGS else PhotosAccess.ASK
        }

    // spec/app/photos/index.md, "Story: Browse the library"
    internal val emptyReason: PhotosEmptyReason?
        get() = when {
            !permissionState.readable || libraryLoad != PhotosLibraryLoad.READY -> null
            searchQuery.isNotBlank() -> PhotosEmptyReason.SEARCH
            permissionState == PhotosPermissionState.PARTIAL -> PhotosEmptyReason.LIMITED
            selectedTab == PhotosTab.ALBUMS && selectedAlbumId == null -> PhotosEmptyReason.ALBUMS
            selectedTab == PhotosTab.VIDEOS -> PhotosEmptyReason.VIDEOS
            else -> PhotosEmptyReason.LIBRARY
        }

    val showSearchField: Boolean get() = searchExpanded || searchQuery.isNotEmpty()

    val visibleItems: List<PhotoItem>
        get() = PhotosOrganizer.visibleItems(
            items = items,
            tab = selectedTab,
            selectedAlbumId = selectedAlbumId,
            searchQuery = searchQuery,
            imagesOnly = isPickMode,
        )

    val albums: List<PhotoAlbum>
        get() = PhotosOrganizer.buildAlbums(
            items = if (isPickMode) items.filter { it.kind == MediaKind.IMAGE } else items,
            searchQuery = searchQuery,
        )

    val selectedAlbumName: String?
        get() = selectedAlbumId?.let { id ->
            items.firstOrNull { it.bucketId == id }?.bucketName
        }

    val libraryViewerItem: PhotoItem?
        get() = if (externalViewItem == null && !isPickMode && permissionState.readable &&
            libraryLoad == PhotosLibraryLoad.READY
        ) activeViewerItem else null

    val activeViewerItem: PhotoItem?
        get() {
            val uri = activeViewerUri ?: return null
            if (externalViewItem?.uriString == uri) return externalViewItem
            return items.firstOrNull { it.uriString == uri }
        }
}

object PhotosOrganizer {
    fun visibleItems(
        items: List<PhotoItem>,
        tab: PhotosTab,
        selectedAlbumId: String?,
        searchQuery: String,
        imagesOnly: Boolean = false,
    ): List<PhotoItem> {
        val query = searchQuery.trim().lowercase(Locale.ROOT)
        return items.asSequence()
            .filter { item -> !imagesOnly || item.kind == MediaKind.IMAGE }
            .filter { item ->
                when {
                    selectedAlbumId != null -> item.bucketId == selectedAlbumId
                    tab == PhotosTab.VIDEOS -> item.kind == MediaKind.VIDEO
                    else -> true
                }
            }
            .filter { item ->
                if (query.isEmpty()) {
                    true
                } else {
                    item.displayName.lowercase(Locale.ROOT).contains(query) ||
                        item.bucketName.lowercase(Locale.ROOT).contains(query) ||
                        item.relativePath.lowercase(Locale.ROOT).contains(query)
                }
            }
            .sortedByDescending { it.dateTakenMs }
            .toList()
    }

    fun buildAlbums(items: List<PhotoItem>, searchQuery: String = ""): List<PhotoAlbum> {
        val query = searchQuery.trim().lowercase(Locale.ROOT)
        return items
            .groupBy { it.bucketId }
            .mapNotNull { (bucketId, bucketItems) ->
                val sorted = bucketItems.sortedByDescending { it.dateTakenMs }
                val cover = sorted.firstOrNull() ?: return@mapNotNull null
                val name = cover.bucketName.ifBlank { "Library" }
                if (query.isNotEmpty() && !name.lowercase(Locale.ROOT).contains(query)) {
                    return@mapNotNull null
                }
                PhotoAlbum(
                    bucketId = bucketId,
                    name = name,
                    coverItem = cover,
                    itemCount = sorted.size,
                    videoCount = sorted.count { it.kind == MediaKind.VIDEO },
                )
            }
            .sortedByDescending { it.coverItem.dateTakenMs }
    }

    fun groupByDate(items: List<PhotoItem>, nowMs: Long = System.currentTimeMillis()): List<PhotosDateGroup> {
        if (items.isEmpty()) return emptyList()
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayYear = nowCal.get(Calendar.YEAR)
        val todayDay = nowCal.get(Calendar.DAY_OF_YEAR)
        val yesterdayCal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val yesterdayYear = yesterdayCal.get(Calendar.YEAR)
        val yesterdayDay = yesterdayCal.get(Calendar.DAY_OF_YEAR)
        val sameYearFormat = SimpleDateFormat("EEE, MMM d", Locale.US)
        val olderFormat = SimpleDateFormat("MMM d, yyyy", Locale.US)

        val buckets = LinkedHashMap<String, MutableList<PhotoItem>>()
        for (item in items) {
            val itemCal = Calendar.getInstance().apply { timeInMillis = item.dateTakenMs }
            val year = itemCal.get(Calendar.YEAR)
            val day = itemCal.get(Calendar.DAY_OF_YEAR)
            val label = when {
                item.dateTakenMs <= 0L -> "Undated"
                year == todayYear && day == todayDay -> "Today"
                year == yesterdayYear && day == yesterdayDay -> "Yesterday"
                year == todayYear -> sameYearFormat.format(Date(item.dateTakenMs))
                else -> olderFormat.format(Date(item.dateTakenMs))
            }
            buckets.getOrPut(label) { mutableListOf() }.add(item)
        }
        return buckets.map { (label, list) -> PhotosDateGroup(label = label, items = list) }
    }

    fun formatDuration(durationMs: Long): String {
        val totalSec = (durationMs.coerceAtLeast(0L) / 1_000L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    fun formatFileSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1_024L -> "$safe B"
            safe < 1_024L * 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            safe < 1_024L * 1_024L * 1_024L -> String.format(Locale.US, "%.1f MB", safe / (1_024.0 * 1_024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1_024.0 * 1_024.0 * 1_024.0))
        }
    }

    fun formatMegapixels(width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val mp = (width.toLong() * height.toLong()) / 1_000_000.0
        return if (mp >= 1.0) {
            String.format(Locale.US, "%.1f MP", mp)
        } else {
            "${width} x ${height}"
        }
    }

    fun formatShutterSpeed(rawExposureSeconds: String?): String? {
        val seconds = rawExposureSeconds?.trim()?.toDoubleOrNull() ?: return null
        if (seconds <= 0.0) return null
        val denom = (1.0 / seconds).roundToInt()
        return if (denom <= 1 || abs(seconds - 1.0 / denom) > 0.03) {
            String.format(Locale.US, "%.1f s", seconds)
        } else {
            "1/$denom s"
        }
    }

    fun formatDateTime(epochMs: Long): String {
        if (epochMs <= 0L) return "Unknown date"
        val formatter = SimpleDateFormat("MMM d, yyyy 'at' h:mm a", Locale.US)
        return formatter.format(Date(epochMs))
    }
}

sealed interface ParsedPhotosIntent {
    data object PickImage : ParsedPhotosIntent
    data class ViewMedia(val uriString: String, val mimeType: String?) : ParsedPhotosIntent
}

object PhotosIntentParser {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_PICK = "android.intent.action.PICK"

    fun parse(action: String?, dataUri: String?, mimeType: String?): ParsedPhotosIntent? {
        return when (action) {
            ACTION_PICK -> ParsedPhotosIntent.PickImage
            ACTION_VIEW -> {
                val cleanUri = dataUri?.trim().orEmpty()
                if (cleanUri.isEmpty()) null else ParsedPhotosIntent.ViewMedia(cleanUri, mimeType)
            }
            else -> null
        }
    }
}

internal class PhotosPlace(
    val tab: PhotosTab,
    val album: String?,
    val query: String,
    val expanded: Boolean,
    val viewer: PhotoItem?,
)

class PhotosStore(
    initialState: PhotosUiState = PhotosUiState(),
) {
    private val _uiState = MutableStateFlow(initialState)
    val uiState: StateFlow<PhotosUiState> = _uiState.asStateFlow()

    internal var navigationRevision = 0L
        private set

    private var returning: PhotosPlace? = null

    internal fun place(): PhotosPlace? {
        val state = uiState.value
        if (state.isPickMode || state.externalViewItem != null || state.permissionState != PhotosPermissionState.FULL ||
            state.libraryLoad == PhotosLibraryLoad.FAILED
        ) return null
        return returning?.takeIf { navigationRevision == 0L } ?: PhotosPlace(
            state.selectedTab, state.selectedAlbumId, state.searchQuery, state.searchExpanded, state.activeViewerItem,
        )
    }

    internal fun returnTo(place: PhotosPlace?) {
        if (place == null || navigationRevision != 0L || uiState.value.permissionState != PhotosPermissionState.FULL) return
        returning = place
        _uiState.update {
            it.copy(selectedTab = place.tab, selectedAlbumId = place.album, searchQuery = place.query, searchExpanded = place.expanded)
        }
    }

    fun setPermissionState(
        state: PhotosPermissionState,
        askedLibrary: Boolean = false,
        externalReadGranted: Boolean = false,
        supportsReselection: Boolean = false,
        readFailed: Boolean = false,
    ) {
        val reduced = state != PhotosPermissionState.FULL || readFailed
        if (reduced) returning = null
        _uiState.update { current ->
            val external = current.externalViewItem?.takeIf {
                state != PhotosPermissionState.LOCKED && externalReadGranted && it.uriString == current.activeViewerUri
            }
            val clean = if (reduced) PhotosUiState(
                selectedTab = current.selectedTab,
                isPickMode = current.isPickMode,
                activeViewerUri = external?.uriString,
                externalViewItem = external,
                infoRequest = current.infoRequest,
            ) else if (current.externalViewItem != null && !externalReadGranted) {
                current.copy(activeViewerUri = null, externalViewItem = null, activeExif = null, isInfoSheetOpen = false, isLoadingExif = false)
            } else current
            clean.copy(
                permissionState = state,
                libraryLoad = if (state.readable && readFailed) PhotosLibraryLoad.FAILED else clean.libraryLoad,
                askedLibrary = askedLibrary,
                supportsReselection = supportsReselection,
            )
        }
    }

    // spec/app/photos/viewer.md, "Story: Share what I am looking at"
    internal fun canAsk(item: PhotoItem, revision: Long): Boolean {
        val state = uiState.value
        return navigationRevision == revision && item.kind == MediaKind.IMAGE &&
            state.libraryViewerItem === item && !state.isInfoSheetOpen
    }

    fun beginLibraryRead() {
        _uiState.update { it.copy(libraryLoad = PhotosLibraryLoad.PENDING) }
    }

    fun replaceItems(items: List<PhotoItem>) {
        val prior = returning?.viewer?.takeIf { navigationRevision == 0L }
        returning = null
        _uiState.update { state ->
            if (!state.permissionState.readable || state.libraryLoad == PhotosLibraryLoad.FAILED) return@update state
            val previous = state.items.associateBy { it.uriString }
            val current = items.mapTo(ArrayList(items.size)) { item ->
                previous[item.uriString]?.takeIf { it == item } ?: item
            }
            current.sortByDescending { it.dateTakenMs }
            val currentViewer = state.activeViewerUri ?: prior?.uriString
            val stillValid = currentViewer == null ||
                state.externalViewItem?.uriString == currentViewer ||
                (state.activeViewerItem ?: prior)?.let { it in items } == true
            state.copy(
                items = current,
                libraryLoad = PhotosLibraryLoad.READY,
                activeViewerUri = if (stillValid) currentViewer else null,
                activeExif = if (stillValid) state.activeExif else null,
                isInfoSheetOpen = stillValid && state.isInfoSheetOpen,
                isLoadingExif = stillValid && state.isLoadingExif,
                selectedAlbumId = state.selectedAlbumId?.takeIf { id -> items.any { it.bucketId == id } },
            )
        }
    }

    fun selectTab(tab: PhotosTab) {
        navigationRevision++
        _uiState.update {
            it.copy(
                selectedTab = tab,
                selectedAlbumId = null,
                statusMessage = null,
            )
        }
    }

    fun openAlbum(bucketId: String) {
        navigationRevision++
        _uiState.update {
            it.copy(
                selectedTab = PhotosTab.ALBUMS,
                selectedAlbumId = bucketId,
                statusMessage = null,
            )
        }
    }

    fun closeAlbum() {
        navigationRevision++
        _uiState.update { it.copy(selectedAlbumId = null) }
    }

    fun setToolsOpen(open: Boolean) {
        navigationRevision++
        _uiState.update { it.copy(toolsOpen = open) }
    }

    fun setSearchExpanded(expanded: Boolean) {
        navigationRevision++
        _uiState.update { it.copy(toolsOpen = false, searchExpanded = expanded, searchQuery = if (expanded) it.searchQuery else "") }
    }

    fun updateSearch(query: String) {
        navigationRevision++
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun openViewer(uriString: String) {
        navigationRevision++
        _uiState.update {
            if (it.items.none { item -> item.uriString == uriString }) return@update it
            it.copy(
                externalViewItem = null,
                activeViewerUri = uriString,
                toolsOpen = false,
                isInfoSheetOpen = false,
                isLoadingExif = false,
                activeExif = null,
            )
        }
    }

    fun openExternalViewItem(item: PhotoItem) {
        navigationRevision++
        _uiState.update {
            if (it.permissionState == PhotosPermissionState.LOCKED) return@update it
            it.copy(
                externalViewItem = item,
                activeViewerUri = item.uriString,
                isInfoSheetOpen = false,
                isLoadingExif = false,
                activeExif = null,
            )
        }
    }

    fun closeViewer() {
        navigationRevision++
        _uiState.update {
            it.copy(
                activeViewerUri = null,
                externalViewItem = null,
                isInfoSheetOpen = false,
                isLoadingExif = false,
                activeExif = null,
            )
        }
    }

    fun stepViewer(delta: Int): PhotoItem? {
        navigationRevision++
        val state = _uiState.value
        val activeUri = state.libraryViewerItem?.uriString ?: return null
        val list = state.visibleItems
        val currentIdx = list.indexOfFirst { it.uriString == activeUri }
        if (currentIdx < 0) return null
        val nextIdx = (currentIdx + delta).coerceIn(0, list.lastIndex)
        if (nextIdx == currentIdx) return list[currentIdx]
        val nextItem = list[nextIdx]
        _uiState.update {
            it.copy(
                externalViewItem = null,
                activeViewerUri = nextItem.uriString,
                isInfoSheetOpen = false,
                isLoadingExif = false,
                activeExif = null,
            )
        }
        return nextItem
    }

    fun setPickMode(enabled: Boolean) {
        navigationRevision++
        _uiState.update {
            it.copy(
                isPickMode = enabled,
                selectedTab = if (enabled) PhotosTab.ALL else it.selectedTab,
                selectedAlbumId = null,
            )
        }
    }

    fun setInfoSheetOpen(open: Boolean) {
        navigationRevision++
        _uiState.update {
            val show = open && it.libraryViewerItem != null
            it.copy(
                infoRequest = it.infoRequest + 1,
                activeExif = null,
                isInfoSheetOpen = show,
                isLoadingExif = show,
            )
        }
    }

    fun setLoadedExif(request: Long, uri: String, metadata: PhotoExifMetadata?) {
        _uiState.update {
            if (!it.isLoadingExif || !it.isInfoSheetOpen || it.infoRequest != request || it.activeViewerUri != uri) {
                return@update it
            }
            it.copy(
                activeExif = metadata,
                isLoadingExif = false,
            )
        }
    }

    fun removeDeletedItem(uriString: String) {
        navigationRevision++
        _uiState.update { state ->
            val currentList = state.visibleItems
            val deletedIdx = currentList.indexOfFirst { it.uriString == uriString }
            val remaining = state.items.filterNot { it.uriString == uriString }
            val nextViewerUri = when {
                state.activeViewerUri != uriString -> state.activeViewerUri
                deletedIdx < 0 || currentList.size <= 1 -> null
                deletedIdx >= currentList.lastIndex -> currentList.getOrNull(deletedIdx - 1)?.uriString
                else -> currentList.getOrNull(deletedIdx + 1)?.uriString
            }
            state.copy(
                items = remaining,
                activeViewerUri = nextViewerUri,
                externalViewItem = state.externalViewItem?.takeUnless { it.uriString == uriString },
                isInfoSheetOpen = false,
                isLoadingExif = false,
                activeExif = null,
                statusMessage = "Deleted from library",
            )
        }
    }

    fun setStatusMessage(message: String?) {
        _uiState.update { it.copy(statusMessage = message) }
    }
}

object PhotosContextBuilder {
    fun fromState(state: PhotosUiState): ForegroundContextSnapshot {
        val screen = when {
            state.isPickMode || state.externalViewItem != null ||
                state.permissionState == PhotosPermissionState.LOCKED -> "private"
            state.permissionState == PhotosPermissionState.DENIED -> "permission"
            state.isInfoSheetOpen -> "info"
            state.activeViewerUri != null -> "viewer"
            state.toolsOpen -> "tools"
            state.selectedAlbumId != null -> "album"
            else -> state.selectedTab.wireId
        }
        return ForegroundContextSnapshot(
            view = "photos",
            route = "/photos/$screen",
            screen = screen,
            summary = "Photos",
            sensitive = screen == "private",
        )
    }
}

object PhotosAgentOpenHandler {
    internal fun requiresLibrary(target: AgentOpenTarget): Boolean =
        when (target.firstSegment()?.lowercase(Locale.ROOT)) {
            "newest", "viewer", "item", "photo", "album", "search" -> true
            else -> target.queryOrPayload("search", "q") != null
        }

    fun apply(
        store: PhotosStore,
        verified: VerifiedAgentOpen,
        expectedRevision: Long = store.navigationRevision,
        showing: ((PhotoItem, String) -> Unit)? = null,
    ): Boolean {
        if (store.navigationRevision != expectedRevision) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "photos")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val state = store.uiState.value
        val ready = state.permissionState.readable && state.libraryLoad == PhotosLibraryLoad.READY
        if (state.permissionState == PhotosPermissionState.LOCKED || (!ready && requiresLibrary(target))) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val first = target.firstSegment()?.lowercase(Locale.ROOT)
        val query = target.queryOrPayload("search", "q")
        val viewer = first == "newest" || first == "item" || first == "photo" || first == "viewer"
        if (viewer && query != null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        when (first) {
            "all", "library" -> {
                store.closeViewer()
                store.selectTab(PhotosTab.ALL)
                if (query == null) store.setSearchExpanded(false)
            }
            "albums" -> {
                store.closeViewer()
                store.selectTab(PhotosTab.ALBUMS)
                if (query == null) store.setSearchExpanded(false)
            }
            "videos" -> {
                store.closeViewer()
                store.selectTab(PhotosTab.VIDEOS)
                if (query == null) store.setSearchExpanded(false)
            }
            "album" -> {
                val albumQuery = target.secondSegment() ?: target.queryOrPayload("album", "name")
                val match = state.copy(searchQuery = "").albums.singleOrNull { album ->
                    albumQuery != null && (
                        album.bucketId.equals(albumQuery, ignoreCase = true) ||
                            album.name.equals(albumQuery, ignoreCase = true)
                        )
                }
                if (match == null) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                store.closeViewer()
                store.openAlbum(match.bucketId)
                if (query == null) store.setSearchExpanded(false)
            }
            "item", "photo", "viewer" -> {
                val idQuery = target.secondSegment() ?: target.queryOrPayload("id", "uri")
                val match = store.uiState.value.items.singleOrNull { item ->
                    idQuery != null && (item.id.toString() == idQuery || item.uriString == idQuery)
                }
                if (match == null) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                store.openViewer(match.uriString)
            }
            "newest" -> {
                val kindFilter = target.queryOrPayload("kind")?.lowercase(Locale.ROOT)
                val kind = when (kindFilter) {
                    null -> null
                    "image" -> MediaKind.IMAGE
                    "video" -> MediaKind.VIDEO
                    else -> {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                        return false
                    }
                }
                val match = state.items.firstOrNull { kind == null || it.kind == kind }
                if (match == null) {
                    verified.reply(false, null, "NotFound")
                    return false
                }
                store.selectTab(PhotosTab.ALL)
                store.setSearchExpanded(false)
                store.openViewer(match.uriString)
            }
            null, "search" -> Unit
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
        query?.let { q ->
            store.closeViewer()
            store.setSearchExpanded(true)
            store.updateSearch(q)
        }
        val current = store.uiState.value
        val item = current.activeViewerItem
        val count = if (ready && item == null) ""","count":${current.visibleItems.size}""" else ""
        val resultJson = """{"view":"photos","tab":"${BinderJsonCodec.escape(current.selectedTab.wireId)}"$count}"""
        if (viewer && showing != null && item != null) showing(item, resultJson)
        else verified.reply(true, resultJson, null)
        return true
    }
}
