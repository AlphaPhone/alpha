package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class FilesSection(val label: String, val wireId: String) {
    RECENTS("Recents", "recents"),
    DOWNLOADS("Downloads", "downloads"),
    IMAGES("Images", "images"),
    VIDEOS("Videos", "videos"),
    AUDIO("Audio", "audio"),
    DOCUMENTS("Documents", "documents"),
    BROWSE("Browse", "browse"),
    TRASH("Trash", "trash"),
    ;

    companion object {
        fun fromWire(raw: String?): FilesSection? {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
            return when (normalized) {
                "recent", "recents" -> RECENTS
                "download", "downloads" -> DOWNLOADS
                "image", "images" -> IMAGES
                "video", "videos" -> VIDEOS
                "audio" -> AUDIO
                "document", "documents", "pdf" -> DOCUMENTS
                "browse", "all", "all-files", "all_files" -> BROWSE
                "trash", "files-trash", "files_trash" -> TRASH
                else -> entries.firstOrNull {
                    it.wireId.equals(normalized, ignoreCase = true)
                }
            }
        }
    }
}

enum class FileSortField(val label: String, val wireId: String) {
    DATE("Date", "date"),
    NAME("Name", "name"),
    SIZE("Size", "size"),
    ;

    companion object {
        fun fromWire(raw: String?): FileSortField? = entries.firstOrNull {
            it.wireId.equals(raw?.trim(), ignoreCase = true)
        }
    }
}

enum class SortDirection {
    ASC,
    DESC,
    ;

    fun flipped(): SortDirection = if (this == ASC) DESC else ASC
}

enum class FileKind(val label: String) {
    DIRECTORY("Folder"),
    IMAGE("Image"),
    VIDEO("Video"),
    AUDIO("Audio"),
    PDF("PDF"),
    TEXT("Text"),
    ARCHIVE("Archive"),
    DOCUMENT("Document"),
    OTHER("File"),
}

data class FileEntry(
    val id: String,
    val name: String,
    val path: String?,
    val uriString: String?,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val kind: FileKind = FilesOrganizer.classifyKind(name, mimeType, isDirectory),
    val childCount: Int? = null,
    val canWrite: Boolean = true,
    val isMediaStore: Boolean = false,
) {
    val displayLocation: String
        get() = path?.takeIf { it.isNotBlank() } ?: uriString.orEmpty()
}

data class BreadcrumbItem(
    val label: String,
    val path: String,
)

