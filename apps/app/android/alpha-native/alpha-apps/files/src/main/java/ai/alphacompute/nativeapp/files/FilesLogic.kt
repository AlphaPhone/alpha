package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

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
    val trashOrigin: String? = null,
    val trashRevision: String? = null,
    internal val previewIdentity: FilesEntryIdentity? = null,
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
        internal val fromListing: Boolean = false,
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

enum class FilesMenu { LIBRARY, PREVIEW }

enum class FilesSelectionOperation { MOVE, COPY, DELETE }

// spec/app/files/index.md, "Story: Change my files"
sealed class FilesNameDraft(val name: String, internal val title: String, internal val fieldLabel: String) {
    internal val group = FilesControlGroup()
    internal abstract fun edited(name: String): FilesNameDraft
}

class NewFolderDraft(name: String = "") : FilesNameDraft(name, FILES_NEW_FOLDER_LABEL, FILES_FOLDER_NAME_LABEL) {
    override fun edited(name: String) = NewFolderDraft(name)
}

internal class RenameListing(state: FilesUiState) {
    private val home = state.atHome
    private val section = state.section
    private val root = state.rootPath
    private val directory = state.currentDirectoryPath
    private val rows = if (home) state.recentFiles else state.entries
    private val preview = state.previewState

    fun matches(state: FilesUiState) = state.atHome == home && state.section == section && state.rootPath == root &&
        state.currentDirectoryPath == directory && state.listing == FilesListing.READY &&
        rows === (if (home) state.recentFiles else state.entries) && state.previewState === preview

    companion object {
        fun capture(state: FilesUiState, entry: FileEntry): RenameListing? {
            if (state.isOpenDocumentMode || !state.hasAllFilesAccess || !entry.canWrite ||
                state.listing != FilesListing.READY || state.section == FilesSection.TRASH
            ) return null
            val preview = state.previewState
            if (preview == null) {
                if (state.selectedInfoEntry !== entry) return null
            } else {
                val source = when (preview) {
                    is QuickPreviewState.Image -> FilesRow.IMAGE
                    is QuickPreviewState.Pdf -> FilesRow.PDF
                    else -> return null
                }
                if (state.section != FilesSection.BROWSE || state.isHomeScreen || preview.entry !== entry ||
                    FilesRow.forEntry(entry) != source || entry.path == null ||
                    FilesOrganizer.parentPath(state.rootPath, entry.path) != state.currentDirectoryPath
                ) return null
            }
            return if (state.selectionEntries.any { it === entry }) RenameListing(state) else null
        }
    }
}

internal class RenameDraft(val entry: FileEntry, val listing: RenameListing?, name: String = entry.name) :
    FilesNameDraft(name, FILES_RENAME_LABEL, FILES_NAME_LABEL) {
    override fun edited(name: String) = RenameDraft(entry, listing, name)

    // spec/app/files/preview.md, "Rename, Move to and Move to Trash act on the storage-backed preview still showing"
    internal fun renamedPreview(shown: FilesUiState, updated: FileEntry): QuickPreviewState? {
        val page = shown.previewState ?: return null
        val source = FilesRow.forEntry(entry) ?: return null
        if (page.entry !== entry || listing?.matches(shown) != true || !shown.hasAllFilesAccess ||
            shown.isOpenDocumentMode || updated.name != name.trim() ||
            updated.path != "${shown.currentDirectoryPath}/${updated.name}" || FilesRow.forEntry(updated) != source
        ) return null
        val old = entry.previewIdentity ?: return null
        val next = updated.previewIdentity ?: return null
        // Rename may advance ctime, but a different inode or content revision must never inherit the bitmap.
        if (old.copy(changed = next.changed, changedNs = next.changedNs) != next) return null
        return when (page) {
            is QuickPreviewState.Pdf -> page.copy(entry = updated)
            is QuickPreviewState.Image -> page.copy(entry = updated)
            else -> null
        }
    }
}

enum class FilesListing { READY, LOADING, UNAVAILABLE }

/** What a search found, and whether it reached every file. */
class FilesFound(val entries: List<FileEntry>, val complete: Boolean)

/** A status line, with the Trash mark its Undo brings back. */
data class FilesStatus(val message: String, val undoTrashId: String? = null)

