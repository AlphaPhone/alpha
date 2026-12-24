package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderContextRegistryChannel
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

internal class FilesTask : ViewModel() {
    var place: FilesUiState? = null
}

class FilesActivity : ScreenActionActivity<FilesScreenFrame>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var transport: AlphaAgentTransport
    private val actions = FilesActionSource(this)
    private var requestedAction: Job? = null
    private var shareJob: Job? = null
    @Volatile private var pendingTrash: FilesTrashReview? = null
    private var operationBusy by mutableStateOf(false)
    private var trashReview by mutableStateOf<FilesTrashReview?>(null)
    private lateinit var thumbnailLoader: FilesThumbnailLoader
    private val task by viewModels<FilesTask>()
    private lateinit var store: FilesStore

    private val visit = MutableStateFlow<FilesVisit?>(null)
    private var displayedState: FilesUiState? = null
    private var displayedBitmap: Bitmap? = null
    private var drawnBitmap: Bitmap? = null
    private var drawnText: QuickPreviewState.Text? = null
    private val placements = ScreenPlacements(FilesControlGroup.MAIN) { currentScreen() }
    private val mounted = MutableStateFlow<FilesScreenFrame?>(null)
    private var listingJob: Deferred<FilesUiState?>? = null
    private var previewJob: Deferred<FilesUiState?>? = null
    private var pendingDocument: ParsedFilesIntent.ViewDocument? = null
    private val handlers = FilesScreenHandlers(
        selectSection = { section ->
            store.selectSection(section)
            refreshActiveListing()
        },
        openDirectory = { path ->
            store.navigateToDirectory(path)
            refreshActiveListing()
        },
        openFolder = ::handleEntryClick,
        reviewDelete = ::reviewDelete,
        browseStorage = { from ->
            isActivityResumed && visit.value != null && AlphaCrossAppIntents.isUnlocked(this) &&
                storageGranted() && store.browseStorage(from)
        },
        navigateBack = {
            if (store.navigateUp()) {
                refreshActiveListing()
            } else if (!store.uiState.value.isOpenDocumentMode) {
                store.returnToHome()
                refreshHomeOverview()
            }
        },
        refresh = {
            syncPermissions()
            refreshHomeOverview()
            refreshActiveListing()
        },
        search = ::search,
        closeFilter = ::closeFilter,
        readPreviewSource = { frame, path ->
            AndroidFilesRepository.requestedEntry(path)?.takeIf { filesFrame() === frame }
        },
        readListedText = { frame, entry ->
            AndroidFilesRepository.readListedText(entry)?.takeIf { filesFrame() === frame }
        },
        openPreview = ::openBuiltInPreview,
        closePreview = ::closePreview,
        stepPage = ::stepPdfPage,
        scanDocument = ::launchDocumentScanner,
        newFolder = {
            if (store.uiState.value.atHome) {
                store.openNewFolderFromHome()
                refreshActiveListing()
            } else {
                store.openNewFolderDialog()
            }
        },
    )

    private var previewBitmap by mutableStateOf<Bitmap?>(null)
    private var isActivityResumed by mutableStateOf(false)
    private var overviewJob: Job? = null

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        syncPermissions()
        refreshHomeOverview()
        refreshActiveListing()
    }

    private val safOpenDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (store.uiState.value.isOpenDocumentMode) {
                deliverOpenDocumentResult(uri)
            } else {
                openUriInFiles(uri, fallbackMimeType = null)
            }
        }
    }

    private val trashConsent = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val review = pendingTrash ?: return@registerForActivityResult
        if (result.resultCode != Activity.RESULT_OK || !review.matches(store.uiState.value)) {
            pendingTrash = null
            store.dismissTrash(review.shown)
            return@registerForActivityResult
        }
        operationBusy = true
        lifecycleScope.launch {
            try {
                val active = withTimeoutOrNull(3_000L) { visit.first { it != null } }
                fun authorized() = active != null && active === visit.value && pendingTrash === review &&
                    review.action == review.shown.trashAction && review.matches(store.uiState.value) &&
                    isActivityResumed && storageGranted() && AlphaCrossAppIntents.isUnlocked(this@FilesActivity)
                if (!authorized()) {
                    store.dismissTrash(review.shown)
                    return@launch
                }
                val verified = if (review.action == FilesTrashAction.TRASH) {
                    FilesTrashActions.verified(applicationContext, review)
                } else FilesTrashActions.finishConsent(applicationContext, review, ::authorized)
                if (authorized()) finishTrash(review, verified)
                else store.dismissTrash(review.shown)
            } finally {
                if (pendingTrash === review) pendingTrash = null
                operationBusy = false
            }
        }
    }

    private val scanDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val savedUri = result.data?.data
            store.selectSection(FilesSection.DOCUMENTS)
            refreshHomeOverview()
            refreshActiveListing()
            if (savedUri != null) {
                openUriInFiles(savedUri, fallbackMimeType = "application/pdf")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        lifecycleScope.launch {
            transport.ownerSession.collect { actions.syncOwner(it) }
        }
        contextPublisher = AlphaContextPublisher(
            "files", AndroidBinderContextRegistryChannel(applicationContext), clientTokenProvider = { actions },
        )
        thumbnailLoader = FilesThumbnailLoader(applicationContext)
        val root = FilesOrganizer.normalizePath(AndroidFilesRepository.externalRootPath())
        val place = task.place?.takeIf { it.rootPath == root && AlphaCrossAppIntents.isUnlocked(this) }
        task.place = null
        store = FilesStore(place ?: FilesUiState(rootPath = root, currentDirectoryPath = root)) {
            previewBitmap = null
            drawnBitmap = null
            drawnText = null
        }
        syncPermissions()
        if (place == null) handleIncomingIntent(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                FilesTransfer.ended.filterNotNull().collect(::reportTransfer)
            }
        }

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { FilesContextBuilder.fromState(uiState) }

                val top by visit.collectAsState()
                LaunchedEffect(isActivityResumed, top, contextSnapshot) {
                    if (isActivityResumed && top != null && top === visit.value) {
                        reportScreenContext(contextPublisher, contextSnapshot)
                        val renewMs = (contextSnapshot.leaseMs * 3 / 4).coerceAtLeast(1_000L)
                        while (isActivityResumed && top === visit.value) {
                            delay(renewMs)
                            if (isActivityResumed && top === visit.value) {
                                reportScreenContext(contextPublisher, contextSnapshot, force = true)
                            }
                        }
                    }
                }

                LaunchedEffect(uiState, top, isActivityResumed) {
                    trashReview = null
                    if (!uiState.reviewingTrash || top == null || !isActivityResumed || pendingTrash != null) return@LaunchedEffect
                    val review = FilesTrashActions.prepare(applicationContext, uiState, uiState.trashAction) {
                        store.uiState.value === uiState && top === visit.value && isActivityResumed &&
                            storageGranted() && AlphaCrossAppIntents.isUnlocked(this@FilesActivity)
                    }
                    if (store.uiState.value !== uiState || top !== visit.value) return@LaunchedEffect
                    if (review == null || (uiState.deleteTarget != null && review.journal.isNotEmpty() &&
                        review.journal.singleOrNull() != binReview)) {
                        val message = when (uiState.trashAction) {
                            FilesTrashAction.RESTORE -> "Can't restore this item. Check its original folder."
                            FilesTrashAction.ERASE -> "This item is no longer available in Trash"
                            FilesTrashAction.TRASH -> "Can't move this selection to Trash"
                        }
                        store.dismissTrash(uiState, message)
                    } else trashReview = review
                }

                BackHandler(
                    enabled = uiState.resolvingDocument || uiState.selection != null || uiState.previewState != null ||
                        uiState.selectedInfoEntry != null ||
                        uiState.showsFilter ||
                        uiState.canNavigateUp ||
                        (!uiState.isHomeScreen && !uiState.isOpenDocumentMode),
                ) {
                    when {
                        uiState.selectedInfoEntry != null -> store.closeInfo()
                        uiState.resolvingDocument || uiState.previewState != null -> closePreview()
                        uiState.selection != null -> store.cancelSelection()
                        uiState.showsFilter -> closeFilter()
                        uiState.canNavigateUp -> {
                            if (store.navigateUp()) refreshActiveListing()
                        }
                        !uiState.isHomeScreen && !uiState.isOpenDocumentMode -> {
                            store.returnToHome()
                            refreshHomeOverview()
                        }
                    }
                }

                val bitmap = previewBitmap
                CompositionLocalProvider(LocalFilesPlacements provides placements) {
                    FilesScreen(
                        uiState = uiState,
                        previewBitmap = bitmap,
                        thumbnailLoader = thumbnailLoader,
                        onSelectSection = handlers.selectSection,
                        onOpenAllFiles = { handlers.openDirectory(uiState.rootPath) },
                        onBrowseStorage = { handlers.browseStorage(it) },
                        onNavigateBreadcrumb = handlers.openDirectory,
                        onNavigateUp = handlers.navigateBack,
                        onOpenFilter = store::openFilter,
                        onCloseFilter = handlers.closeFilter,
                        onMenuChange = store::setMenu,
                        onSearchChange = handlers.search,
                        onSelectSort = store::selectSort,
                        onToggleLayout = store::toggleLayoutMode,
                        onRefresh = handlers.refresh,
                        onClickEntry = { entry ->
                            if (uiState === store.uiState.value && uiState.selection == null) handleEntryClick(entry)
                        },
                        onBeginSelection = { if (uiState === store.uiState.value) store.beginSelection() },
                        onCancelSelection = { if (uiState === store.uiState.value) store.cancelSelection() },
                        onSelectAll = { if (uiState === store.uiState.value) store.selectAll() },
                        onToggleSelection = { entry ->
                            if (uiState === store.uiState.value && isActivityResumed) store.toggleSelection(entry)
                        },
                        onShareSelection = { shareFiles(uiState) },
                        onSelectionAction = { beginOperation(uiState, it) },
                        selectionBusy = operationBusy,
                        trashReady = trashReview?.let { it.action == uiState.trashAction && it.matches(uiState) } == true,
                        onCancelOperation = {
                            if (!operationBusy) {
                                trashReview = null
                                store.closeSelectionOperation(uiState)
                            }
                        },
                        onConfirmOperation = { confirmOperation(uiState, it) },
                        onCreateDestination = { parent, name ->
                            val active = visit.value
                            if (active == null || uiState !== store.uiState.value || !storageGranted()) null
                            else AndroidFilesRepository.createFolder(parent.path, name) {
                                parent.current() && visit.value === active && uiState === store.uiState.value &&
                                    AlphaCrossAppIntents.isUnlocked(this) && storageGranted()
                            }.getOrNull()?.path
                        },
                        onOpenInfo = { entry ->
                            if (uiState === store.uiState.value && isActivityResumed) store.openInfo(entry)
                        },
                        onCloseInfo = store::closeInfo,
                        onPreviewEntry = { entry -> openBuiltInPreview(entry) },
                        onPreviewDrawn = { image ->
                            if (image === previewBitmap && image !== drawnBitmap) {
                                drawnBitmap = image
                                currentScreen()
                            }
                        },
                        onTextPreviewDrawn = { card ->
                            if (card === store.uiState.value.previewState && card !== drawnText) {
                                drawnText = card
                                currentScreen()
                            }
                        },
                        onClosePreview = { closePreview() },
                        onStepPdfPage = { delta -> stepPdfPage(delta) },
                        onCopyPreviewText = { text -> copyToClipboard(text) },
                        onOpenExternal = { entry -> openWithSystemViewer(entry) },
                        onShare = { entry -> shareFiles(uiState, entry) },
                        onRequestRename = store::openRenameDialog,
                        onRequestDelete = { entry ->
                            if (store.uiState.value === uiState && isActivityResumed && !refusedWhileChanging()) {
                                if (uiState.section == FilesSection.TRASH) {
                                    if (uiState.selectedInfoEntry === entry && FilesTrashActions.canManage(entry)) store.openDeleteDialog(entry)
                                } else {
                                    if (uiState.menu == FilesMenu.PREVIEW) store.setMenu(null)
                                    lifecycleScope.launch { reviewDelete(entry) }
                                }
                            }
                        },
                        onMarkTrash = { marks -> store.markTrash(uiState, marks) },
                        onReviewErase = { open -> store.reviewErase(uiState, open) },
                        onFinishTrash = { listing, marks, erase ->
                            if (store.uiState.value === uiState) finishTrash(listing, marks, erase)
                        },

                        onRequestRestore = { entry ->
                            if (store.uiState.value === uiState && isActivityResumed && !refusedWhileChanging()) store.openRestoreDialog(entry)
                        },
                        onConfirmDelete = { entry ->
                            if (uiState.deleteTarget === entry && uiState.reviewingTrash) confirmOperation(uiState, null)
                        },
                        onDismissDelete = { if (!operationBusy && store.uiState.value === uiState) dismissDelete() },
                        onOpenNewFolder = handlers.newFolder,
                        onDraftNameChange = store::updateDraftName,
                        onConfirmName = ::confirmName,
                        onDismissName = { store.dismissNameDraft(it) },
                        onScanDocument = { launchDocumentScanner() },
                        onOpenSafPicker = { launchSafPicker() },
                        onRequestAllFilesAccess = { launchAllFilesAccessSettings() },
                        onRequestMediaPermissions = { requestMediaPermissions() },
                        onDismissStatus = { store.setStatusMessage(null) },
                    )
                }

                SideEffect {
                    displayedState = uiState
                    displayedBitmap = bitmap
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (pendingDocument != null) closePreview()
        requestedAction?.cancel()
        actions.retire()
        if (visit.value != null) visit.value = FilesVisit()
        currentScreen()
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        syncPermissions()
        isActivityResumed = true
        resolvePendingDocument()
        if (store.uiState.value.retainSelectionOnResume && AlphaCrossAppIntents.isUnlocked(this)) return
        if (FilesTransfer.running) store.setStatusMessage(FILES_CHANGING)
        refreshHomeOverview()
        refreshActiveListing()
    }

    override fun onPause() {
        shareJob?.cancel()
        isActivityResumed = false
        if (store.uiState.value.resolvingDocument) store.closePreview()
        if (pendingTrash == null) {
            binReview = null
            store.dismissTrash(store.uiState.value)
        }
        if (store.uiState.value.reviewingErase) store.reviewErase(store.uiState.value, false)
        if (store.uiState.value.undoTrashId != null) store.setStatusMessage(null)
        listingJob?.cancel()
        requestedAction?.cancel()
        actions.retire()
        visit.value = null
        currentScreen()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        if (pendingTrash == null || !AlphaCrossAppIntents.isUnlocked(this)) {
            pendingTrash = null
            store.leaveSelection()
        }
        trashReview = null
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        requestedAction?.cancel()
        actions.retire()
        if (isChangingConfigurations && !isFinishing && intent.action != Intent.ACTION_VIEW &&
            AlphaCrossAppIntents.isUnlocked(this)
        ) {
            task.place = store.uiState.value.browsingPlace()
        }
        store.closePreview()
        thumbnailLoader.clear()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        if (!topResumed) {
            requestedAction?.cancel()
            actions.retire()
            contextPublisher.clear()
        }
        visit.value = if (topResumed) visit.value ?: FilesVisit() else null
        currentScreen()
    }

    override fun currentScreen(): FilesScreenFrame? {
        val active = visit.value
        val frame = displayedState?.takeIf {
            isActivityResumed && active != null && it === store.uiState.value && it.hasAllFilesAccess &&
                !it.isOpenDocumentMode && !it.resolvingDocument && displayedBitmap === previewBitmap
        }?.let { state ->
            val group = state.controlGroup
            val rowBottom = rowViewportBottom()
            val visible = placements.visible(group) { label, bounds ->
                group !== FilesControlGroup.MAIN || FilesRow.position(label) == null || bounds.bottom <= rowBottom
            }
            val ready = when (state.previewState) {
                is QuickPreviewState.Pdf, is QuickPreviewState.Image -> displayedBitmap != null && drawnBitmap === displayedBitmap
                is QuickPreviewState.Text -> drawnText === state.previewState
                else -> false
            }
            mounted.value?.takeIf {
                it.visit === active && it.state === state && it.visible == visible && it.previewReady == ready
            } ?: FilesScreenFrame(state, visible, ready, requireNotNull(active))
        }
        if (mounted.value !== frame) actions.retire()
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    internal fun filesOwner() = transport.ownerSession.value

    internal suspend fun awaitFilesOwner(): ResidentSession? =
        transport.ownerSession.value ?: transport.ownerSession.first { it != null }

    internal fun filesFrame(): FilesScreenFrame? = currentScreen()?.takeIf {
        it.state.listing == FilesListing.READY && AlphaCrossAppIntents.isUnlocked(this) && storageGranted()
    }

    internal suspend fun runFilesAction(request: FilesActionReview, owner: ResidentSession, deadline: Long): String? {
        val frame = request.frame
        fun current() = owner === filesOwner() && frame === mounted.value && frame.visit === visit.value &&
            frame.state === store.uiState.value && deadline > SystemClock.elapsedRealtime() && storageGranted() &&
            AlphaCrossAppIntents.isUnlocked(this)
        if (!current()) return null
        request.entry?.let { entry ->
            if (!openRequestedEntry(entry)) return null
            if (entry.previewIdentity != null) {
                val drawn = filesFrame() ?: return null
                if (drawn.visit !== frame.visit || !drawn.previewReady || drawn.state.previewState?.entry !== entry ||
                    !request.stillPresent(this) || filesFrame() !== drawn
                ) return null
            }
            return "open".takeIf { owner === filesOwner() && deadline > SystemClock.elapsedRealtime() }
        }
        request.filter?.let { filter ->
            if (filter.directory != null && AndroidFilesRepository.requestedEntry(filter.directory)?.isDirectory != true) return null
            if (!current()) return null
            overviewJob?.cancel()
            return "filter".takeIf { applyRequestedFilter(filter, frame.visit) && owner === filesOwner() && storageGranted() &&
                AlphaCrossAppIntents.isUnlocked(this) }
        }
        val name = request.folder ?: return null
        val result = AndroidFilesRepository.createFolder(frame.state.currentDirectoryPath, name, ::current)
        if (result.isFailure) return null
        if (visit.value === frame.visit) {
            refreshHomeOverview()
            refreshActiveListing()
        }
        return "mkdir"
    }

    override fun describeScreen(state: FilesScreenFrame): ScreenSurface? {
        val listing = listingJob
        val preview = previewJob
        return store.filesScreenSurface(state, handlers) { matches ->
            val expected = when {
                previewJob != null && previewJob !== preview -> previewJob?.await()
                listingJob !== listing -> listingJob?.await()
                else -> store.uiState.value
            } ?: return@filesScreenSurface null
            store.confirmFilesFrame(state.visit, visit, expected, mounted, ::currentScreen, matches)
        }
    }

    private suspend fun openRequestedEntry(entry: FileEntry): Boolean {
        if (entry.trashOrigin != null) return false
        val active = visit.value ?: return false
        when {
            entry.isDirectory -> {
                store.navigateToDirectory(entry.path ?: return false)
                refreshActiveListing()
                val loaded = listingJob?.await() ?: return false
                return store.confirmFilesFrame(active, visit, loaded, mounted, ::currentScreen) {
                    it.state.currentDirectoryPath == entry.path
                } == true
            }
            FilesOrganizer.supportsBuiltInPreview(entry) -> {
                openBuiltInPreview(entry)
                val loaded = previewJob?.await() ?: return false
                return store.confirmFilesFrame(active, visit, loaded, mounted, ::currentScreen) {
                    it.previewReady && it.state.previewState?.entry == entry
                } == true
            }
            else -> {
                store.openInfo(entry)
                return store.confirmFilesFrame(active, visit, store.uiState.value, mounted, ::currentScreen) {
                    it.state.selectedInfoEntry == entry
                } == true
            }
        }
    }

    private suspend fun applyRequestedFilter(filter: FilesRequestedAction.Filter, active: FilesVisit): Boolean {
        store.applyFilter(filter)
        refreshActiveListing()
        val loaded = listingJob?.await() ?: return false
        return store.confirmFilesFrame(active, visit, loaded, mounted, ::currentScreen) { filter.matches(it.state) } == true
    }

    private fun requestFilesAction(verified: VerifiedAgentOpen, action: String) {
        requestedAction?.cancel()
        requestedAction = lifecycleScope.launch {
            var started = false
            try {
                val complete = withTimeoutOrNull(4_000L) {
                    val (owner, active) = combine(transport.ownerSession, visit, store.uiState) { session, shown, state ->
                        (session to shown).takeUnless { state.isLoading }
                    }.first { pair -> pair?.first != null && pair.second != null } ?: return@withTimeoutOrNull false
                    fun current() = owner === filesOwner() && active === visit.value && isActivityResumed &&
                        verified.matchesSession(owner) && verified.admissionCurrent() && AlphaCrossAppIntents.isUnlocked(this@FilesActivity) && storageGranted()
                    val state = store.uiState.value
                    if (!current() || state.resolvingDocument || state.selection != null || state.hasOwnerDialog ||
                        state.isOpenDocumentMode || state.menu != null ||
                        state.previewState != null || state.selectedInfoEntry != null || (!state.atHome && state.section == FilesSection.TRASH)
                    ) {
                        return@withTimeoutOrNull false
                    }
                    if (action == "downloads") {
                        if (!state.hasAllFilesAccess) return@withTimeoutOrNull false
                        val destination = FilesRequestedAction.downloads(state.rootPath) {
                            AndroidFilesRepository.requestedEntry(it)?.isDirectory == true
                        }
                        if (!current() || state !== store.uiState.value) return@withTimeoutOrNull false
                        overviewJob?.cancel()
                        started = true
                        return@withTimeoutOrNull applyRequestedFilter(destination, requireNotNull(active)) && current()
                    }
                    val route = FilesRequestedAction.parse(verified, state.rootPath) ?: return@withTimeoutOrNull false
                    overviewJob?.cancel()
                    val before = store.uiState.value
                    when (route) {
                        is FilesRequestedAction.Open -> {
                            val activeDirectory = state.currentDirectoryPath.takeIf {
                                state.section == FilesSection.BROWSE && !state.isHomeScreen
                            }
                            val resolved = if (route.path == state.rootPath) route.path else withContext(Dispatchers.IO) {
                                resolveOpenTargetPath(state.rootPath, activeDirectory, route.path.removePrefix("${state.rootPath}/"))
                            } ?: return@withTimeoutOrNull false
                            val entry = AndroidFilesRepository.requestedEntry(resolved) ?: return@withTimeoutOrNull false
                            if (!current() || before !== store.uiState.value) return@withTimeoutOrNull false
                            started = true
                            closePreview()
                            store.closeInfo()
                            openRequestedEntry(entry) && current()
                        }
                        is FilesRequestedAction.Filter -> {
                            if (route.directory != null && AndroidFilesRepository.requestedEntry(route.directory)?.isDirectory != true) {
                                return@withTimeoutOrNull false
                            }
                            if (!current() || before !== store.uiState.value) return@withTimeoutOrNull false
                            started = true
                            applyRequestedFilter(route, requireNotNull(active)) && current()
                        }
                    }
                }
                if (complete == true) verified.reply(true, filesReceipt(action))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_BROKEN)
            } finally {
                verified.reply(false, null, if (started) AlphaAgentOpenContract.FAIL_BROKEN else AlphaAgentOpenContract.FAIL_NOT_READY)
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeLiveHandoff(intent)?.let { verified ->
            val target = verified.parseTarget()
            val segment = target?.firstSegment()?.lowercase(java.util.Locale.ROOT)
            val access = store.uiState.value
            if (!access.hasAllFilesAccess && FilesSection.fromWire(segment) !in access.mediaSections && segment != "scan") {
                verified.reply(false, null, ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY)
                return
            }
            val claimed = target?.payloadString("filesAction")
            when {
                segment == "mkdir" -> verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                claimed == "open" || claimed == "filter" -> requestFilesAction(verified, claimed)
                segment == "open" || claimed != null -> verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                access.hasAllFilesAccess && FilesRequestedAction.isDownloadsView(target) -> requestFilesAction(verified, "downloads")
                applyFilesAgentOpen(verified) -> {
                    refreshActiveListing()
                    requestedAction?.cancel()
                    requestedAction = lifecycleScope.launch { store.confirmOpenedPlace(verified, visit) }
                }
            }
            return
        }
        when (val parsed = FilesIntentParser.parse(intent.action, intent.dataString, intent.type)) {
            is ParsedFilesIntent.OpenDocumentPicker -> {
                store.setOpenDocumentMode(true)
            }
            is ParsedFilesIntent.ViewDownloads -> {
                val state = store.uiState.value
                if (!state.isOpenDocumentMode && state.selection == null && !state.hasOwnerDialog) {
                    closePreview()
                    store.closeInfo()
                    store.selectSection(FilesSection.DOWNLOADS)
                    if (isActivityResumed) refreshActiveListing()
                }
            }
            is ParsedFilesIntent.ViewDocument -> {
                val uri = runCatching { parsed.uriString.toUri() }.getOrNull() ?: return
                openUriInFiles(uri, parsed.mimeType)
            }
            null -> Unit
        }
    }

    private fun applyFilesAgentOpen(verified: VerifiedAgentOpen): Boolean {
        return FilesAgentOpenHandler.apply(
            store = store,
            verified = verified,
            onLaunchDocumentScan = ::launchDocumentScanner,
        )
    }

    private fun openUriInFiles(uri: Uri, fallbackMimeType: String?) {
        pendingDocument = ParsedFilesIntent.ViewDocument(uri.toString(), fallbackMimeType)
        if (isActivityResumed) resolvePendingDocument()
    }

    private fun resolvePendingDocument() {
        val request = pendingDocument ?: return
        if (isFinishing || !AlphaCrossAppIntents.isUnlocked(this)) return closePreview()
        previewJob = null
        store.resolveDocument(lifecycleScope, resolve = {
            AndroidFilesRepository.resolveUriToEntry(applicationContext, request.uriString.toUri(), request.mimeType)
        }) { entry ->
            if (request !== pendingDocument) return@resolveDocument
            pendingDocument = null
            if (!isActivityResumed || isFinishing || !AlphaCrossAppIntents.isUnlocked(this)) return@resolveDocument
            if (FilesOrganizer.supportsBuiltInPreview(entry)) {
                openBuiltInPreview(entry)
            } else {
                store.openInfo(entry)
            }
        }
    }

    private fun handleEntryClick(entry: FileEntry) {
        if (entry.trashOrigin != null) return
        val current = store.uiState.value
        if (current.section == FilesSection.TRASH && !current.atHome) {
            if (current.isOpenDocumentMode || current.hasOwnerDialog || current.isLoading || current.trashMarked.isNotEmpty()) return
            val displayed = current.visibleEntries.singleOrNull { it === entry } ?: return
            store.openInfo(displayed)
            return
        }
        if (entry.isDirectory) {
            val targetPath = entry.path ?: return
            store.navigateToDirectory(targetPath)
            refreshActiveListing()
            return
        }
        if (store.uiState.value.isOpenDocumentMode) {
            val uri = AndroidFilesRepository.shareableUri(this, entry)
            if (uri != null) {
                deliverOpenDocumentResult(uri)
            } else {
                store.setStatusMessage("Unable to return selected file")
            }
            return
        }
        if (FilesOrganizer.supportsBuiltInPreview(entry)) {
            openBuiltInPreview(entry)
        } else {
            openWithSystemViewer(entry)
        }
    }

    private fun deliverOpenDocumentResult(uri: Uri) {
        val result = AlphaIntentUriGrants.buildResultUriIntent(uri)
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    private fun openBuiltInPreview(entry: FileEntry) = loadPreview(entry, pageIndex = 0)

    private fun loadPreview(entry: FileEntry, pageIndex: Int) {
        previewJob = store.loadPreview(lifecycleScope, entry) {
            when (entry.kind) {
                FileKind.TEXT -> AndroidFilesRepository.readTextPreview(applicationContext, entry)?.let {
                    QuickPreviewState.Text(entry, it.text, it.truncated)
                } ?: QuickPreviewState.Error(entry, "Unable to read text file")
                FileKind.IMAGE -> AndroidFilesRepository.loadImagePreview(applicationContext, entry)?.let {
                    coroutineContext.ensureActive()
                    previewBitmap = it.bitmap
                    QuickPreviewState.Image(entry, it.width, it.height)
                } ?: QuickPreviewState.Error(entry, "Unable to decode image")
                FileKind.PDF -> AndroidFilesRepository.renderPdfPage(applicationContext, entry, pageIndex)?.let {
                    coroutineContext.ensureActive()
                    previewBitmap = it.bitmap
                    QuickPreviewState.Pdf(entry, it.pageIndex, it.pageCount)
                } ?: QuickPreviewState.Error(entry, "Unable to render PDF document")
                else -> QuickPreviewState.Error(entry, "No built-in preview for ${entry.mimeType}")
            }
        }
    }

    private fun stepPdfPage(delta: Int): Boolean {
        val current = store.uiState.value.previewState as? QuickPreviewState.Pdf ?: return false
        val target = (current.pageIndex + delta).coerceIn(0, (current.pageCount - 1).coerceAtLeast(0))
        if (target == current.pageIndex) return false
        loadPreview(current.entry, target)
        return true
    }

    private fun closePreview() {
        pendingDocument = null
        previewJob = null
        store.closePreview()
    }

    private fun openWithSystemViewer(entry: FileEntry): Boolean {
        val uri = AndroidFilesRepository.shareableUri(this, entry)
        if (uri == null) {
            store.setStatusMessage("Unable to open ${entry.name}")
            return false
        }
        val intent = AlphaIntentUriGrants.buildViewUriIntent(
            uri = uri,
            mimeType = entry.mimeType,
            label = entry.name,
        )
        val started = runCatching {
            startActivity(Intent.createChooser(intent, "Open ${entry.name}"))
            true
        }.getOrDefault(false)
        if (!started) {
            store.setStatusMessage("No app available to open ${entry.mimeType}")
        }
        return started
    }

    // spec/app/files/change.md, "A change starts when none is under way and nothing of it is still unknown; when names clash in the destination the owner is asked first, and an approved request keeps both"
    private fun refusedWhileChanging(): Boolean {
        if (!operationBusy && !FilesTransfer.running) return false
        store.closeInfo()
        closePreview()
        store.reviewErase(store.uiState.value, false)
        store.setStatusMessage(FILES_CHANGING)
        return true
    }

    private fun beginOperation(shown: FilesUiState, operation: FilesSelectionOperation) {
        val active = visit.value ?: return
        if (!isActivityResumed || refusedWhileChanging() || pendingTrash != null || !storageGranted() ||
            !AlphaCrossAppIntents.isUnlocked(this) || !store.startSelectionOperation(shown, operation)
        ) return
    }

    private fun confirmOperation(shown: FilesUiState, destination: FilesDestination?) {
        val operation = if (shown.reviewingTrash) FilesSelectionOperation.DELETE else shown.selectionOperation ?: return
        val active = visit.value ?: return
        val selected = if (shown.deleteTarget != null) listOf(shown.deleteTarget) else shown.selection?.toList()?.takeIf { it.isNotEmpty() } ?: return
        fun current() = shown === store.uiState.value && active === visit.value
        if (!current() || operationBusy || !isActivityResumed || pendingTrash != null ||
            !storageGranted() || !AlphaCrossAppIntents.isUnlocked(this)
        ) return
        operationBusy = true
        lifecycleScope.launch {
            try {
                if (operation == FilesSelectionOperation.DELETE) {
                    val review = trashReview?.takeIf { it.action == shown.trashAction && it.matches(shown) } ?: return@launch
                    fun authorized() = current() && storageGranted() && AlphaCrossAppIntents.isUnlocked(this@FilesActivity)
                    val result = FilesTrashActions.submit(applicationContext, review, ::authorized)
                    if (!authorized()) return@launch
                    when (result) {
                        is FilesTrashActions.Submission.Consent -> {
                            pendingTrash = review
                            trashReview = null
                            trashConsent.launch(IntentSenderRequest.Builder(result.prompt.intentSender).build())
                        }
                        is FilesTrashActions.Submission.Journal -> {
                            finishTrash(review, confirmed = true, undo = result.marks.singleOrNull())
                        }
                        FilesTrashActions.Submission.CheckTrash -> {
                            val confirmed = FilesTrashActions.verified(applicationContext, review)
                            if (!authorized()) return@launch
                            finishTrash(review, confirmed)
                        }
                        null -> store.dismissTrash(shown, "Couldn't confirm the change. Check Trash.")
                    }
                    return@launch
                }
                if (destination == null) return@launch
                FilesTransfer.start(
                    applicationContext, shown, selected, destination, move = operation == FilesSelectionOperation.MOVE,
                ).join()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pendingTrash = null
                if (current()) store.dismissTrash(shown, "Check Trash to confirm")
            } finally {
                operationBusy = false
            }
        }
    }

    // spec/app/files/change.md, "Story: Change my files"
    private suspend fun reportTransfer(ended: FilesTransfer.Ended) {
        val state = store.uiState.first { it === ended.shown || (it.selection == null && !it.hasOwnerDialog) }
        if (!FilesTransfer.ended.compareAndSet(ended, null)) return
        if (!ended.changed && state === ended.shown) {
            store.closeSelectionOperation(state, ended.message)
            return
        }
        if (state === ended.shown) store.leaveSelection()
        if (ended.changed) {
            refreshHomeOverview()
            refreshActiveListing()
        }
        store.setStatusMessage(ended.message)
    }

    private fun shareFiles(shown: FilesUiState, one: FileEntry? = null) {
        if (shown !== store.uiState.value || !isActivityResumed || shareJob?.isActive == true) return
        val picked = if (one == null) {
            val selection = shown.selection ?: return
            if (!shown.canChooseFiles || shown.menu != null || selection.size !in 1..AlphaIntentUriGrants.MAX_SHARE_URIS) return
            val rows = shown.selectionEntries
            if (selection.any { target -> rows.none { row -> row === target } }) return
            selection.toList()
        } else {
            if (shown.selectedInfoEntry !== one && shown.previewState?.entry !== one) return
            if (shown.menu == FilesMenu.PREVIEW) store.setMenu(null)
            listOf(one)
        }
        if (picked.any { it.isDirectory }) return
        val state = store.uiState.value
        val visitAtTap = visit.value
        fun current() = isActivityResumed && visitAtTap === visit.value && store.uiState.value === state &&
            AlphaCrossAppIntents.isUnlocked(this)
        if (!current()) return
        shareJob = lifecycleScope.launch {
            try {
                val uris = picked.map { entry ->
                    AndroidFilesRepository.checkedShareUri(applicationContext, entry)
                        ?: throw java.io.FileNotFoundException()
                }
                if (!current()) return@launch
                val single = picked.singleOrNull()
                val title = if (single == null) "Share files" else "Share ${single.name}"
                val intent = if (single == null) {
                    val mime = picked.map { it.mimeType }.distinct().singleOrNull() ?: "*/*"
                    AlphaIntentUriGrants.buildShareMultipleIntent(uris, mime, "Selected files")
                } else AlphaIntentUriGrants.buildShareSingleIntent(uris.single(), single.mimeType, single.name)
                startActivity(Intent.createChooser(intent, title))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) store.setStatusMessage("Unable to share. Refresh Files and try again.")
            }
        }
    }

    private fun confirmName(draft: FilesNameDraft) {
        if (!store.dismissNameDraft(draft)) return
        val name = draft.name.trim()
        when (draft) {
            is RenameDraft -> performRename(draft, name)
            is NewFolderDraft -> performCreateFolder(name)
        }
    }

    private fun performRename(draft: RenameDraft, newName: String) {
        val entry = draft.entry
        val shown = store.uiState.value
        val active = visit.value ?: return
        val owner = filesOwner()
        fun current() = isActivityResumed && !isFinishing && visit.value === active && owner === filesOwner() &&
            AlphaCrossAppIntents.isUnlocked(this) && (entry.previewIdentity == null || storageGranted())
        if (!current()) return
        lifecycleScope.launch {
            val result = AndroidFilesRepository.renameEntry(applicationContext, entry, newName)
            result.onSuccess { updated ->
                val applied = store.applyRenamedEntry(shown, draft, updated, ::current, AndroidFilesRepository::requestedEntry)
                if (!applied) return@onSuccess
                refreshHomeOverview()
                // Keep the verified preview and its listing row on the same instance.
                if (store.uiState.value.previewState == null) refreshActiveListing()
            }.onFailure { err ->
                if (!current() || store.uiState.value !== shown) return@onFailure
                if (err is FilesPreviewChanged) {
                    if (shown.previewState?.entry === entry) closePreview()
                    refreshActiveListing()
                }
                store.setStatusMessage(err.message ?: "Rename failed")
            }
        }
    }

    private fun finishTrash(review: FilesTrashReview, confirmed: Boolean, undo: String? = null) {
        if (!review.matches(store.uiState.value)) return
        store.dismissTrash(review.shown)
        store.leaveSelection()
        if (store.uiState.value.previewState != null) closePreview()
        refreshHomeOverview()
        refreshActiveListing()
        val message = when {
            !confirmed -> "Check Trash to confirm"
            review.action == FilesTrashAction.ERASE -> "Deleted"
            review.action == FilesTrashAction.RESTORE -> "Restored"
            else -> "Moved to Trash"
        }
        binReview = null
        store.setStatusMessage(message, undo)
    }

    private var binReview: BinReview? = null
    private var trashJob: Job? = null

    // spec/app/files/trash.md, "Story: Delete into the Trash"
    private suspend fun reviewDelete(entry: FileEntry) {
        val active = visit.value ?: return
        val shown = store.uiState.value
        if (trashJob?.isActive == true || operationBusy || pendingTrash != null || !isActivityResumed ||
            !AlphaCrossAppIntents.isUnlocked(this) || !storageGranted() || !entry.canWrite ||
            (shown.selectedInfoEntry !== entry && shown.previewState?.entry !== entry)
        ) return
        val prepared = try {
            FilesTrash.access(applicationContext, { visit.value === active && storageGranted() }) { review(entry) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (visit.value !== active || shown !== store.uiState.value) return
        if (prepared == null) {
            store.closeInfo()
            store.closePreview()
            store.setStatusMessage("Can’t move this item to Trash. Check the file and storage access.")
            return
        }
        binReview = prepared
        store.openDeleteDialog(entry)
    }

    private fun dismissDelete() {
        binReview = null
        store.closeDeleteDialog()
    }

    // spec/app/files/trash.md, "Story: Bring something back"
    // spec/app/files/trash.md, "Story: Erase for good"
    private fun finishTrash(listing: List<FileEntry>?, ids: Set<String>, erase: Boolean) {
        val state = store.uiState.value
        if (listing == null) {
            if (erase || ids.singleOrNull() != state.undoTrashId || state.undoTrashId == null) return
        } else if (state.section != FilesSection.TRASH || state.listing != FilesListing.READY ||
            listing !== state.entries || ids != state.trashMarked || erase != state.reviewingErase
        ) return
        val reviewed = listing?.filter { it.trashOrigin != null }
        if (reviewed != null && reviewed.count { it.id in ids } != ids.size) return
        if (refusedWhileChanging()) return
        store.setStatusMessage(null)
        runTrashJob({ finish(reviewed, ids, erase, System.currentTimeMillis()) }) { result ->
            store.setStatusMessage(when {
                erase -> "Erased ${result.erased} of ${ids.size}"
                result.restored.size == 1 && ids.size == 1 -> "Restored ${result.restored.single()}"
                else -> "Restored ${result.restored.size} of ${ids.size}"
            })
        }
    }

    private fun <T> runTrashJob(work: FilesTrash.() -> T, done: (T) -> Unit) {
        val active = visit.value ?: return
        if (trashJob?.isActive == true || operationBusy || pendingTrash != null || !isActivityResumed || !storageGranted() ||
            !AlphaCrossAppIntents.isUnlocked(this) || store.uiState.value.isOpenDocumentMode
        ) return
        listingJob?.cancel()
        store.setLoading(true)
        val loading = store.uiState.value
        trashJob = lifecycleScope.launch {
            try {
                val result = FilesTrash.access(applicationContext, {
                    visit.value === active && store.uiState.value === loading && isActivityResumed &&
                        storageGranted() && AlphaCrossAppIntents.isUnlocked(applicationContext)
                }, work)
                if (visit.value === active) done(result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (visit.value === active) store.setStatusMessage("Can’t confirm this change. Check Trash again.")
            } finally {
                if (isActivityResumed) {
                    refreshHomeOverview()
                    refreshActiveListing()
                }
            }
        }
    }

    private fun performCreateFolder(name: String) {
        val parent = store.uiState.value.currentDirectoryPath
        lifecycleScope.launch {
            val result = AndroidFilesRepository.createFolder(parent, name)
            result.onSuccess {
                refreshHomeOverview()
                refreshActiveListing()
            }.onFailure { err ->
                store.setStatusMessage(err.message ?: "Unable to create folder")
            }
        }
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("File preview", text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            store.setStatusMessage("Copied to clipboard")
        }
    }

    private fun launchDocumentScanner(): Boolean {
        val camera = FilesScanContract.NATIVE_CAMERA_PACKAGE
        val launched = runCatching {
            if (packageManager.checkSignatures(packageName, camera) != PackageManager.SIGNATURE_MATCH) {
                return@runCatching false
            }
            val intent = Intent(FilesScanContract.ACTION_SCAN_DOCUMENT)
                .setClassName(camera, "ai.alphacompute.nativeapp.camera.CameraActivity")
            scanDocumentLauncher.launch(intent)
            true
        }.getOrDefault(false)
        if (!launched) store.setStatusMessage("Alpha Camera scanner is unavailable")
        return launched
    }

    private fun launchSafPicker(): Boolean {
        return runCatching {
            safOpenDocumentLauncher.launch(arrayOf("*/*"))
            true
        }.getOrDefault(false)
    }

    private fun launchAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            val started = runCatching { startActivity(intent); true }.getOrDefault(false)
            if (!started) {
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
        } else {
            requestMediaPermissions()
        }
    }

    private fun requestMediaPermissions() {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.READ_MEDIA_AUDIO)
                if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        mediaPermissionLauncher.launch(perms.toTypedArray())
    }

    private fun syncPermissions() {
        val hasAllFiles = storageGranted()
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        val selected = !hasAllFiles && Build.VERSION.SDK_INT >= 34 &&
            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) &&
            !(granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO))
        val media = buildSet {
            if (!hasAllFiles && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (selected || granted(Manifest.permission.READ_MEDIA_IMAGES)) add(FilesSection.IMAGES)
                if (selected || granted(Manifest.permission.READ_MEDIA_VIDEO)) add(FilesSection.VIDEOS)
                if (granted(Manifest.permission.READ_MEDIA_AUDIO)) add(FilesSection.AUDIO)
            }
        }
        val resolving = store.uiState.value.resolvingDocument
        if (store.setPermissions(hasAllFiles, media, reselected = selected)) {
            if (resolving) pendingDocument = null
            listingJob?.cancel()
            overviewJob?.cancel()
            previewJob = null
            pendingTrash = null
            trashReview = null
            binReview = null
            thumbnailLoader.clear()
        }
        store.setStorageSummary(AndroidFilesRepository.loadStorageSummary())
    }

    private fun refreshHomeOverview() {
        overviewJob?.cancel()
        if (!store.uiState.value.hasAllFilesAccess) return
        overviewJob = lifecycleScope.launch {
            val overview = AndroidFilesRepository.loadHomeOverview(applicationContext) { isActivityResumed && storageGranted() }
            store.applyHomeOverview(overview)
        }
    }

    private fun refreshActiveListing() {
        listingJob?.cancel()
        if (store.uiState.value.needsPermissionGate) {
            listingJob = null
            store.setLoading(false)
            return
        }
        store.setLoading(true)
        val state = store.uiState.value
        listingJob = lifecycleScope.async {
            var complete = true
            val result: Result<List<FileEntry>> = try {
                val found = state.searchFolder?.let {
                    AndroidFilesRepository.search(File(it), state.searchQuery.trim(), state.kindFilter)
                }
                complete = found?.complete != false
                val entries = found?.entries ?: AndroidFilesRepository.loadSection(
                    context = applicationContext,
                    section = state.section,
                    directoryPath = state.currentDirectoryPath,
                    current = { isActivityResumed && storageGranted() && store.uiState.value.section == FilesSection.TRASH },
                )
                Result.success(entries)
            } catch (e: CancellationException) {
                if (listingJob === coroutineContext[Job]) store.setLoading(false)
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            ensureActive()
            store.finishListing(state, result, complete)
        }
    }

    private fun changeFilter(change: () -> Unit) {
        val searched = store.uiState.value.searchFolder != null
        change()
        if (searched || store.uiState.value.searchFolder != null) refreshActiveListing()
    }

    private fun search(query: String) = changeFilter { store.updateSearch(query) }

    private fun closeFilter() = changeFilter(store::closeFilter)
}

internal fun Context.storageGranted() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
    Environment.isExternalStorageManager()
} else {
    ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}