data class StorageSummary(
    val totalBytes: Long,
    val availableBytes: Long,
) {
    val usedBytes: Long
        get() = (totalBytes - availableBytes).coerceAtLeast(0L)

    val usedFraction: Float
        get() = if (totalBytes <= 0L) 0f else (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
}

sealed interface QuickPreviewState {
    val entry: FileEntry

    data class Loading(override val entry: FileEntry) : QuickPreviewState

    data class Text(
        override val entry: FileEntry,
        val text: String,
        val truncated: Boolean,
    ) : QuickPreviewState

    data class Image(
        override val entry: FileEntry,
        val width: Int,
        val height: Int,
    ) : QuickPreviewState

    data class Pdf(
        override val entry: FileEntry,
        val pageIndex: Int,
        val pageCount: Int,
    ) : QuickPreviewState

    data class Error(
        override val entry: FileEntry,
        val message: String,
    ) : QuickPreviewState
}

enum class FilesLayoutMode {
    LIST,
    GRID,
}

data class FilesHomeOverview(
    val categoryCounts: Map<FilesSection, Int> = emptyMap(),
    val trashCount: Int = 0,
    val recentFiles: List<FileEntry> = emptyList(),
)

data class FilesUiState(
    val section: FilesSection = FilesSection.RECENTS,
    val rootPath: String = "/storage/emulated/0",
    val currentDirectoryPath: String = "/storage/emulated/0",
    val entries: List<FileEntry> = emptyList(),
    val searchQuery: String = "",
    val sortField: FileSortField = FileSortField.DATE,
    val sortDirection: SortDirection = SortDirection.DESC,
    val selectedInfoEntry: FileEntry? = null,
    val renameTarget: FileEntry? = null,
    val deleteTarget: FileEntry? = null,
    val isNewFolderDialogOpen: Boolean = false,
    val previewState: QuickPreviewState? = null,
    val isOpenDocumentMode: Boolean = false,
    val isLoading: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val mediaSections: Set<FilesSection> = emptySet(),
    val storageSummary: StorageSummary? = null,
    val statusMessage: String? = null,
    val isHomeScreen: Boolean = true,
    val layoutMode: FilesLayoutMode = FilesLayoutMode.LIST,
    val categoryCounts: Map<FilesSection, Int> = emptyMap(),
    val trashCount: Int = 0,
    val recentFiles: List<FileEntry> = emptyList(),
) {
    val needsPermissionGate: Boolean
        get() = !hasAllFilesAccess && !isOpenDocumentMode && (isHomeScreen || section !in mediaSections)

    val visibleEntries: List<FileEntry>
        get() = FilesOrganizer.filterAndSort(
            entries = entries,
            query = searchQuery,
            sortField = sortField,
            sortDirection = sortDirection,
        )

    val breadcrumbs: List<BreadcrumbItem>
        get() = FilesOrganizer.buildBreadcrumbs(rootPath, currentDirectoryPath)

    val canNavigateUp: Boolean
        get() = section == FilesSection.BROWSE &&
            FilesOrganizer.normalizePath(currentDirectoryPath) != FilesOrganizer.normalizePath(rootPath)
}

object FilesOrganizer {
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v")
    private val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "m4a", "flac", "aac", "opus")
    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "json", "xml", "csv", "tsv", "log", "yaml", "yml", "toml", "ini",
        "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "htm", "css", "sh", "gradle",
        "c", "cpp", "h", "rs", "go", "sql", "properties",
    )
    private val ARCHIVE_EXTS = setOf("zip", "tar", "gz", "tgz", "7z", "rar", "xz", "bz2")
    private val DOC_EXTS = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "epub")

    fun extensionOf(name: String): String {
        val clean = name.trim()
        val dot = clean.lastIndexOf('.')
        if (dot <= 0 || dot == clean.lastIndex) return ""
        return clean.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun classifyKind(name: String, mimeType: String, isDirectory: Boolean): FileKind {
        if (isDirectory) return FileKind.DIRECTORY
        val mime = mimeType.trim().lowercase(Locale.ROOT)
        val ext = extensionOf(name)
        return when {
            mime == "application/pdf" || ext == "pdf" -> FileKind.PDF
            mime.startsWith("image/") || ext in IMAGE_EXTS -> FileKind.IMAGE
            mime.startsWith("video/") || ext in VIDEO_EXTS -> FileKind.VIDEO
            mime.startsWith("audio/") || ext in AUDIO_EXTS -> FileKind.AUDIO
            mime.startsWith("text/") || mime == "application/json" || mime == "application/xml" || ext in TEXT_EXTS -> FileKind.TEXT
            ext in ARCHIVE_EXTS || mime.contains("zip") || mime.contains("compressed") -> FileKind.ARCHIVE
            ext in DOC_EXTS || mime.contains("document") || mime.contains("sheet") || mime.contains("presentation") -> FileKind.DOCUMENT
            else -> FileKind.OTHER
        }
    }

    fun inferMimeType(name: String, fallback: String? = null): String {
        val cleanFallback = fallback?.trim().orEmpty()
        if (cleanFallback.isNotEmpty() && cleanFallback != "*/*" && cleanFallback != "application/octet-stream") {
            return cleanFallback
        }
        return when (extensionOf(name)) {
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            "ogg" -> "audio/ogg"
            "txt", "log", "md", "kt", "java", "py", "sh", "csv", "yaml", "yml" -> "text/plain"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "zip" -> "application/zip"
            else -> cleanFallback.ifEmpty { "application/octet-stream" }
        }
    }

    fun supportsBuiltInPreview(entry: FileEntry): Boolean =
        !entry.isDirectory && (entry.kind == FileKind.TEXT || entry.kind == FileKind.IMAGE || entry.kind == FileKind.PDF)

    fun isDocumentCandidate(name: String, mimeType: String): Boolean {
        val kind = classifyKind(name, mimeType, isDirectory = false)
        return kind == FileKind.PDF || kind == FileKind.TEXT || kind == FileKind.DOCUMENT || kind == FileKind.ARCHIVE
    }

    fun filterAndSort(
        entries: List<FileEntry>,
        query: String,
        sortField: FileSortField,
        sortDirection: SortDirection,
    ): List<FileEntry> {
        val cleanQuery = query.trim().lowercase(Locale.ROOT)
        val filtered = if (cleanQuery.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                entry.name.lowercase(Locale.ROOT).contains(cleanQuery) ||
                    entry.mimeType.lowercase(Locale.ROOT).contains(cleanQuery) ||
                    entry.path?.lowercase(Locale.ROOT)?.contains(cleanQuery) == true
            }
        }
        val comparator = Comparator<FileEntry> { a, b ->
            if (a.isDirectory != b.isDirectory) {
                return@Comparator if (a.isDirectory) -1 else 1
            }
            val raw = when (sortField) {
                FileSortField.DATE -> a.lastModifiedMs.compareTo(b.lastModifiedMs)
                FileSortField.NAME -> a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
                FileSortField.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
            }
            val directed = if (sortDirection == SortDirection.ASC) raw else -raw
            if (directed != 0) directed else a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
        }
        return filtered.sortedWith(comparator)
    }

    fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return "/"
        return if (trimmed.length > 1) trimmed.trimEnd('/') else trimmed
    }

    fun buildBreadcrumbs(rootPath: String, currentPath: String): List<BreadcrumbItem> {
        val cleanRoot = normalizePath(rootPath)
        val cleanCurrent = normalizePath(currentPath)
        val crumbs = mutableListOf(BreadcrumbItem(label = "Internal storage", path = cleanRoot))
        if (cleanCurrent == cleanRoot || !cleanCurrent.startsWith("$cleanRoot/")) {
            return crumbs
        }
        val relative = cleanCurrent.removePrefix("$cleanRoot/")
        var running = cleanRoot
        for (segment in relative.split('/').filter { it.isNotEmpty() }) {
            running = "$running/$segment"
            crumbs += BreadcrumbItem(label = segment, path = running)
        }
        return crumbs
    }

    fun parentPath(rootPath: String, currentPath: String): String? {
        val cleanRoot = normalizePath(rootPath)
        val cleanCurrent = normalizePath(currentPath)
        if (cleanCurrent == cleanRoot || !cleanCurrent.startsWith("$cleanRoot/")) return null
        val parent = cleanCurrent.substringBeforeLast('/')
        return if (parent.length < cleanRoot.length) cleanRoot else parent
    }

    fun validateFileName(rawName: String): String? {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return "Name cannot be empty"
        if (trimmed.length > 255) return "Name is too long"
        if (trimmed == "." || trimmed == "..") return "Invalid file name"
        if (trimmed.contains('/') || trimmed.contains('\\')) return "Name cannot contain slashes"
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return "Name contains invalid characters"
        return null
    }

    fun formatSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1_024L -> "$safe B"
            safe < 1_024L * 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            safe < 1_024L * 1_024L * 1_024L -> String.format(Locale.US, "%.1f MB", safe / (1_024.0 * 1_024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1_024.0 * 1_024.0 * 1_024.0))
        }
    }

    fun formatFreeSpace(summary: StorageSummary): String =
        "${formatSize(summary.availableBytes)} free of ${formatSize(summary.totalBytes)}"

    fun formatDate(epochMs: Long): String {
        if (epochMs <= 0L) return "Unknown date"
        val formatter = SimpleDateFormat("MMM d, yyyy", Locale.US)
        return formatter.format(Date(epochMs))
    }

    fun formatDateTime(epochMs: Long): String {
        if (epochMs <= 0L) return "Unknown date"
        val formatter = SimpleDateFormat("MMM d, yyyy 'at' h:mm a", Locale.US)
        return formatter.format(Date(epochMs))
    }
}

