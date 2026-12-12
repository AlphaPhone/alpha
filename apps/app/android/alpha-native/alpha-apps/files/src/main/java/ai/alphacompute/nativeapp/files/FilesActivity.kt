package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class FilesActivity : ScreenActionActivity<FilesUiState>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var thumbnailLoader: FilesThumbnailLoader
    private val store = FilesStore()

    private var previewBitmap by mutableStateOf<Bitmap?>(null)
    private var isActivityResumed by mutableStateOf(false)
    private var pendingDeleteEntryId: String? = null
    private var listingJob: Job? = null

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
                        uiState.previewState != null -> closePreview()
                        uiState.selectedInfoEntry != null -> store.closeInfo()
                        uiState.canNavigateUp -> {
                            if (store.navigateUp()) refreshActiveListing()
                        }
                        !uiState.isHomeScreen && !uiState.isOpenDocumentMode -> {
                            store.returnToHome()
                            refreshHomeOverview()
                        }
                    }
                }

                FilesScreen(
                    uiState = uiState,
                    previewBitmap = previewBitmap,
                    thumbnailLoader = thumbnailLoader,
                    onSelectSection = { section ->
                        store.selectSection(section)
                        refreshActiveListing()
                    },
                    onOpenAllFiles = {
                        store.navigateToDirectory(store.uiState.value.rootPath)
                        refreshActiveListing()
                    },
                    onReturnHome = {
                        store.returnToHome()
                        refreshHomeOverview()
                    },
                    onNavigateBreadcrumb = { path ->
                        store.navigateToDirectory(path)
                        refreshActiveListing()
                    },
                    onNavigateUp = {
                        if (store.navigateUp()) {
                            refreshActiveListing()
                        } else if (!store.uiState.value.isOpenDocumentMode) {
                            store.returnToHome()
                            refreshHomeOverview()
                        }
                    },
                    onSearchChange = store::updateSearch,
                    onSelectSort = store::selectSort,
                    onToggleLayout = store::toggleLayoutMode,
                    onRefresh = {
                        syncPermissions()
                        refreshHomeOverview()
                        refreshActiveListing()
                    },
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
                    onOpenNewFolder = { store.setNewFolderDialogOpen(true) },
                    onOpenNewFolderFromHome = {
                        store.openNewFolderFromHome()
                        refreshActiveListing()
                    },
                    onConfirmNewFolder = { name -> performCreateFolder(name) },
                    onDismissNewFolder = { store.setNewFolderDialogOpen(false) },
                    onScanDocument = { launchDocumentScanner() },
                    onOpenSafPicker = { launchSafPicker() },
                    onRequestAllFilesAccess = { launchAllFilesAccessSettings() },
                    onRequestMediaPermissions = { requestMediaPermissions() },
                    onDismissStatus = { store.setStatusMessage(null) },
                )

                SideEffect {
                    screenRendered(currentScreen())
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
        thumbnailLoader.clear()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): FilesUiState = store.uiState.value

    override fun describeScreen(state: FilesUiState) = store.filesScreenSurface(
        state = state,
        onScanDocument = ::launchDocumentScanner,
        onOpenSafPicker = ::launchSafPicker,
        onOpenExternal = ::openWithSystemViewer,
        onShare = ::shareEntry,
        onPreview = { entry ->
            openBuiltInPreview(entry)
            true
        },
        onPdfPageStep = ::stepPdfPage,
        onSelectSection = { section ->
            store.selectSection(section)
            refreshActiveListing()
            true
        },
        onNavigateUp = {
            val moved = store.navigateUp()
            if (moved) refreshActiveListing()
            moved
        },
    )

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val target = verified.parseTarget()
            val segment = target?.firstSegment()?.lowercase(java.util.Locale.ROOT)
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
                            val rawPath = target.queryOrPayload("path")?.trim()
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

    private fun openBuiltInPreview(entry: FileEntry) {
        previewBitmap = null
        store.setPreviewState(QuickPreviewState.Loading(entry))
        lifecycleScope.launch {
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
        lifecycleScope.launch {
            loadPdfPage(current.entry, target)
        }
        return true
    }

    private fun closePreview() {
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
            try {
                val entries = AndroidFilesRepository.loadSection(
                    context = applicationContext,
                    section = state.section,
                    directoryPath = state.currentDirectoryPath,
                )
                store.replaceEntries(entries)
            } catch (e: CancellationException) {
                store.setLoading(false)
                throw e
            } catch (_: Throwable) {
                store.setLoading(false)
            }
        }
    }
}