/** The rows last shown, kept while the listing, filter and sort they came from stay the same. */
private class VisibleRows(state: FilesUiState) {
    private val entries = state.entries
    private val kind = state.kindFilter
    private val query = state.searchQuery
    private val field = state.sortField
    private val direction = state.sortDirection
    val rows = FilesOrganizer.filterAndSort(
        entries = if (kind == null) entries else entries.filter { it.kind == kind },
        query = query,
        sortField = field,
        sortDirection = direction,
    )

    fun showsWhat(state: FilesUiState) = state.entries === entries && state.kindFilter == kind &&
        state.searchQuery == query && state.sortField == field && state.sortDirection == direction

    companion object {
        @Volatile var last: VisibleRows? = null
    }
}

data class FilesUiState(
    val section: FilesSection = FilesSection.RECENTS,
    val rootPath: String = "/storage/emulated/0",
    val currentDirectoryPath: String = "/storage/emulated/0",
    val entries: List<FileEntry> = emptyList(),
    val searchQuery: String = "",
    val filterOpen: Boolean = false,
    val kindFilter: FileKind? = null,
    val menu: FilesMenu? = null,
    val sortField: FileSortField = FileSortField.DATE,
    val sortDirection: SortDirection = SortDirection.DESC,
    val selection: Set<FileEntry>? = null,
    val selectionOperation: FilesSelectionOperation? = null,
    val selectedInfoEntry: FileEntry? = null,
    val nameDraft: FilesNameDraft? = null,
    val deleteTarget: FileEntry? = null,
    val trashAction: FilesTrashAction = FilesTrashAction.TRASH,
    val previewState: QuickPreviewState? = null,
    val isOpenDocumentMode: Boolean = false,
    val listing: FilesListing = FilesListing.READY,
    val complete: Boolean = true,
    val hasAllFilesAccess: Boolean = false,
    val mediaSections: Set<FilesSection> = emptySet(),
    val storageSummary: StorageSummary? = null,
    val status: FilesStatus? = null,
    val trashMarked: Set<String> = emptySet(),
    val reviewingErase: Boolean = false,
    val isHomeScreen: Boolean = true,
    val layoutMode: FilesLayoutMode = FilesLayoutMode.LIST,
    val categoryCounts: Map<FilesSection, Int> = emptyMap(),
    val trashCount: Int = 0,
    val recentFiles: List<FileEntry> = emptyList(),
    val resolvingDocument: Boolean = false,
) {
    val isLoading: Boolean
        get() = listing == FilesListing.LOADING

    val needsPermissionGate: Boolean
        get() = !hasAllFilesAccess && !isOpenDocumentMode && (isHomeScreen || section !in mediaSections)

    val atHome: Boolean
        get() = hasAllFilesAccess && isHomeScreen && !isOpenDocumentMode && searchQuery.isBlank()

    val showsFilter: Boolean
        get() = filterOpen || searchQuery.isNotEmpty()

    val statusMessage: String?
        get() = status?.message

    val undoTrashId: String?
        get() = status?.undoTrashId

    // spec/app/files/search.md, "A filter is looking, found nothing, found files, found nothing in what the phone could search, or could not finish"
    /** The folder a file search reads with its descendants, or null where the listing already holds every file. */
    internal val searchFolder: String?
        get() = when {
            searchQuery.isBlank() && kindFilter == null -> null
            section == FilesSection.BROWSE -> currentDirectoryPath
            section == FilesSection.RECENTS && hasAllFilesAccess && !isOpenDocumentMode -> rootPath
            else -> null
        }

    val newFolderDraft: NewFolderDraft?
        get() = nameDraft as? NewFolderDraft

    val hasOwnerDialog: Boolean
        get() = nameDraft != null || deleteTarget != null || selectionOperation != null || reviewingErase

    val visibleEntries: List<FileEntry>
        get() = (VisibleRows.last?.takeIf { it.showsWhat(this) } ?: VisibleRows(this).also { VisibleRows.last = it }).rows

    val selectionEntries: List<FileEntry>
        get() = if (atHome) recentFiles else visibleEntries

    internal val canChooseFiles: Boolean
        get() = !needsPermissionGate && !isOpenDocumentMode && !hasOwnerDialog && selectedInfoEntry == null &&
            !resolvingDocument && previewState == null && section != FilesSection.TRASH && listing == FilesListing.READY

    internal val retainSelectionOnResume: Boolean
        get() = hasAllFilesAccess && listing == FilesListing.READY && !isOpenDocumentMode &&
            (selection != null || deleteTarget != null)

    internal val canStartSelection: Boolean
        get() = canChooseFiles && selection == null && selectionEntries.isNotEmpty()

    internal val canSelectAll: Boolean
        get() = selection != null && canChooseFiles && menu == null && !atHome && section == FilesSection.BROWSE &&
            !showsFilter && kindFilter == null && entries.isNotEmpty() && selection.size < entries.size

    val breadcrumbs: List<BreadcrumbItem>
        get() = FilesOrganizer.buildBreadcrumbs(rootPath, currentDirectoryPath)

    internal val canBrowseStorage: Boolean
        get() = hasAllFilesAccess && !isOpenDocumentMode && !isHomeScreen && selection == null && section == FilesSection.BROWSE &&
            menu == FilesMenu.LIBRARY && !hasOwnerDialog && previewState == null && selectedInfoEntry == null &&
            !showsFilter && kindFilter == null && listing == FilesListing.READY && storageSummary != null &&
            FilesOrganizer.parentPath(rootPath, currentDirectoryPath) != null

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
        val cleanQuery = query.trim()
        val filtered = entries.filter { it.name.contains(cleanQuery, ignoreCase = true) }
            .map { it to it.name.lowercase(Locale.ROOT) }
        val comparator = Comparator<Pair<FileEntry, String>> { (a, aName), (b, bName) ->
            if (a.isDirectory != b.isDirectory) {
                return@Comparator if (a.isDirectory) -1 else 1
            }
            val raw = when (sortField) {
                FileSortField.DATE -> a.lastModifiedMs.compareTo(b.lastModifiedMs)
                FileSortField.NAME -> aName.compareTo(bName)
                FileSortField.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
            }
            val directed = if (sortDirection == SortDirection.ASC) raw else -raw
            if (directed != 0) directed else aName.compareTo(bName)
        }
        return filtered.sortedWith(comparator).map { it.first }
    }

    fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return "/"
        return if (trimmed.length > 1) trimmed.trimEnd('/') else trimmed
    }

    fun buildBreadcrumbs(rootPath: String, currentPath: String): List<BreadcrumbItem> {
        val cleanRoot = normalizePath(rootPath)
        val cleanCurrent = normalizePath(currentPath)
        val crumbs = mutableListOf(BreadcrumbItem(label = FILES_INTERNAL_LABEL, path = cleanRoot))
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
    data object ViewDownloads : ParsedFilesIntent
}