sealed interface ParsedFilesIntent {
    data class ViewDocument(val uriString: String, val mimeType: String?) : ParsedFilesIntent
    data object OpenDocumentPicker : ParsedFilesIntent
}

object FilesScanContract {
    const val ACTION_SCAN_DOCUMENT = "ai.alphacompute.action.SCAN_DOCUMENT"
    const val NATIVE_CAMERA_PACKAGE = "ai.alphacompute.native.camera"
}

object FilesIntentParser {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_OPEN_DOCUMENT = "android.intent.action.OPEN_DOCUMENT"

    fun parse(action: String?, dataUri: String?, mimeType: String?): ParsedFilesIntent? {
        return when (action) {
            ACTION_OPEN_DOCUMENT -> ParsedFilesIntent.OpenDocumentPicker
            ACTION_VIEW -> {
                val uri = dataUri?.trim().orEmpty()
                if (uri.isEmpty()) null else ParsedFilesIntent.ViewDocument(uri, mimeType)
            }
            else -> null
        }
    }
}

internal fun pdfPreviewSize(width: Int, height: Int, maxWidth: Int): Pair<Int, Int> {
    require(width > 0 && height > 0 && maxWidth > 0)
    val scale = minOf(3.0, maxWidth.toDouble() / width, 2880.0 / maxOf(width, height))
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

class FilesStore(
    initialState: FilesUiState = FilesUiState(),
    private val clearPreviewBitmap: () -> Unit = {},
) {
    private var previewJob: Job? = null
    private val _uiState = MutableStateFlow(initialState)
    val uiState: StateFlow<FilesUiState> = _uiState.asStateFlow()

    fun setRootPath(rootPath: String) {
        val clean = FilesOrganizer.normalizePath(rootPath)
        _uiState.update { state ->
            val keepCurrent = state.currentDirectoryPath.startsWith(clean)
            state.copy(
                rootPath = clean,
                currentDirectoryPath = if (keepCurrent) state.currentDirectoryPath else clean,
            )
        }
    }

    fun setPermissions(hasAllFiles: Boolean, media: Set<FilesSection>, reselected: Boolean): Boolean {
        val state = uiState.value
        if (state.hasAllFilesAccess == hasAllFiles && state.mediaSections == media && !reselected) return false
        closePreview()
        _uiState.value = FilesUiState(
            rootPath = state.rootPath,
            currentDirectoryPath = state.rootPath,
            isOpenDocumentMode = state.isOpenDocumentMode,
            isHomeScreen = !state.isOpenDocumentMode,
            hasAllFilesAccess = hasAllFiles,
            mediaSections = media,
            sortField = state.sortField,
            sortDirection = state.sortDirection,
            layoutMode = state.layoutMode,
        )
        return true
    }

    fun setStorageSummary(summary: StorageSummary?) {
        _uiState.update { it.copy(storageSummary = summary) }
    }

    fun setLoading(loading: Boolean) {
        _uiState.update { it.copy(isLoading = loading) }
    }

    fun setOpenDocumentMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                isOpenDocumentMode = enabled,
                isHomeScreen = if (enabled) false else it.isHomeScreen,
            )
        }
    }

    fun applyHomeOverview(overview: FilesHomeOverview) {
        _uiState.update {
            it.copy(
                categoryCounts = overview.categoryCounts,
                trashCount = overview.trashCount,
                recentFiles = overview.recentFiles,
            )
        }
    }

    fun returnToHome() {
        _uiState.update {
            it.copy(
                isHomeScreen = true,
                searchQuery = "",
                selectedInfoEntry = null,
                statusMessage = null,
            )
        }
    }

    fun openNewFolderFromHome() {
        _uiState.update { state ->
            state.copy(
                section = FilesSection.BROWSE,
                isHomeScreen = false,
                currentDirectoryPath = state.rootPath,
                searchQuery = "",
                selectedInfoEntry = null,
                isNewFolderDialogOpen = true,
            )
        }
    }

    fun selectSection(section: FilesSection) {
        _uiState.update { state ->
            state.copy(
                section = section,
                isHomeScreen = false,
                selectedInfoEntry = null,
                statusMessage = null,
            )
        }
    }

    fun navigateToDirectory(path: String) {
        val clean = FilesOrganizer.normalizePath(path)
        _uiState.update {
            it.copy(
                section = FilesSection.BROWSE,
                isHomeScreen = false,
                currentDirectoryPath = clean,
                searchQuery = "",
                selectedInfoEntry = null,
                statusMessage = null,
            )
        }
    }

    fun navigateUp(): Boolean {
        val state = _uiState.value
        if (state.section != FilesSection.BROWSE) return false
        val parent = FilesOrganizer.parentPath(state.rootPath, state.currentDirectoryPath) ?: return false
        navigateToDirectory(parent)
        return true
    }

    fun replaceEntries(entries: List<FileEntry>) {
        _uiState.update { it.copy(entries = entries, isLoading = false) }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectSort(field: FileSortField) {
        _uiState.update { state ->
            if (state.sortField == field) {
                state.copy(sortDirection = state.sortDirection.flipped())
            } else {
                val defaultDir = if (field == FileSortField.NAME) SortDirection.ASC else SortDirection.DESC
                state.copy(sortField = field, sortDirection = defaultDir)
            }
        }
    }

    fun setSort(field: FileSortField, direction: SortDirection) {
        _uiState.update { it.copy(sortField = field, sortDirection = direction) }
    }

    fun toggleLayoutMode() {
        _uiState.update { state ->
            state.copy(
                layoutMode = if (state.layoutMode == FilesLayoutMode.LIST) {
                    FilesLayoutMode.GRID
                } else {
                    FilesLayoutMode.LIST
                },
            )
        }
    }

    fun openInfo(entry: FileEntry) {
        _uiState.update { it.copy(selectedInfoEntry = entry) }
    }

    fun closeInfo() {
        _uiState.update { it.copy(selectedInfoEntry = null) }
    }

    fun openRenameDialog(entry: FileEntry) {
        _uiState.update { it.copy(selectedInfoEntry = null, renameTarget = entry) }
    }

    fun closeRenameDialog() {
        _uiState.update { it.copy(renameTarget = null) }
    }

    fun openDeleteDialog(entry: FileEntry) {
        _uiState.update { it.copy(selectedInfoEntry = null, deleteTarget = entry) }
    }

    fun closeDeleteDialog() {
        _uiState.update { it.copy(deleteTarget = null) }
    }

    fun setNewFolderDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isNewFolderDialogOpen = open) }
    }

    internal fun loadPreview(
        scope: CoroutineScope,
        entry: FileEntry,
        load: suspend () -> QuickPreviewState,
    ) {
        previewJob?.cancel()
        clearPreviewBitmap()
        setPreviewState(QuickPreviewState.Loading(entry))
        previewJob = scope.launch {
            val result = load()
            ensureActive()
            setPreviewState(result)
        }
    }

    internal fun setPreviewState(preview: QuickPreviewState) {
        _uiState.update { it.copy(previewState = preview, selectedInfoEntry = null) }
    }

    fun closePreview() {
        previewJob?.cancel()
        previewJob = null
        clearPreviewBitmap()
        _uiState.update { it.copy(previewState = null) }
    }

    fun removeEntry(entryId: String) {
        if (_uiState.value.previewState?.entry?.id == entryId) closePreview()
        _uiState.update { state ->
            state.copy(
                entries = state.entries.filterNot { it.id == entryId },
                deleteTarget = null,
                selectedInfoEntry = state.selectedInfoEntry?.takeUnless { it.id == entryId },
                statusMessage = null,
            )
        }
    }

    fun applyRenamedEntry(oldId: String, updated: FileEntry) {
        if (_uiState.value.previewState?.entry?.id == oldId) closePreview()
        _uiState.update { state ->
            state.copy(
                entries = state.entries.map { if (it.id == oldId) updated else it },
                renameTarget = null,
                selectedInfoEntry = if (state.selectedInfoEntry?.id == oldId) updated else state.selectedInfoEntry,
                statusMessage = null,
            )
        }
    }

    fun setStatusMessage(message: String?) {
        _uiState.update { it.copy(statusMessage = message) }
    }
}

