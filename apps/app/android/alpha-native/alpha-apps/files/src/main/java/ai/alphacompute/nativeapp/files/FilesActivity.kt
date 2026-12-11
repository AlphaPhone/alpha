package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class FilesActivity : ScreenActionActivity<FilesScreenFrame>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private val store = FilesStore()

    private var topResumed = false
    private var displayedState: FilesUiState? = null
    private var displayedBitmap: Bitmap? = null
    private val placements = ScreenPlacements(FilesControlGroup.MAIN) { currentScreen() }
    private val mounted = MutableStateFlow<FilesScreenFrame?>(null)
    private var listingJob: Job? = null
    private var previewJob: Job? = null
    private val handlers = FilesScreenHandlers(
        selectSection = { section ->
            store.selectSection(section)
            refreshActiveListing()
        },
        openAll = {
            store.navigateToDirectory(store.uiState.value.rootPath)
            refreshActiveListing()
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
    private var pendingDeleteEntryId: String? = null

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
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        syncPermissions()
        refreshHomeOverview()
        refreshActiveListing()
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        previewBitmap = null
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        this.topResumed = topResumed
        currentScreen()
    }

    override fun currentScreen(): FilesScreenFrame? {
        val frame = displayedState?.takeIf {
            topResumed && it === store.uiState.value && it.hasAllFilesAccess &&
                !it.isOpenDocumentMode && displayedBitmap === previewBitmap
        }?.let { state ->
            val visible = placements.visible(state.controlGroup)
            val ready = when (state.previewState) {
                is QuickPreviewState.Pdf, is QuickPreviewState.Image -> displayedBitmap != null
                is QuickPreviewState.Text -> true
                else -> false
            }
            mounted.value?.takeIf { it.state === state && it.visible == visible && it.previewReady == ready }
                ?: FilesScreenFrame(state, visible, ready)
        }
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: FilesScreenFrame) =
        store.filesScreenSurface(state, handlers) { matches ->
            val drawn = mounted.first { it != null && it.state === store.uiState.value && matches(it) }
            true.takeIf { drawn != null && drawn === currentScreen() }
        }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val segment = verified.parseTarget()?.firstSegment()?.lowercase(java.util.Locale.ROOT)
            if (segment == "open" && store.uiState.value.entries.isEmpty()) {
                val state = store.uiState.value
                lifecycleScope.launch {
                    val entries = AndroidFilesRepository.loadSection(
                        context = applicationContext,
                        section = state.section,
                        directoryPath = state.currentDirectoryPath,
                    )
                    store.replaceEntries(entries)
                    applyFilesAgentOpen(verified)
                }
            } else if (applyFilesAgentOpen(verified)) {
                refreshActiveListing()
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

    private fun openBuiltInPreview(entry: FileEntry) {
        previewJob?.cancel()
        previewBitmap = null
        store.setPreviewState(QuickPreviewState.Loading(entry))
        previewJob = lifecycleScope.launch {
            when (entry.kind) {
                FileKind.TEXT -> {
                    val loaded = AndroidFilesRepository.readTextPreview(applicationContext, entry)
                    if (loaded != null) {
                        store.setPreviewState(
                            QuickPreviewState.Text(
                                entry = entry,
                                text = loaded.text,
                                truncated = loaded.truncated,
                            ),
                        )
                    } else {
                        store.setPreviewState(QuickPreviewState.Error(entry, "Unable to read text file"))
                    }
                }
                FileKind.IMAGE -> {
                    val loaded = AndroidFilesRepository.loadImagePreview(applicationContext, entry)
                    if (loaded != null) {
                        previewBitmap = loaded.bitmap
                        store.setPreviewState(
                            QuickPreviewState.Image(
                                entry = entry,
                                width = loaded.width,
                                height = loaded.height,
                            ),
                        )
                    } else {
                        store.setPreviewState(QuickPreviewState.Error(entry, "Unable to decode image"))
                    }
                }
                FileKind.PDF -> {
                    loadPdfPage(entry, pageIndex = 0)
                }
                else -> {
                    store.setPreviewState(QuickPreviewState.Error(entry, "No built-in preview for ${entry.mimeType}"))
                }
            }
        }
    }

    private suspend fun loadPdfPage(entry: FileEntry, pageIndex: Int) {
        val rendered = AndroidFilesRepository.renderPdfPage(applicationContext, entry, pageIndex)
        if (rendered != null) {
            previewBitmap = rendered.bitmap
            store.setPreviewState(
                QuickPreviewState.Pdf(
                    entry = entry,
                    pageIndex = rendered.pageIndex,
                    pageCount = rendered.pageCount,
                ),
            )
        } else {
            store.setPreviewState(QuickPreviewState.Error(entry, "Unable to render PDF document"))
        }
    }

    private fun stepPdfPage(delta: Int): Boolean {
        val current = store.uiState.value.previewState as? QuickPreviewState.Pdf ?: return false
        val target = (current.pageIndex + delta).coerceIn(0, (current.pageCount - 1).coerceAtLeast(0))
        if (target == current.pageIndex) return false
        previewJob?.cancel()
        previewBitmap = null
        store.setPreviewState(QuickPreviewState.Loading(current.entry))
        previewJob = lifecycleScope.launch {
            loadPdfPage(current.entry, target)
        }
        return true
    }

    private fun closePreview() {
        previewJob?.cancel()
        previewBitmap = null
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
        val targeted = Intent(FilesScanContract.ACTION_SCAN_DOCUMENT)
            .setPackage(FilesScanContract.NATIVE_CAMERA_PACKAGE)
        val launchedTargeted = runCatching {
            scanDocumentLauncher.launch(targeted)
            true
        }.getOrDefault(false)
        if (launchedTargeted) return true

        val fallback = Intent(FilesScanContract.ACTION_SCAN_DOCUMENT)
        val launchedFallback = runCatching {
            scanDocumentLauncher.launch(fallback)
            true
        }.getOrDefault(false)
        if (!launchedFallback) {
            store.setStatusMessage("Alpha Camera scanner is not installed")
        }
        return launchedFallback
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
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        mediaPermissionLauncher.launch(perms)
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
        val hasMedia = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            hasAllFiles
        }
        store.setPermissions(hasAllFiles = hasAllFiles, hasMedia = hasMedia)
        store.setStorageSummary(AndroidFilesRepository.loadStorageSummary())
    }

    private fun refreshHomeOverview() {
        if (!store.uiState.value.hasAllFilesAccess) return
        lifecycleScope.launch {
            val overview = AndroidFilesRepository.loadHomeOverview(applicationContext)
            store.applyHomeOverview(overview)
        }
    }

    private fun refreshActiveListing() {
        val state = store.uiState.value
        listingJob?.cancel()
        listingJob = lifecycleScope.launch {
            store.setLoading(true)
            val entries = AndroidFilesRepository.loadSection(
                context = applicationContext,
                section = state.section,
                directoryPath = state.currentDirectoryPath,
            )
            store.replaceEntries(entries)
        }
    }
}
