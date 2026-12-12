package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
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
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class FilesActivity : ScreenActionActivity<FilesScreenFrame>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var thumbnailLoader: FilesThumbnailLoader
    private val store = FilesStore { previewBitmap = null }

    private val visit = MutableStateFlow<FilesVisit?>(null)
    private var displayedState: FilesUiState? = null
    private var displayedBitmap: Bitmap? = null
    private val placements = ScreenPlacements(FilesControlGroup.MAIN) { currentScreen() }
    private val mounted = MutableStateFlow<FilesScreenFrame?>(null)
    private var listingJob: Deferred<FilesUiState?>? = null
    private var previewJob: Deferred<FilesUiState?>? = null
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
    private var pendingDeleteEntryId: String? = null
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

    private val deleteConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val id = pendingDeleteEntryId
        pendingDeleteEntryId = null
        if (result.resultCode == Activity.RESULT_OK && id != null) {
            store.removeEntry(id)
            refreshHomeOverview()
            refreshActiveListing()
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

        contextPublisher = AlphaContextPublisher.create(applicationContext, "files")
        thumbnailLoader = FilesThumbnailLoader(applicationContext)
        store.setRootPath(AndroidFilesRepository.externalRootPath())
        syncPermissions()
        handleIncomingIntent(intent)
        refreshHomeOverview()
        refreshActiveListing()

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { FilesContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(
                    enabled = uiState.previewState != null ||
                        uiState.selectedInfoEntry != null ||
                        uiState.canNavigateUp ||
                        (!uiState.isHomeScreen && !uiState.isOpenDocumentMode),
                ) {
                    when {
                        uiState.selectedInfoEntry != null -> store.closeInfo()
                        uiState.previewState != null -> closePreview()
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
                        onRequestDelete = store::openDeleteDialog,
                        onConfirmDelete = { entry -> performDelete(entry) },
                        onDismissDelete = store::closeDeleteDialog,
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
        if (visit.value != null) visit.value = FilesVisit()
        currentScreen()
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        syncPermissions()
        isActivityResumed = true
        refreshHomeOverview()
        refreshActiveListing()
    }

    override fun onPause() {
        isActivityResumed = false
        visit.value = null
        currentScreen()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        store.closePreview()
        thumbnailLoader.clear()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        visit.value = if (topResumed) visit.value ?: FilesVisit() else null
        currentScreen()
    }

    override fun currentScreen(): FilesScreenFrame? {
        val active = visit.value
        val frame = displayedState?.takeIf {
            isActivityResumed && active != null && it === store.uiState.value && it.hasAllFilesAccess &&
                !it.isOpenDocumentMode && displayedBitmap === previewBitmap
        }?.let { state ->
            val visible = placements.visible(state.controlGroup)
            val ready = when (state.previewState) {
                is QuickPreviewState.Pdf, is QuickPreviewState.Image -> displayedBitmap != null
                is QuickPreviewState.Text -> true
                else -> false
            }
            mounted.value?.takeIf {
                it.visit === active && it.state === state && it.visible == visible && it.previewReady == ready
            } ?: FilesScreenFrame(state, visible, ready, requireNotNull(active))
        }
        screenRendered(frame)
        mounted.value = frame
        return frame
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
            when (segment) {
                "mkdir" -> {
                    lifecycleScope.launch {
                        val ok = FilesAgentOpenHandler.applyMkdir(store, verified) { parentPath, folderName ->
                            val result = AndroidFilesRepository.createFolder(parentPath, folderName)
                            result.onFailure { err ->
                                store.setStatusMessage(err.message ?: "Unable to create folder")
                            }
                            result.isSuccess
                        }
                        if (ok) {
                            refreshHomeOverview()
                            refreshActiveListing()
                        }
                    }
                }
                "open" -> {
                    val state = store.uiState.value
                    lifecycleScope.launch {
                        try {
                            val cleanRoot = FilesOrganizer.normalizePath(state.rootPath)
                            val rawPath = target?.queryOrPayload("path")?.trim()
                            val normalizedPath = rawPath?.let(FilesOrganizer::normalizePath)
                            val targetDir = normalizedPath?.takeIf {
                                (it == cleanRoot || it.startsWith("$cleanRoot/")) && !it.contains("..")
                            }?.let { path ->
                                val file = java.io.File(path)
                                if (file.isDirectory) path else file.parent
                            }?.let(FilesOrganizer::normalizePath)?.takeIf {
                                it == cleanRoot || it.startsWith("$cleanRoot/")
                            }
                            if (targetDir != null && targetDir != state.currentDirectoryPath && store.uiState.value.visibleEntries.none {
                                    it.path?.equals(rawPath, ignoreCase = true) == true
                                }
                            ) {
                                store.navigateToDirectory(targetDir)
                            }
                            val freshState = store.uiState.value
                            val entries = AndroidFilesRepository.loadSection(
                                context = applicationContext,
                                section = freshState.section,
                                directoryPath = freshState.currentDirectoryPath,
                            )
                            store.replaceEntries(entries)
                            applyFilesAgentOpen(verified)
                        } catch (e: CancellationException) {
                            verified.reply(false, null, ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY)
                            throw e
                        } catch (_: Throwable) {
                            applyFilesAgentOpen(verified)
                        }
                    }
                }
                else -> {
                    if (applyFilesAgentOpen(verified)) {
                        refreshActiveListing()
                    }
                }
            }
            return
        }
        when (val parsed = FilesIntentParser.parse(intent.action, intent.dataString, intent.type)) {
            is ParsedFilesIntent.OpenDocumentPicker -> {
                store.setOpenDocumentMode(true)
            }
            is ParsedFilesIntent.ViewDocument -> {
                val uri = runCatching { Uri.parse(parsed.uriString) }.getOrNull() ?: return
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
            onOpenEntry = { entry ->
                handleEntryClick(entry)
                true
            },
            onCreateFolder = { name ->
                performCreateFolder(name)
                true
            },
        )
    }

    private fun openUriInFiles(uri: Uri, fallbackMimeType: String?) {
        lifecycleScope.launch {
            val entry = AndroidFilesRepository.resolveUriToEntry(applicationContext, uri, fallbackMimeType)
            if (FilesOrganizer.supportsBuiltInPreview(entry)) {
                openBuiltInPreview(entry)
            } else {
                store.openInfo(entry)
            }
        }
    }

    private fun handleEntryClick(entry: FileEntry) {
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

    private fun performDelete(entry: FileEntry) {
        store.closeDeleteDialog()
        lifecycleScope.launch {
            when (val outcome = AndroidFilesRepository.deleteEntry(applicationContext, entry)) {
                DeleteOutcome.Deleted -> {
                    store.removeEntry(entry.id)
                    refreshHomeOverview()
                    refreshActiveListing()
                }
                is DeleteOutcome.NeedsSystemConsent -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val launched = runCatching {
                            val pendingIntent = MediaStore.createDeleteRequest(contentResolver, listOf(outcome.uri))
                            pendingDeleteEntryId = entry.id
                            deleteConsentLauncher.launch(
                                IntentSenderRequest.Builder(pendingIntent.intentSender).build(),
                            )
                            true
                        }.getOrDefault(false)
                        if (!launched) {
                            store.setStatusMessage("Permission needed to delete ${entry.name}")
                        }
                    } else {
                        store.setStatusMessage("Unable to delete ${entry.name}")
                    }
                }
                is DeleteOutcome.Failed -> {
                    store.setStatusMessage(outcome.message)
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
        if (store.setPermissions(hasAllFiles, media, reselected = selected)) {
            listingJob?.cancel()
            overviewJob?.cancel()
            previewJob = null
            pendingDeleteEntryId = null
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
            try {
                val entries = AndroidFilesRepository.loadSection(
                    context = applicationContext,
                    section = state.section,
                    directoryPath = state.currentDirectoryPath,
                )
                ensureActive()
                val unchanged = store.uiState.value === state
                store.replaceEntries(entries)
                store.uiState.value.takeIf { unchanged }
            } catch (e: CancellationException) {
                if (listingJob === coroutineContext[Job]) store.setLoading(false)
                throw e
            } catch (_: Throwable) {
                store.setLoading(false)
                null
            }
        }
    }
}