object FilesContextBuilder {
    fun fromState(state: FilesUiState): ForegroundContextSnapshot {
        val preview = state.previewState
        if (preview != null) {
            return ForegroundContextSnapshot(
                view = "files",
                route = "/files/preview/${preview.entry.name}",
                screen = "preview",
                focusedEntityId = preview.entry.displayLocation,
                summary = "Previewing ${preview.entry.name} (${preview.entry.kind.label})",
                sensitive = false,
                metadata = mapOf(
                    "mimeType" to preview.entry.mimeType,
                    "kind" to preview.entry.kind.label,
                    "sizeBytes" to preview.entry.sizeBytes.toString(),
                ),
            )
        }
        val info = state.selectedInfoEntry
        if (info != null) {
            return ForegroundContextSnapshot(
                view = "files",
                route = "/files/info/${info.name}",
                screen = "info",
                focusedEntityId = info.displayLocation,
                summary = "${info.name} (${FilesOrganizer.formatSize(info.sizeBytes)})",
                sensitive = false,
                metadata = mapOf(
                    "kind" to info.kind.label,
                    "mimeType" to info.mimeType,
                ),
            )
        }
        if (state.needsPermissionGate) {
            return ForegroundContextSnapshot(
                view = "files", route = "/files/access", screen = "access",
                focusedEntityId = null, summary = "Choose file access", sensitive = true,
                metadata = emptyMap(),
            )
        }
        val route = if (state.section == FilesSection.BROWSE) {
            "/files/browse/${state.breadcrumbs.lastOrNull()?.label.orEmpty()}"
        } else {
            "/files/${state.section.wireId}"
        }
        val visible = state.visibleEntries
        val visibleItems = visible.take(15).map { entry ->
            if (entry.isDirectory) "${entry.name}/" else entry.name
        }
        val overflowCount = (visible.size - visibleItems.size).coerceAtLeast(0)
        val summaryText = if (visibleItems.isEmpty()) {
            "${visible.size} items in ${state.section.label}"
        } else {
            val suffix = if (overflowCount > 0) " (+$overflowCount more)" else ""
            "${visible.size} items in ${state.section.label}: ${visibleItems.joinToString(", ")}$suffix"
        }
        return ForegroundContextSnapshot(
            view = "files",
            route = route,
            screen = state.section.wireId,
            focusedEntityId = if (state.section == FilesSection.BROWSE) state.currentDirectoryPath else null,
            summary = summaryText,
            sensitive = false,
            metadata = buildMap {
                put("section", state.section.wireId)
                put("sortField", state.sortField.wireId)
                put("itemCount", visible.size.toString())
                put("searchActive", state.searchQuery.isNotBlank().toString())
                put("openDocumentMode", state.isOpenDocumentMode.toString())
                if (visibleItems.isNotEmpty()) {
                    put("visibleItems", visibleItems.joinToString("\n"))
                }
            },
        )
    }
}