object FilesScanContract {
    const val ACTION_SCAN_DOCUMENT = "ai.alphacompute.action.SCAN_DOCUMENT"
    const val NATIVE_CAMERA_PACKAGE = "ai.alphacompute.native.camera"
}

object FilesIntentParser {
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_OPEN_DOCUMENT = "android.intent.action.OPEN_DOCUMENT"
    const val ACTION_VIEW_DOWNLOADS = "android.intent.action.VIEW_DOWNLOADS"

    fun parse(action: String?, dataUri: String?, mimeType: String?): ParsedFilesIntent? {
        return when (action) {
            ACTION_OPEN_DOCUMENT -> ParsedFilesIntent.OpenDocumentPicker
            ACTION_VIEW_DOWNLOADS -> ParsedFilesIntent.ViewDownloads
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

// spec/app/files/index.md, "Arriving at a place reads it afresh with nothing selected, and the filter on is asked again there, only while Files is open and allowed"
internal fun FilesUiState.browsingPlace(): FilesUiState? {
    if (needsPermissionGate || isOpenDocumentMode) return null
    return FilesUiState(
        section = section,
        rootPath = rootPath,
        currentDirectoryPath = currentDirectoryPath,
        searchQuery = searchQuery,
        filterOpen = filterOpen,
        kindFilter = kindFilter,
        sortField = sortField,
        sortDirection = sortDirection,
        nameDraft = newFolderDraft?.let { NewFolderDraft(it.name) },
        hasAllFilesAccess = hasAllFilesAccess,
        mediaSections = mediaSections,
        isHomeScreen = isHomeScreen,
        layoutMode = layoutMode,
        listing = FilesListing.LOADING,
    )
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
                selection = state.selection.takeIf { clean == state.rootPath },
                selectionOperation = state.selectionOperation.takeIf { clean == state.rootPath },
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
        _uiState.update { if (it.retainSelectionOnResume) it else it.copy(storageSummary = summary) }
    }

    fun beginSelection(): Boolean {
        val state = _uiState.value
        if (state.menu != FilesMenu.LIBRARY || !state.canStartSelection) return false
        return _uiState.compareAndSet(state, state.copy(menu = null, selection = emptySet()))
    }

    fun toggleSelection(entry: FileEntry): Boolean {
        val state = _uiState.value
        if (!state.canChooseFiles || state.menu != null || state.selectionEntries.none { it === entry }) return false
        val selected = state.selection.orEmpty()
        val next = if (entry in selected) selected - entry else selected + entry
        return _uiState.compareAndSet(state, state.copy(selection = next))
    }

    fun selectAll(): Boolean {
        val state = _uiState.value
        if (!state.canSelectAll) return false
        return _uiState.compareAndSet(state, state.copy(selection = state.entries.toSet()))
    }

    fun cancelSelection(): Boolean {
        val state = _uiState.value
        if (state.selection == null || state.hasOwnerDialog || state.selectedInfoEntry != null) return false
        return _uiState.compareAndSet(state, state.copy(selection = null, selectionOperation = null))
    }

    fun startSelectionOperation(shown: FilesUiState, operation: FilesSelectionOperation): Boolean {
        if (_uiState.value !== shown || !shown.canChooseFiles || shown.menu != null || !shown.hasAllFilesAccess) return false
        val picked = shown.selection?.takeIf { it.isNotEmpty() } ?: return false
        val rows = shown.selectionEntries.associateBy { it.id }
        if (picked.any { rows[it.id] !== it || it.path.isNullOrBlank() }) return false
        if (operation == FilesSelectionOperation.MOVE && picked.any { !it.canWrite }) return false
        if (operation == FilesSelectionOperation.DELETE && !FilesTrashActions.eligible(shown)) return false
        return _uiState.compareAndSet(shown, shown.copy(selectionOperation = operation, trashAction = FilesTrashAction.TRASH, status = null))
    }

    fun closeSelectionOperation(shown: FilesUiState, problem: String? = null) {
        if (_uiState.value !== shown || shown.selectionOperation == null) return
        _uiState.value = shown.copy(selectionOperation = null, status = problem?.let { FilesStatus(it) })
    }

    internal fun dismissTrash(shown: FilesUiState, problem: String? = null) {
        if (_uiState.value !== shown || !shown.reviewingTrash) return
        _uiState.value = shown.copy(
            selectionOperation = null, deleteTarget = null, trashAction = FilesTrashAction.TRASH, status = problem?.let { FilesStatus(it) },
        )
    }

    fun leaveSelection() {
        _uiState.update { state ->
            if (state.selection == null && state.deleteTarget == null) state
            else state.copy(
                selection = null, selectionOperation = null, selectedInfoEntry = null, nameDraft = state.newFolderDraft,
                deleteTarget = null, trashAction = FilesTrashAction.TRASH,
            )
        }
    }

    fun setLoading(loading: Boolean) {
        if (loading) retireListedText()
        _uiState.update {
            it.copy(
                listing = if (loading) FilesListing.LOADING else FilesListing.READY,
                selection = null, selectionOperation = null,
                trashMarked = emptySet(),
                reviewingErase = false,
            )
        }
    }

    fun setOpenDocumentMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                selection = null, selectionOperation = null,
                isOpenDocumentMode = enabled,
                isHomeScreen = if (enabled) false else it.isHomeScreen,
                menu = null,
            )
        }
    }

    fun applyHomeOverview(overview: FilesHomeOverview) {
        _uiState.update {
            if (it.hasOwnerDialog) return@update it
            it.copy(
                categoryCounts = overview.categoryCounts,
                trashCount = overview.trashCount,
                recentFiles = overview.recentFiles,
                selection = if (it.atHome && it.recentFiles !== overview.recentFiles) null else it.selection,
                selectionOperation = if (it.atHome && it.recentFiles !== overview.recentFiles) null else it.selectionOperation,
            )
        }
    }

    private fun FilesUiState.home() = copy(
        selection = null, selectionOperation = null,
        isHomeScreen = true,
        section = FilesSection.RECENTS,
        trashMarked = emptySet(),
        reviewingErase = false,
        currentDirectoryPath = rootPath,
        entries = emptyList(),
        searchQuery = "",
        filterOpen = false,
        kindFilter = null,
        menu = null,
        selectedInfoEntry = null,
        listing = FilesListing.READY,
        status = null,
    )

    fun returnToHome() {
        _uiState.update { it.home() }
    }

    internal fun browseStorage(from: FilesUiState): Boolean {
        if (from !== uiState.value || !from.canBrowseStorage) return false
        returnToHome()
        return true
    }

    fun openNewFolderFromHome() {
        _uiState.update { state ->
            state.copy(
                section = FilesSection.BROWSE,
                isHomeScreen = false,
                currentDirectoryPath = state.rootPath,
                searchQuery = "",
                filterOpen = false,
                kindFilter = null,
                selection = null, selectionOperation = null,
                menu = null,
                selectedInfoEntry = null,
                nameDraft = NewFolderDraft(),
            )
        }
    }

    fun selectSection(section: FilesSection) {
        _uiState.update { state ->
            state.copy(
                section = section,
                entries = if (section == FilesSection.TRASH || state.section == FilesSection.TRASH) emptyList() else state.entries,
                reviewingErase = false,
                trashMarked = emptySet(),
                isHomeScreen = false,
                currentDirectoryPath = if (section == FilesSection.BROWSE) state.rootPath else state.currentDirectoryPath,
                filterOpen = state.searchQuery.isNotEmpty(),
                kindFilter = null,
                selection = null, selectionOperation = null,
                menu = null,
                selectedInfoEntry = null,
                status = null,
            )
        }
    }

    fun navigateToDirectory(path: String) {
        val clean = FilesOrganizer.normalizePath(path)
        _uiState.update {
            it.copy(
                section = FilesSection.BROWSE,
                entries = if (it.section == FilesSection.TRASH) emptyList() else it.entries,
                reviewingErase = false,
                trashMarked = emptySet(),
                isHomeScreen = false,
                currentDirectoryPath = clean,
                searchQuery = "",
                filterOpen = false,
                kindFilter = null,
                selection = null, selectionOperation = null,
                menu = null,
                selectedInfoEntry = null,
                status = null,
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

    fun replaceEntries(entries: List<FileEntry>, complete: Boolean = true) {
        retireListedText()
        _uiState.update {
            it.copy(entries = entries, complete = complete, listing = FilesListing.READY, selection = null, selectionOperation = null,
                trashMarked = emptySet(), reviewingErase = false)
        }
    }

    // spec/app/files/trash.md, "The owner is shown what will be erased, one item, the marked items or everything listed, and a change to the list voids the confirmation"
    fun markTrash(shown: FilesUiState, marks: Set<String>) {
        if (shown.section != FilesSection.TRASH || shown.listing != FilesListing.READY || shown.hasOwnerDialog ||
            shown.selectedInfoEntry != null || shown.previewState != null ||
            !shown.hasAllFilesAccess || shown.isOpenDocumentMode || shown.visibleEntries.count { it.trashOrigin != null && it.id in marks } != marks.size
        ) return
        if (uiState.value === shown) _uiState.value = shown.copy(trashMarked = marks)
    }

    fun reviewErase(shown: FilesUiState, open: Boolean) {
        if (open && (shown.trashMarked.isEmpty() || shown.section != FilesSection.TRASH || shown.hasOwnerDialog ||
                shown.selectedInfoEntry != null || shown.previewState != null ||
                shown.listing != FilesListing.READY || !shown.hasAllFilesAccess ||
                shown.visibleEntries.count { it.trashOrigin != null && it.id in shown.trashMarked } != shown.trashMarked.size)
        ) return
        if (uiState.value === shown) _uiState.value = shown.copy(reviewingErase = open)
    }

    // spec/app/files/index.md, "The place showing is read again when asked, and only its newest answer is taken; a folder that no longer exists brings the owner back to the top and says so, never that the storage is unavailable"
    internal fun finishListing(start: FilesUiState, result: Result<List<FileEntry>>, complete: Boolean = true): FilesUiState? {
        val current = uiState.value
        if (!current.isLoading || current.section != start.section || current.isHomeScreen != start.isHomeScreen ||
            current.currentDirectoryPath != start.currentDirectoryPath || current.rootPath != start.rootPath
        ) return null
        if (result.isSuccess) {
            replaceEntries(result.getOrThrow(), complete)
            return uiState.value.takeIf { current === start }
        }
        val gone = result.exceptionOrNull() is NoSuchFileException && current.section == FilesSection.BROWSE &&
            current.currentDirectoryPath != current.rootPath && !current.isOpenDocumentMode
        if (gone && current.previewState != null) closePreview()
        _uiState.value = if (gone) {
            uiState.value.home().copy(
                nameDraft = null,
                deleteTarget = null,
                status = FilesStatus("Folder no longer exists"),
            )
        } else {
            current.copy(
                entries = emptyList(),
                listing = FilesListing.UNAVAILABLE,
                selectedInfoEntry = null,
                nameDraft = current.newFolderDraft,
                deleteTarget = null,
            )
        }
        return null
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query, selection = null, selectionOperation = null, trashMarked = emptySet(), reviewingErase = false) }
    }

    fun openFilter() {
        _uiState.update { it.copy(filterOpen = true, menu = null, selection = null, selectionOperation = null) }
    }

    internal fun applyFilter(filter: FilesRequestedAction.Filter) {
        closePreview()
        closeInfo()
        if (filter.directory != null) navigateToDirectory(filter.directory) else selectSection(filter.section)
        _uiState.update {
            it.copy(searchQuery = filter.query, kindFilter = filter.kind,
                filterOpen = filter.query.isNotEmpty() || filter.kind != null,
                status = filter.kind?.let { kind -> FilesStatus("Showing only " + kind.label.lowercase(Locale.ROOT) + " items") })
        }
    }

    fun closeFilter() {
        _uiState.update { it.copy(searchQuery = "", filterOpen = false, kindFilter = null, selection = null, selectionOperation = null) }
    }

    fun setMenu(menu: FilesMenu?) {
        _uiState.update { it.copy(menu = menu) }
    }

    fun selectSort(field: FileSortField) {
        _uiState.update { state ->
            if (state.sortField == field) {
                state.copy(sortDirection = state.sortDirection.flipped(), menu = null)
            } else {
                val defaultDir = if (field == FileSortField.NAME) SortDirection.ASC else SortDirection.DESC
                state.copy(sortField = field, sortDirection = defaultDir, menu = null)
            }
        }
    }

    fun setSort(field: FileSortField, direction: SortDirection) {
        _uiState.update { it.copy(sortField = field, sortDirection = direction) }
    }

    fun toggleLayoutMode() {
        _uiState.update { state ->
            state.copy(
                menu = null,
                layoutMode = if (state.layoutMode == FilesLayoutMode.LIST) {
                    FilesLayoutMode.GRID
                } else {
                    FilesLayoutMode.LIST
                },
            )
        }
    }

    fun openInfo(entry: FileEntry) {
        _uiState.update { it.copy(selectedInfoEntry = entry, menu = null, status = null) }
    }

    fun closeInfo() {
        _uiState.update { it.copy(selectedInfoEntry = null) }
    }

    fun openRenameDialog(entry: FileEntry) {
        _uiState.update { state ->
            val draft = RenameDraft(entry, RenameListing.capture(state, entry))
            state.copy(selectedInfoEntry = null, menu = null, nameDraft = draft)
        }
    }

    fun dismissNameDraft(draft: FilesNameDraft): Boolean {
        val state = uiState.value
        return state.nameDraft === draft && _uiState.compareAndSet(state, state.copy(nameDraft = null))
    }

    fun openDeleteDialog(entry: FileEntry) {
        _uiState.update { state ->
            state.copy(
                selectedInfoEntry = null, menu = null, deleteTarget = entry, status = null,
                trashAction = if (state.section == FilesSection.TRASH) FilesTrashAction.ERASE else FilesTrashAction.TRASH,
            )
        }
    }

    internal fun openRestoreDialog(entry: FileEntry) {
        _uiState.update { state ->
            if (state.section != FilesSection.TRASH || state.selectedInfoEntry !== entry || !FilesTrashActions.canManage(entry) ||
                state.trashMarked.isNotEmpty() ||
                state.hasOwnerDialog || state.previewState != null || state.visibleEntries.none { it === entry }
            ) state else state.copy(
                selectedInfoEntry = null, menu = null, deleteTarget = entry, status = null, trashAction = FilesTrashAction.RESTORE,
            )
        }
    }

    fun closeDeleteDialog() {
        _uiState.update { it.copy(deleteTarget = null, trashAction = FilesTrashAction.TRASH) }
    }

    fun updateDraftName(name: String) {
        _uiState.update { state ->
            val draft = state.nameDraft
            if (draft == null || draft.name == name) state else state.copy(nameDraft = draft.edited(name))
        }
    }

    fun openNewFolderDialog() {
        _uiState.update { it.copy(nameDraft = it.nameDraft ?: NewFolderDraft(), menu = null) }
    }

    // spec/app/files/preview.md, "Story: Look at a file"
    internal fun resolveDocument(
        scope: CoroutineScope,
        resolve: suspend () -> FileEntry,
        show: (FileEntry) -> Unit,
    ) {
        closePreview()
        _uiState.update {
            it.copy(
                resolvingDocument = true, selectedInfoEntry = null, selection = null, selectionOperation = null,
                nameDraft = it.newFolderDraft, deleteTarget = null, trashAction = FilesTrashAction.TRASH,
                trashMarked = emptySet(), reviewingErase = false,
            )
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val entry = resolve()
            ensureActive()
            previewJob = null
            _uiState.update { it.copy(resolvingDocument = false) }
            show(entry)
        }
        previewJob = job
        job.start()
    }

    internal fun loadPreview(
        scope: CoroutineScope,
        entry: FileEntry,
        load: suspend () -> QuickPreviewState,
    ): Deferred<FilesUiState?> {
        previewJob?.cancel()
        clearPreviewBitmap()
        setPreviewState(QuickPreviewState.Loading(entry))
        val started = uiState.value
        return scope.async {
            val result = load()
            ensureActive()
            val unchanged = uiState.value === started
            setPreviewState(result)
            uiState.value.takeIf { unchanged && result !is QuickPreviewState.Error }
        }.also { previewJob = it }
    }

    internal fun setPreviewState(preview: QuickPreviewState) {
        _uiState.update { it.copy(previewState = preview, resolvingDocument = false, selectedInfoEntry = null, menu = null, selection = null, selectionOperation = null) }
    }

    private fun retireListedText() {
        if ((_uiState.value.previewState as? QuickPreviewState.Text)?.fromListing == true) closePreview()
    }

    fun closePreview() {
        previewJob?.cancel()
        previewJob = null
        clearPreviewBitmap()
        _uiState.update { it.copy(previewState = null, resolvingDocument = false, menu = null) }
    }

    fun removeEntry(entryId: String) {
        if (_uiState.value.previewState?.entry?.id == entryId) closePreview()
        _uiState.update { state ->
            state.copy(
                selection = null, selectionOperation = null,
                entries = state.entries.filterNot { it.id == entryId },
                recentFiles = state.recentFiles.filterNot { it.id == entryId },
                deleteTarget = null,
                selectedInfoEntry = state.selectedInfoEntry?.takeUnless { it.id == entryId },
                status = null,
            )
        }
    }

    internal suspend fun applyRenamedEntry(
        shown: FilesUiState,
        draft: RenameDraft,
        updated: FileEntry,
        current: () -> Boolean,
        readLocal: suspend (String) -> FileEntry?,
    ): Boolean {
        fun active() = uiState.value === shown && current()
        if (!active()) return false
        val retained = draft.renamedPreview(shown, updated)?.takeIf {
            try {
                readLocal(requireNotNull(updated.path)) == updated
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        if (!active()) return false
        if (retained == null && shown.previewState?.entry === draft.entry) closePreview()
        _uiState.update { state ->
            state.copy(
                selection = null, selectionOperation = null,
                entries = state.entries.map { if (it === draft.entry) updated else it },
                selectedInfoEntry = if (state.selectedInfoEntry === draft.entry) updated else state.selectedInfoEntry,
                previewState = retained ?: state.previewState,
                status = null,
            )
        }
        return true
    }

    fun setStatusMessage(message: String?, undoTrashId: String? = null) {
        _uiState.update { it.copy(status = message?.let { shown -> FilesStatus(shown, undoTrashId) }) }
    }

    // spec/app/files/index.md, "The owner opens a volume, a category, a listed folder, a step of the path, or goes back to the top; a category lists exactly the files of its kind"
    internal suspend fun confirmOpenedPlace(verified: VerifiedAgentOpen, visit: StateFlow<FilesVisit?>) {
        val place = uiState.value
        try {
            val listed = withTimeoutOrNull(4_000L) {
                visit.first { it != null }
                uiState.first { !it.isLoading }
            }
            if (listed?.listing == FilesListing.READY && listed.section == place.section &&
                listed.isHomeScreen == place.isHomeScreen && listed.currentDirectoryPath == place.currentDirectoryPath
            ) {
                verified.reply(true, openedReceipt(listed.section))
            }
        } finally {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_BROKEN)
        }
    }
}

object FilesContextBuilder {
    fun fromState(state: FilesUiState): ForegroundContextSnapshot {
        val screen = when {
            !state.hasAllFilesAccess || state.isOpenDocumentMode || state.hasOwnerDialog || state.resolvingDocument -> "protected"
            state.selectedInfoEntry != null -> "info"
            state.selection != null -> "selection"
            state.menu != null -> "tools"
            state.previewState != null -> "preview"
            state.atHome -> "home"
            else -> state.section.wireId
        }
        val listing = screen == state.section.wireId && state.listing == FilesListing.READY
        return ForegroundContextSnapshot(
            view = "files",
            route = "/files/$screen",
            screen = screen,
            sensitive = screen == "protected",
            summary = if (listing) state.section.label else "Files",
            metadata = if (listing) mapOf(
                "section" to state.section.wireId,
                "sortField" to state.sortField.wireId,
                "itemCount" to state.visibleEntries.size.toString(),
            ) else emptyMap(),
        )
    }
}

private fun openedReceipt(section: FilesSection) = """{"view":"files","section":"${BinderJsonCodec.escape(section.wireId)}"}"""

/**
 * Refuses a route or goes to its place, whose opening is reported by [FilesStore.confirmOpenedPlace] once it is listed.
 * A route that names no place only opens Files, and is reported at once.
 */
object FilesAgentOpenHandler {
    fun apply(
        store: FilesStore,
        verified: VerifiedAgentOpen,
        onLaunchDocumentScan: () -> Boolean = { false },
    ): Boolean {
        if (store.uiState.value.selection != null) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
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
        if (first == "open" || first == "mkdir") {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val routeSection = FilesSection.fromWire(first)
            ?: FilesSection.fromWire(target.queryOrPayload("section", "category", "kind"))
        routeSection?.let { section ->
            store.closePreview()
            store.closeInfo()
            if (section == FilesSection.BROWSE) {
                store.navigateToDirectory(store.uiState.value.rootPath)
            } else {
                store.selectSection(section)
            }
        }
        target.queryOrPayload("sort")?.let { rawSort ->
            FileSortField.fromWire(rawSort)?.let { sort ->
                store.selectSort(sort)
            }
        }
        val search = target.queryOrPayload("search", "q")
        if (search != null) {
            if (store.uiState.value.isHomeScreen) {
                store.selectSection(store.uiState.value.section)
            }
            store.updateSearch(search)
        }
        if (first == null && routeSection == null && search == null) {
            verified.reply(true, openedReceipt(store.uiState.value.section))
        }
        return true
    }
}
