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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    private lateinit var thumbnailLoader: FilesThumbnailLoader
    private val task by viewModels<FilesTask>()
    private lateinit var store: FilesStore

    private val visit = MutableStateFlow<FilesVisit?>(null)
    private var displayedState: FilesUiState? = null
    private var displayedBitmap: Bitmap? = null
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
        openAll = {
            store.navigateToDirectory(store.uiState.value.rootPath)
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
        openPreview = ::openBuiltInPreview,
        closePreview = ::closePreview,
        stepPage = ::stepPdfPage,
        scanDocument = ::launchDocumentScanner,
        newFolder = {
            if (store.uiState.value.atHome) {
                store.openNewFolderFromHome()
                refreshActiveListing()
            } else {
                store.setNewFolderDialogOpen(true)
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
        contextPublisher = AlphaContextPublisher(
            "files", AndroidBinderContextRegistryChannel(applicationContext), clientTokenProvider = { actions },
        )
        thumbnailLoader = FilesThumbnailLoader(applicationContext)
        val root = FilesOrganizer.normalizePath(AndroidFilesRepository.externalRootPath())
        val place = task.place?.takeIf { it.rootPath == root && AlphaCrossAppIntents.isUnlocked(this) }
        task.place = null
        store = FilesStore(place ?: FilesUiState(rootPath = root, currentDirectoryPath = root)) { previewBitmap = null }
        syncPermissions()
        if (place == null) handleIncomingIntent(intent)

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { FilesContextBuilder.fromState(uiState) }

                val top by visit.collectAsState()
                LaunchedEffect(isActivityResumed, top, contextSnapshot) {
                    if (isActivityResumed && top != null && top === visit.value) {
                        reportScreenContext(contextPublisher, contextSnapshot)
                    }
                }

                BackHandler(
                    enabled = uiState.resolvingDocument || uiState.previewState != null ||
                        uiState.selectedInfoEntry != null ||
                        uiState.canNavigateUp ||
                        (!uiState.isHomeScreen && !uiState.isOpenDocumentMode),
                ) {
                    when {
                        uiState.selectedInfoEntry != null -> store.closeInfo()
                        uiState.resolvingDocument || uiState.previewState != null -> closePreview()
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
                        onOpenAllFiles = handlers.openAll,
                        onBrowseStorage = { handlers.browseStorage(it) },
                        onNavigateBreadcrumb = { path ->
                            store.navigateToDirectory(path)
                            refreshActiveListing()
                        },
                        onNavigateUp = handlers.navigateBack,
                        onOpenFilter = store::openFilter,
                        onCloseFilter = store::closeFilter,
                        onMenuChange = store::setMenu,
                        onSearchChange = store::updateSearch,
                        onSelectSort = store::selectSort,
                        onToggleLayout = store::toggleLayoutMode,
                        onRefresh = handlers.refresh,
                        onClickEntry = { entry -> handleEntryClick(entry) },
                        onOpenInfo = store::openInfo,
                        onCloseInfo = store::closeInfo,
                        onPreviewEntry = { entry -> openBuiltInPreview(entry) },
                        onClosePreview = { closePreview() },
                        onStepPdfPage = { delta -> stepPdfPage(delta) },
                        onCopyPreviewText = { text -> copyToClipboard(text) },
                        onOpenExternal = { entry -> openWithSystemViewer(entry) },
                        onShare = { entry -> shareEntry(entry) },
                        onRequestRename = store::openRenameDialog,
                        onConfirmRename = { entry, newName -> performRename(entry, newName) },
                        onDismissRename = store::closeRenameDialog,
                        onRequestDelete = { entry -> lifecycleScope.launch { reviewDelete(entry) } },
                        onMarkTrash = { marks -> store.markTrash(uiState, marks) },
                        onReviewErase = { open -> store.reviewErase(uiState, open) },
                        onFinishTrash = { listing, marks, erase ->
                            if (store.uiState.value === uiState) finishTrash(listing, marks, erase)
                        },
                        onConfirmDelete = { entry -> performDelete(entry) },
                        onDismissDelete = ::dismissDelete,
                        onOpenNewFolder = handlers.newFolder,
                        onFolderNameChange = store::updateFolderName,
                        onConfirmNewFolder = { name -> performCreateFolder(name) },
                        onDismissNewFolder = { store.setNewFolderDialogOpen(false) },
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
        refreshHomeOverview()
        refreshActiveListing()
    }

    override fun onPause() {
        isActivityResumed = false
        if (store.uiState.value.resolvingDocument) store.closePreview()
        dismissDelete()
        store.reviewErase(store.uiState.value, false)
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
                group !== FilesControlGroup.MAIN || !label.startsWith(FOLDER_PREFIX) || bounds.bottom <= rowBottom
            }
            val ready = when (state.previewState) {
                is QuickPreviewState.Pdf, is QuickPreviewState.Image -> displayedBitmap != null
                is QuickPreviewState.Text -> true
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

    internal fun filesFrame(): FilesScreenFrame? = currentScreen()?.takeIf {
        it.state.listing == FilesListing.READY && AlphaCrossAppIntents.isUnlocked(this) && storageGranted()
    }

    internal suspend fun runFilesAction(request: FilesActionReview, owner: ResidentSession, deadline: Long): String? {
        val frame = request.frame
        fun current() = owner === filesOwner() && frame === mounted.value && frame.visit === visit.value &&
            frame.state === store.uiState.value && deadline > SystemClock.elapsedRealtime() && storageGranted() &&
            AlphaCrossAppIntents.isUnlocked(this)
        if (!current()) return null
        request.entry?.let { return if (openRequestedEntry(it)) "open" else null }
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

    private fun storageGranted() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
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
                        verified.matchesSession(owner) && AlphaCrossAppIntents.isUnlocked(this@FilesActivity) && storageGranted()
                    val state = store.uiState.value
                    if (!current() || state.hasOwnerDialog || state.isOpenDocumentMode || state.menu != null ||
                        state.previewState != null || state.selectedInfoEntry != null || (!state.atHome && state.section == FilesSection.TRASH)
                    ) {
                        return@withTimeoutOrNull false
                    }
                    val route = FilesRequestedAction.parse(verified, state.rootPath) ?: return@withTimeoutOrNull false
                    overviewJob?.cancel()
                    val before = store.uiState.value
                    when (route) {
                        is FilesRequestedAction.Open -> {
                            val entry = AndroidFilesRepository.requestedEntry(route.path) ?: return@withTimeoutOrNull false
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
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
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
                applyFilesAgentOpen(verified) -> refreshActiveListing()
            }
            return
        }
        when (val parsed = FilesIntentParser.parse(intent.action, intent.dataString, intent.type)) {
            is ParsedFilesIntent.OpenDocumentPicker -> {
                store.setOpenDocumentMode(true)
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

    private fun shareEntry(entry: FileEntry): Boolean {
        val uri = AndroidFilesRepository.shareableUri(this, entry)
        if (uri == null) {
            store.setStatusMessage("Unable to share ${entry.name}")
            return false
        }
        val send = AlphaIntentUriGrants.buildShareSingleIntent(
            uri = uri,
            mimeType = entry.mimeType,
            label = entry.name,
        )
        return runCatching {
            startActivity(Intent.createChooser(send, "Share ${entry.name}"))
            true
        }.getOrDefault(false)
    }

    private fun performRename(entry: FileEntry, newName: String) {
        lifecycleScope.launch {
            val result = AndroidFilesRepository.renameEntry(applicationContext, entry, newName)
            result.onSuccess { updated ->
                store.applyRenamedEntry(entry.id, updated)
                refreshHomeOverview()
                refreshActiveListing()
            }.onFailure { err ->
                store.closeRenameDialog()
                store.setStatusMessage(err.message ?: "Rename failed")
            }
        }
    }

    private var binReview: BinReview? = null
    private var trashJob: Job? = null

    // spec/app/files/trash.md, "Story: Delete into the Trash"
    private suspend fun reviewDelete(entry: FileEntry) {
        val active = visit.value ?: return
        val shown = store.uiState.value
        if (trashJob?.isActive == true || !entry.canWrite ||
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

    private fun performDelete(entry: FileEntry) {
        val review = binReview ?: return
        if (store.uiState.value.deleteTarget !== entry) return
        dismissDelete()
        runTrashJob({ move(review, System.currentTimeMillis()) }) { mark ->
            store.removeEntry(entry.id)
            store.setStatusMessage("Moved to Trash", mark)
        }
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
        store.setStatusMessage(null)
        runTrashJob({ finish(listing, ids, erase, System.currentTimeMillis()) }) { result ->
            store.setStatusMessage(when {
                erase -> "Erased ${result.erased} of ${ids.size}"
                result.restored.size == 1 && ids.size == 1 -> "Restored ${result.restored.single()}"
                else -> "Restored ${result.restored.size} of ${ids.size}"
            })
        }
    }

    private fun <T> runTrashJob(work: FilesTrash.() -> T, done: (T) -> Unit) {
        val active = visit.value ?: return
        if (trashJob?.isActive == true || !isActivityResumed || !storageGranted() ||
            !AlphaCrossAppIntents.isUnlocked(this) || store.uiState.value.isOpenDocumentMode
        ) return
        listingJob?.cancel()
        store.setLoading(true)
        trashJob = lifecycleScope.launch {
            try {
                val result = FilesTrash.access(applicationContext, {
                    visit.value === active && storageGranted() && AlphaCrossAppIntents.isUnlocked(applicationContext)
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
        store.setNewFolderDialogOpen(false)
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
            }
        }
        mediaPermissionLauncher.launch(perms.toTypedArray())
    }

    private fun syncPermissions() {
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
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
            binReview = null
            thumbnailLoader.clear()
        }
        store.setStorageSummary(AndroidFilesRepository.loadStorageSummary())
    }

    private fun refreshHomeOverview() {
        overviewJob?.cancel()
        if (!store.uiState.value.hasAllFilesAccess) return
        overviewJob = lifecycleScope.launch {
            val overview = AndroidFilesRepository.loadHomeOverview(applicationContext)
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
            val result: Result<List<FileEntry>> = try {
                val entries = AndroidFilesRepository.loadSection(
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
            store.finishListing(state, result)
        }
    }
}