object FilesAgentOpenHandler {
    fun apply(
        store: FilesStore,
        verified: VerifiedAgentOpen,
        onLaunchDocumentScan: () -> Boolean = { false },
        onOpenEntry: ((FileEntry) -> Boolean)? = null,
        onCreateFolder: ((String) -> Boolean)? = null,
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "files")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val first = target.firstSegment()?.lowercase(Locale.ROOT)
        if (first == "scan" || first == "scanner") {
            store.closePreview()
            store.closeInfo()
            val launched = onLaunchDocumentScan()
            verified.reply(
                launched,
                """{"view":"files","action":"scan"}""",
                if (launched) null else AlphaAgentOpenContract.FAIL_NOT_READY,
            )
            return launched
        }
        if (first == "open") {
            val rawPath = target.queryOrPayload("path")
            val shownIndex = target.queryOrPayload("shown")?.toIntOrNull()
            val entries = store.uiState.value.visibleEntries
            val match = when {
                !rawPath.isNullOrBlank() -> entries.firstOrNull { entry ->
                    entry.path?.equals(rawPath, ignoreCase = true) == true ||
                        entry.name.equals(rawPath, ignoreCase = true) ||
                        entry.displayLocation.equals(rawPath, ignoreCase = true)
                }
                shownIndex != null && shownIndex in 1..entries.size -> entries[shownIndex - 1]
                else -> null
            }
            if (match == null) {
                verified.reply(false, null, "NotFound")
                return false
            }
            val opened = onOpenEntry?.invoke(match) ?: run {
                store.openInfo(match)
                true
            }
            verified.reply(
                opened,
                """{"view":"files","action":"open","name":"${BinderJsonCodec.escape(match.name)}"}""",
                if (opened) null else AlphaAgentOpenContract.FAIL_NOT_READY,
            )
            return opened
        }
        if (first == "mkdir") {
            val prepared = prepareMkdir(
                store = store,
                rawName = target.queryOrPayload("name"),
                rawParent = target.queryOrPayload("parent"),
                verified = verified,
            ) ?: return false
            val created = onCreateFolder?.invoke(prepared.folderName) ?: false
            verified.reply(
                created,
                """{"view":"files","action":"mkdir","name":"${BinderJsonCodec.escape(prepared.folderName)}"}""",
                if (created) null else AlphaAgentOpenContract.FAIL_NOT_READY,
            )
            return created
        }
        val routeSection = FilesSection.fromWire(first)
            ?: FilesSection.fromWire(target.queryOrPayload("section", "category", "kind"))
        routeSection?.let { section ->
            store.closePreview()
            store.closeInfo()
            store.selectSection(section)
        }
        target.queryOrPayload("sort")?.let { rawSort ->
            FileSortField.fromWire(rawSort)?.let { sort ->
                store.selectSort(sort)
            }
        }
        target.queryOrPayload("search", "q")?.let { query ->
            if (store.uiState.value.isHomeScreen) {
                store.selectSection(store.uiState.value.section)
            }
            store.updateSearch(query)
        }
        val current = store.uiState.value
        val resultJson =
            """{"view":"files","section":"${BinderJsonCodec.escape(current.section.wireId)}","count":${current.visibleEntries.size}}"""
        verified.reply(true, resultJson, null)
        return true
    }

    internal data class PreparedMkdir(
        val parentPath: String,
        val folderName: String,
    )

    internal suspend fun applyMkdir(
        store: FilesStore,
        verified: VerifiedAgentOpen,
        createFolder: suspend (parentPath: String, folderName: String) -> Boolean,
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "files")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        if (target.firstSegment()?.lowercase(Locale.ROOT) != "mkdir") {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val prepared = prepareMkdir(
            store = store,
            rawName = target.queryOrPayload("name"),
            rawParent = target.queryOrPayload("parent"),
            verified = verified,
        ) ?: return false
        val created = try {
            createFolder(prepared.parentPath, prepared.folderName)
        } catch (e: kotlinx.coroutines.CancellationException) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            throw e
        } catch (_: Throwable) {
            false
        }
        verified.reply(
            created,
            """{"view":"files","action":"mkdir","name":"${BinderJsonCodec.escape(prepared.folderName)}"}""",
            if (created) null else AlphaAgentOpenContract.FAIL_NOT_READY,
        )
        return created
    }

    private fun prepareMkdir(
        store: FilesStore,
        rawName: String?,
        rawParent: String?,
        verified: VerifiedAgentOpen,
    ): PreparedMkdir? {
        val folderName = rawName?.trim()
        if (folderName.isNullOrEmpty() || folderName.contains("/") || folderName.contains("\\") || folderName.contains("..")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return null
        }
        val trimmedParent = rawParent?.trim()
        if (!trimmedParent.isNullOrEmpty()) {
            if (trimmedParent.contains("..")) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return null
            }
            val root = FilesOrganizer.normalizePath(store.uiState.value.rootPath)
            val resolvedParent = FilesOrganizer.normalizePath(
                if (trimmedParent.startsWith("/")) {
                    trimmedParent
                } else {
                    "$root/${trimmedParent.trimStart('/')}"
                },
            )
            if (resolvedParent != root && !resolvedParent.startsWith("$root/")) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return null
            }
            store.navigateToDirectory(resolvedParent)
        }
        return PreparedMkdir(
            parentPath = store.uiState.value.currentDirectoryPath,
            folderName = folderName,
        )
    }
}
