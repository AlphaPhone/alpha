package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhotosActivity : ScreenActionActivity<PhotosUiState>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private val store = PhotosStore()
    private val thumbnailCache = PhotoThumbnailCache()

    private var isActivityResumed by mutableStateOf(false)
    private var pendingDeleteUri: String? = null
    private var pendingConfirmLegacyDelete: PhotoItem? by mutableStateOf(null)
    private var mediaObserverRegistered = false
    private var libraryLoadJob: Job? = null
    private var externalLoadJob: Job? = null
    private var pendingOpen: VerifiedAgentOpen? = null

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

        if (store.uiState.value.permissionState == PhotosPermissionState.DENIED && intent.action != Intent.ACTION_VIEW) {
            requestMediaPermissions()
        }

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { PhotosContextBuilder.fromState(uiState) }

                LaunchedEffect(uiState.infoRequest, uiState.isLoadingExif, uiState.activeViewerUri) {
                    val item = uiState.activeViewerItem
                    if (uiState.isLoadingExif && item != null) {
                        val metadata = MediaStorePhotosRepository.readExifMetadata(applicationContext, item)
                        store.setLoadedExif(uiState.infoRequest, item.uriString, metadata)
                    }
                }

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

                PhotosScreen(
                    uiState = uiState,
                    thumbnailCache = thumbnailCache,
                    pendingConfirmDeleteItem = pendingConfirmLegacyDelete,
                    onSelectTab = store::selectTab,
                    onOpenAlbum = store::openAlbum,
                    onCloseAlbum = store::closeAlbum,
                    onSearchChange = store::updateSearch,
                    onSelectItem = { item -> handleItemClick(item) },
                    onCloseViewer = store::closeViewer,
                    onStepViewer = { delta -> store.stepViewer(delta) },
                    onShare = { item -> shareItem(item) },
                    onAskAlpha = { item -> askAlphaAboutPhoto(item) },
                    onOpenInfo = { store.setInfoSheetOpen(true) },
                    onCloseInfo = { store.setInfoSheetOpen(false) },
                    onRequestDelete = { item -> requestDelete(item) },
                    onConfirmLegacyDelete = { item -> performLegacyDelete(item) },
                    onDismissLegacyDelete = { pendingConfirmLegacyDelete = null },
                    onOpenCamera = { openNativeCamera() },
                    onRequestPermissions = { requestMediaPermissions() },
                    onOpenAppSettings = { openAppSettings() },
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
        refusePendingOpen()
        thumbnailCache.evictAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): PhotosUiState = store.uiState.value

    override fun describeScreen(state: PhotosUiState) = store.photosScreenSurface(
        state = state,
        onShare = ::shareItem,
        onAskAlpha = ::askAlphaAboutPhoto,
        onRequestDelete = ::requestDelete,
        onOpenCamera = ::openNativeCamera,
        onRequestPermission = {
            requestMediaPermissions()
            true
        },
    )

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        refusePendingOpen()
        externalLoadJob?.cancel()
        store.setPickMode(false)
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val segment = verified.parseTarget()?.firstSegment()?.lowercase(java.util.Locale.ROOT)
            val needsLibraryLoad = segment in setOf("newest", "viewer", "item", "photo", "album") &&
                store.uiState.value.permissionState != PhotosPermissionState.DENIED
            if (needsLibraryLoad) {
                pendingOpen = verified
                if (isActivityResumed) refreshLibrary()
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
                if (uri.scheme != "content") return
                externalLoadJob = lifecycleScope.launch {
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

    private fun refusePendingOpen() {
        val pending = pendingOpen ?: return
        pendingOpen = null
        pending.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
    }

    private fun refreshLibrary() {
        libraryLoadJob?.cancel()
        if (store.uiState.value.permissionState == PhotosPermissionState.DENIED) {
            refusePendingOpen()
            return
        }
        libraryLoadJob = lifecycleScope.launch {
            store.setLoadingLibrary(true)
            try {
                store.replaceItems(MediaStorePhotosRepository.loadLibrary(applicationContext))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                store.setLoadingLibrary(false)
                refusePendingOpen()
                return@launch
            }
            val pending = pendingOpen ?: return@launch
            pendingOpen = null
            PhotosAgentOpenHandler.apply(store, pending)
        }
    }

    private fun syncPermissions(afterRequest: Boolean) {
        val state = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                val hasImages = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
                val hasVideos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
                val hasSelected = hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                when {
                    hasImages && hasVideos -> PhotosPermissionState.FULL
                    hasSelected || hasImages || hasVideos -> PhotosPermissionState.PARTIAL
                    else -> PhotosPermissionState.DENIED
                }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                val hasImages = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
                val hasVideos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
                when {
                    hasImages && hasVideos -> PhotosPermissionState.FULL
                    hasImages || hasVideos -> PhotosPermissionState.PARTIAL
                    else -> PhotosPermissionState.DENIED
                }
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
        if (state != PhotosPermissionState.FULL) {
            libraryLoadJob?.cancel()
            thumbnailCache.evictAll()
            pendingConfirmLegacyDelete = null
            if (state == PhotosPermissionState.DENIED) refusePendingOpen()
        }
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
