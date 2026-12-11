package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhotosActivity : ScreenActionActivity<PhotosScreenFrame>() {
    private val placements = PhotoPlacements { currentScreen() }
    private val frames = PhotosScreenFrames()
    private val mounted = MutableStateFlow<PhotosScreenFrame?>(null)
    private var displayed: PhotosUiState? = null
    private var visit: Any? = null
    private lateinit var contextPublisher: AlphaContextPublisher
    private val store = PhotosStore()
    private val thumbnailCache = PhotoThumbnailCache()

    private var isActivityResumed by mutableStateOf(false)
    private var pendingDeleteUri: String? = null
    private var pendingConfirmLegacyDelete: PhotoItem? by mutableStateOf(null)
    private var mediaObserverRegistered = false
    private var libraryLoadJob: Job? = null

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refreshLibrary()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        syncPermissions(afterRequest = true)
        if (store.uiState.value.permissionState != PhotosPermissionState.DENIED) {
            refreshLibrary()
        }
    }

    private val deleteRequestLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val deleted = pendingDeleteUri
        pendingDeleteUri = null
        if (result.resultCode == Activity.RESULT_OK && deleted != null) {
            store.removeDeletedItem(deleted)
            refreshLibrary()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "photos")
        syncPermissions(afterRequest = false)
        handleIncomingIntent(intent)

        if (store.uiState.value.permissionState != PhotosPermissionState.DENIED) {
            refreshLibrary()
        } else if (store.uiState.value.externalViewItem == null) {
            requestMediaPermissions()
        }

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { PhotosContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.activeViewerUri != null || uiState.selectedAlbumId != null) {
                    when {
                        uiState.isInfoSheetOpen -> store.setInfoSheetOpen(false)
                        uiState.activeViewerUri != null -> store.closeViewer()
                        uiState.selectedAlbumId != null -> store.closeAlbum()
                    }
                }

                CompositionLocalProvider(LocalPhotoPlacements provides placements) {
                    PhotosScreen(
                        uiState = uiState,
                        thumbnailCache = thumbnailCache,
                        pendingConfirmDeleteItem = pendingConfirmLegacyDelete,
                        onSelectTab = store::selectTab,
                        onOpenAlbum = store::openAlbum,
                        onCloseAlbum = store::closeAlbum,
                        onToolsChange = store::setToolsOpen,
                        onSearchExpanded = store::setSearchExpanded,
                        onSearchChange = store::updateSearch,
                        onSelectItem = { item -> handleItemClick(item) },
                        onCloseViewer = store::closeViewer,
                        onStepViewer = { delta -> store.stepViewer(delta) },
                        onShare = { item -> shareItem(item) },
                        onAskAlpha = { item -> askAlphaAboutPhoto(item) },
                        onOpenInfo = { item -> openInfoSheet(item) },
                        onCloseInfo = { store.setInfoSheetOpen(false) },
                        onRequestDelete = { item -> requestDelete(item) },
                        onConfirmLegacyDelete = { item -> performLegacyDelete(item) },
                        onDismissLegacyDelete = { pendingConfirmLegacyDelete = null },
                        onOpenCamera = { openNativeCamera() },
                        onRequestPermissions = { requestMediaPermissions() },
                        onOpenAppSettings = { openAppSettings() },
                        onDismissStatus = { store.setStatusMessage(null) },
                    )
                }

                SideEffect {
                    displayed = uiState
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
        registerMediaObservers()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        syncPermissions(afterRequest = false)
        if (store.uiState.value.permissionState != PhotosPermissionState.DENIED) {
            refreshLibrary()
        }
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        unregisterMediaObservers()
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        thumbnailCache.evictAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        visit = if (topResumed) visit ?: Any() else null
        currentScreen()
    }

    override fun currentScreen(): PhotosScreenFrame? {
        val state = displayed?.takeIf {
            visit != null && it === store.uiState.value && pendingDeleteUri == null && pendingConfirmLegacyDelete == null
        }
        val frame = frames.capture(state, placements.visible())
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: PhotosScreenFrame) = store.photosScreenSurface(state, ::openInfoSheet) { expected, shown ->
        val foreground = visit
        fun confirmed(live: PhotosUiState, drawn: PhotosScreenFrame?): Boolean? {
            if (foreground == null || visit !== foreground) return false
            if (live !== expected && !(expected.isLoadingExif && !live.isLoadingExif &&
                live == expected.copy(isLoadingExif = false, activeExif = live.activeExif))) return false
            return true.takeIf { drawn != null && drawn.state === live && shown(drawn) }
        }
        val result = combine(store.uiState, mounted, ::confirmed).first { it != null }
        true.takeIf { result == true && confirmed(store.uiState.value, currentScreen()) == true }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val segment = verified.parseTarget()?.firstSegment()?.lowercase(java.util.Locale.ROOT)
            val needsLibraryLoad = segment in setOf("newest", "viewer", "item", "photo", "album") &&
                store.uiState.value.permissionState != PhotosPermissionState.DENIED
            if (needsLibraryLoad) {
                lifecycleScope.launch {
                    store.setLoadingLibrary(true)
                    try {
                        val items = MediaStorePhotosRepository.loadLibrary(applicationContext)
                        store.replaceItems(items)
                        PhotosAgentOpenHandler.apply(store, verified)
                    } catch (e: CancellationException) {
                        store.setLoadingLibrary(false)
                        verified.reply(false, null, ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY)
                        throw e
                    } catch (_: Throwable) {
                        store.setLoadingLibrary(false)
                        PhotosAgentOpenHandler.apply(store, verified)
                    }
                }
            } else {
                PhotosAgentOpenHandler.apply(store, verified)
            }
            return
        }
        when (val parsed = PhotosIntentParser.parse(intent.action, intent.dataString, intent.type)) {
            is ParsedPhotosIntent.PickImage -> {
                store.setPickMode(true)
            }
            is ParsedPhotosIntent.ViewMedia -> {
                val uri = runCatching { Uri.parse(parsed.uriString) }.getOrNull() ?: return
                lifecycleScope.launch {
                    val item = MediaStorePhotosRepository.resolveExternalUri(
                        context = applicationContext,
                        uri = uri,
                        fallbackMimeType = parsed.mimeType,
                    )
                    store.openExternalViewItem(item)
                }
            }
            null -> Unit
        }
    }

    private fun handleItemClick(item: PhotoItem) {
        if (store.uiState.value.isPickMode) {
            val result = AlphaIntentUriGrants.buildResultUriIntent(
                uri = Uri.parse(item.uriString),
                label = item.displayName,
            )
            setResult(Activity.RESULT_OK, result)
            finish()
        } else {
            store.openViewer(item.uriString)
        }
    }

    private fun openInfoSheet(item: PhotoItem) {
        store.setInfoSheetOpen(true)
        lifecycleScope.launch {
            val exif = MediaStorePhotosRepository.readExifMetadata(applicationContext, item)
            val state = store.uiState.value
            if (state.isInfoSheetOpen && state.activeViewerUri == item.uriString) store.setLoadedExif(exif)
        }
    }

    private fun shareItem(item: PhotoItem): Boolean {
        val uri = Uri.parse(item.uriString)
        val mime = item.mimeType.ifBlank {
            if (item.kind == MediaKind.VIDEO) "video/*" else "image/*"
        }
        val send = AlphaIntentUriGrants.buildShareSingleIntent(
            uri = uri,
            mimeType = mime,
            label = item.displayName,
        )
        return runCatching {
            startActivity(Intent.createChooser(send, "Share ${item.displayName}"))
            true
        }.getOrDefault(false)
    }

    private fun askAlphaAboutPhoto(item: PhotoItem): Boolean {
        val launched = AskAlphaPhotoLauncher.launch(this, item)
        if (!launched) {
            store.setStatusMessage("Ask Alpha overlay is not installed")
        }
        return launched
    }

    private fun requestDelete(item: PhotoItem): Boolean {
        val uri = Uri.parse(item.uriString)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return runCatching {
                val pendingIntent = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                pendingDeleteUri = item.uriString
                deleteRequestLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build(),
                )
                true
            }.getOrElse {
                pendingDeleteUri = null
                pendingConfirmLegacyDelete = item
                true
            }
        }
        pendingConfirmLegacyDelete = item
        return true
    }

    private fun performLegacyDelete(item: PhotoItem) {
        pendingConfirmLegacyDelete = null
        lifecycleScope.launch {
            val deletedRows = withContext(Dispatchers.IO) {
                runCatching { contentResolver.delete(Uri.parse(item.uriString), null, null) }.getOrDefault(0)
            }
            if (deletedRows > 0) {
                store.removeDeletedItem(item.uriString)
            } else {
                store.setStatusMessage("Unable to delete item")
            }
        }
    }

    private fun openNativeCamera(): Boolean {
        val cameraLaunch = packageManager.getLaunchIntentForPackage(NATIVE_CAMERA_PACKAGE)
            ?: Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        return runCatching {
            startActivity(cameraLaunch)
            true
        }.getOrDefault(false)
    }

    private fun refreshLibrary() {
        libraryLoadJob?.cancel()
        libraryLoadJob = lifecycleScope.launch {
            store.setLoadingLibrary(true)
            try {
                val items = MediaStorePhotosRepository.loadLibrary(applicationContext)
                store.replaceItems(items)
            } catch (e: CancellationException) {
                if (libraryLoadJob === coroutineContext[Job]) store.setLoadingLibrary(false)
                throw e
            } catch (_: Throwable) {
                store.setLoadingLibrary(false)
            }
        }
    }

    private fun syncPermissions(afterRequest: Boolean) {
        val state = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                val hasImages = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
                val hasVideos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
                val hasSelected = hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                when {
                    hasImages || hasVideos -> PhotosPermissionState.FULL
                    hasSelected -> PhotosPermissionState.PARTIAL
                    else -> PhotosPermissionState.DENIED
                }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                val hasImages = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
                val hasVideos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
                if (hasImages || hasVideos) PhotosPermissionState.FULL else PhotosPermissionState.DENIED
            }
            else -> {
                if (hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    PhotosPermissionState.FULL
                } else {
                    PhotosPermissionState.DENIED
                }
            }
        }
        val primaryPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val permanentlyDenied = afterRequest &&
            state == PhotosPermissionState.DENIED &&
            !shouldShowRequestPermissionRationale(primaryPerm)
        store.setPermissionState(state, permanentlyDenied)
    }

    private fun requestMediaPermissions() {
        val permissions = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(permissions)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        runCatching { startActivity(intent) }
    }

    private fun registerMediaObservers() {
        if (mediaObserverRegistered) return
        runCatching {
            contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
            contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
            mediaObserverRegistered = true
        }
    }

    private fun unregisterMediaObservers() {
        if (!mediaObserverRegistered) return
        runCatching { contentResolver.unregisterContentObserver(mediaObserver) }
        mediaObserverRegistered = false
    }

    companion object {
        const val NATIVE_CAMERA_PACKAGE = "ai.alphacompute.native.camera"
    }
}
