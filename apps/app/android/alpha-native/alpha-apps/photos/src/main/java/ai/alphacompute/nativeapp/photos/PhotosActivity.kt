package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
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
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PhotosTask : ViewModel() {
    var place: PhotosPlace? = null
    var external: ParsedPhotosIntent.ViewMedia? = null
}

class PhotosActivity : ScreenActionActivity<PhotosScreenFrame>() {
    private val placements = PhotoPlacements { currentScreen() }
    private val frames = PhotosScreenFrames()
    private var displayed: PhotosUiState? = null
    private var visit: Any? = null
    private lateinit var contextPublisher: AlphaContextPublisher
    private val task by viewModels<PhotosTask>()
    private val store = PhotosStore()
    private var watching: Job? = null
    private var confirming: Job? = null
    private val thumbnailCache = PhotoThumbnailCache()

    private var isActivityResumed by mutableStateOf(false)
    private var pendingDeleteUri: String? = null
    private var pendingConfirmLegacyDelete: PhotoItem? by mutableStateOf(null)
    private var mediaObserverRegistered = false
    private var libraryLoadJob: Job? = null
    private var activeScope: PhotosScope? = null
    private var externalLoadJob: Job? = null
    private var pendingOpen: VerifiedAgentOpen? = null
    private var pendingRevision = 0L
    private var pendingExternal: ParsedPhotosIntent.ViewMedia? = null

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refreshLibrary()
        }
    }

    private val requests by lazy { getSharedPreferences("permission_requests", MODE_PRIVATE) }

    private var requestingMedia = false
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        requestingMedia = false
        syncPermissions()
        if (isActivityResumed && store.uiState.value.permissionState.readable) {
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
        syncPermissions()
        if (savedInstanceState == null && lastNonConfigurationInstance == null) {
            handleIncomingIntent(intent)
        } else {
            if (PhotosIntentParser.parse(intent.action, intent.dataString, intent.type) is ParsedPhotosIntent.PickImage) {
                store.setPickMode(true)
            } else if (AlphaCrossAppIntents.isUnlocked(this)) {
                store.returnTo(task.place)
                pendingExternal = task.external
                pendingRevision = store.navigationRevision
            }
            task.place = null
            task.external = null
        }

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { PhotosContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, uiState.externalViewItem) {
                    val item = uiState.externalViewItem ?: return@LaunchedEffect
                    while (isActive && isActivityResumed && store.uiState.value.externalViewItem === item) {
                        if (!canUseExternal(item)) break
                        delay(1_000L)
                    }
                }

                LaunchedEffect(uiState.infoRequest, uiState.isLoadingExif, uiState.activeViewerUri) {
                    val item = uiState.activeViewerItem
                    if (uiState.isLoadingExif && item != null) {
                        val metadata = MediaStorePhotosRepository.readExifMetadata(applicationContext, item)
                        if (canUseExternal(item)) store.setLoadedExif(uiState.infoRequest, item.uriString, metadata)
                    }
                }

                PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot)

                BackHandler(enabled = uiState.activeViewerUri != null || uiState.selectedAlbumId != null) {
                    when {
                        uiState.isInfoSheetOpen -> store.setInfoSheetOpen(false)
                        uiState.activeViewerUri != null -> store.closeViewer()
                        uiState.selectedAlbumId != null -> store.closeAlbum()
                    }
                }

                val shownAccess = uiState.access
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
                        onRequestPermissions = { requestMediaPermissions(shownAccess) },
                        onOpenAppSettings = { openAppSettings() },
                        onRetryLibrary = ::refreshLibrary,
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
        syncPermissions()
        resolvePendingExternal()
        if (store.uiState.value.permissionState.readable) {
            refreshLibrary()
        }
    }

    override fun onPause() {
        isActivityResumed = false
        libraryLoadJob?.cancel()
        currentScreen()
        refusePendingOpen()
        externalLoadJob?.cancel()
        val external = store.uiState.value.externalViewItem
        if (external != null) {
            pendingExternal = ParsedPhotosIntent.ViewMedia(external.uriString, external.mimeType)
            store.closeViewer()
            pendingRevision = store.navigationRevision
            thumbnailCache.evictAll()
            pendingConfirmLegacyDelete = null
        }
        if (!AlphaCrossAppIntents.isUnlocked(this)) syncPermissions(null)
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        unregisterMediaObservers()
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        if (isChangingConfigurations && !isFinishing && AlphaCrossAppIntents.isUnlocked(this)) {
            task.external = pendingExternal?.takeIf { pendingRevision == store.navigationRevision }
            if (task.external == null) task.place = store.place()
        }
        refusePendingOpen()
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
            isActivityResumed && visit != null && it === store.uiState.value && pendingDeleteUri == null &&
                pendingConfirmLegacyDelete == null && pendingExternal == null && pendingOpen == null
        }
        val frame = frames.capture(state, placements.visible(rowViewportBottom()))
        screenRendered(frame)
        return frame
    }

    override fun describeScreen(state: PhotosScreenFrame) = store.photosScreenSurface(state, ::openInfoSheet) { expected, shown ->
        val foreground = visit ?: return@photosScreenSurface null
        while (visit === foreground) {
            val live = store.uiState.value
            if (live !== expected && !(expected.isLoadingExif && !live.isLoadingExif &&
                live == expected.copy(isLoadingExif = false, activeExif = live.activeExif))) break
            val drawn = currentScreen()
            if (drawn != null && drawn.state === live && shown(drawn)) return@photosScreenSurface true
            awaitFrame()
        }
        null
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        refusePendingOpen()
        externalLoadJob?.cancel()
        pendingExternal = null
        if (store.uiState.value.externalViewItem != null) {
            store.closeViewer()
            thumbnailCache.evictAll()
        }
        store.setPickMode(false)
        pendingRevision = store.navigationRevision
        AlphaNativeAgentOpenActivity.consumeLiveHandoff(intent)?.let { verified ->
            if (!verified.admissionCurrent() || !AlphaCrossAppIntents.isUnlocked(this)) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return
            }
            val scope = libraryScope()
            val changed = scope != activeScope
            if (changed) syncPermissions(scope)
            val readable = store.uiState.value.permissionState.readable
            if (readable && (changed || !isActivityResumed)) store.beginLibraryRead()
            if (readable && verified.parseTarget()?.let(PhotosAgentOpenHandler::requiresLibrary) == true) {
                pendingOpen = verified
                watching = lifecycleScope.launch {
                    verified.awaitAdmissionLost()
                    if (pendingOpen === verified) refusePendingOpen()
                }
            } else {
                PhotosAgentOpenHandler.apply(store, verified)
            }
            if (isActivityResumed && readable && (changed || pendingOpen != null)) refreshLibrary()
            return
        }
        when (val parsed = PhotosIntentParser.parse(intent.action, intent.dataString, intent.type)) {
            is ParsedPhotosIntent.PickImage -> {
                store.setPickMode(true)
            }
            is ParsedPhotosIntent.ViewMedia -> {
                pendingExternal = parsed
                if (isActivityResumed) resolvePendingExternal()
            }
            null -> Unit
        }
    }

    private fun hasExternalRead(uri: Uri): Boolean {
        if (!AlphaCrossAppIntents.isUnlocked(this)) return false
        if (uri.scheme != "content" || uri.authority.isNullOrBlank()) return false
        val explicit = checkUriPermission(
            uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        if (explicit) return true
        if (uri.authority != MediaStore.AUTHORITY) return false
        val path = uri.pathSegments
        if (path.size != 4 || path[2] != "media" || path[3].toLongOrNull() == null) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        return when (path[1]) {
            "images" -> hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
            "video" -> hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
            else -> false
        }
    }

    private fun canUseExternal(item: PhotoItem): Boolean {
        val state = store.uiState.value
        if (state.externalViewItem !== item) {
            val scope = libraryScope()
            if (scope == activeScope) return state.items.any { it === item }
            syncPermissions(scope)
            if (store.uiState.value.permissionState.readable) refreshLibrary()
            return false
        }
        if (hasExternalRead(Uri.parse(item.uriString))) return true
        store.closeViewer()
        thumbnailCache.evictAll()
        pendingConfirmLegacyDelete = null
        contextPublisher.clear()
        store.setStatusMessage("Photo access has expired.")
        return false
    }

    private fun resolvePendingExternal() {
        val request = pendingExternal ?: return
        if (store.uiState.value.permissionState == PhotosPermissionState.LOCKED) return
        val revision = pendingRevision
        val uri = Uri.parse(request.uriString)
        externalLoadJob?.cancel()
        externalLoadJob = lifecycleScope.launch {
            val item = if (hasExternalRead(uri)) {
                MediaStorePhotosRepository.resolveExternalUri(applicationContext, uri, request.mimeType)
            } else null
            if (pendingExternal !== request || !isActivityResumed) return@launch
            pendingExternal = null
            if (store.navigationRevision != revision) return@launch
            if (item != null && hasExternalRead(uri)) store.openExternalViewItem(item)
            else store.setStatusMessage("Cannot open this photo or video.")
        }
    }

    private fun handleItemClick(item: PhotoItem) {
        if (!canUseExternal(item)) return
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
        if (store.uiState.value.activeViewerItem === item && canUseExternal(item)) store.setInfoSheetOpen(true)
    }

    private fun shareItem(item: PhotoItem): Boolean {
        if (!canUseExternal(item)) return false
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
        if (!canUseExternal(item)) return false
        val launched = AskAlphaPhotoLauncher.launch(this, item)
        if (!launched) {
            store.setStatusMessage("Ask Alpha overlay is not installed")
        }
        return launched
    }

    private fun requestDelete(item: PhotoItem): Boolean {
        if (!canUseExternal(item)) return false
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
        if (!canUseExternal(item)) return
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
        watching?.cancel()
        watching = null
        confirming?.cancel()
        confirming = null
        val pending = pendingOpen ?: return
        pendingOpen = null
        pending.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
    }

    private fun refreshLibrary() {
        if (!isActivityResumed) return
        libraryLoadJob?.cancel()
        val scope = libraryScope()
        if (scope != activeScope) syncPermissions(scope)
        if (scope == null || !scope.permission.readable) {
            refusePendingOpen()
            return
        }
        libraryLoadJob = lifecycleScope.launch {
            store.beginLibraryRead()
            try {
                val items = MediaStorePhotosRepository.loadLibrary(applicationContext, scope)
                val current = libraryScope()
                if (scope != current) {
                    syncPermissions(current, readFailed = true)
                    return@launch
                }
                store.replaceItems(items)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) syncPermissions(readFailed = true)
                return@launch
            }
            val pending = pendingOpen ?: return@launch
            if (!isActivityResumed || !pending.admissionCurrent() || scope != libraryScope()) {
                refusePendingOpen()
                return@launch
            }
            watching?.cancel()
            watching = null
            pendingOpen = null
            PhotosAgentOpenHandler.apply(store, pending, pendingRevision) { item, result ->
                confirmViewer(pending, item, result)
            }
        }
    }

    private fun confirmViewer(pending: VerifiedAgentOpen, item: PhotoItem, result: String) {
        val revision = store.navigationRevision
        confirming = lifecycleScope.launch {
            var visible = false
            try {
                while (isActive && isActivityResumed && pending.admissionCurrent() &&
                    store.navigationRevision == revision && store.uiState.value.activeViewerItem === item
                ) {
                    if (currentScreen()?.opened(item) == true && canUseExternal(item)) {
                        visible = true
                        break
                    }
                    awaitFrame()
                }
            } finally {
                if (visible) pending.reply(true, result, null)
                else pending.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            }
        }
    }

    private fun libraryScope(): PhotosScope? {
        if (!AlphaCrossAppIntents.isUnlocked(this)) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val granted = hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
            return PhotosScope(granted, granted)
        }
        return PhotosScope(
            images = hasPermission(Manifest.permission.READ_MEDIA_IMAGES),
            videos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO),
            selected = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
        )
    }

    private fun syncPermissions(scope: PhotosScope? = libraryScope(), readFailed: Boolean = false) {
        activeScope = scope
        val state = scope?.permission ?: PhotosPermissionState.LOCKED
        if (state != PhotosPermissionState.FULL || readFailed) {
            libraryLoadJob?.cancel()
            thumbnailCache.evictAll()
            pendingConfirmLegacyDelete = null
            if (!state.readable || readFailed) refusePendingOpen()
        }
        val external = store.uiState.value.externalViewItem
        val granted = external != null && hasExternalRead(Uri.parse(external.uriString))
        if (external != null && !granted) thumbnailCache.evictAll()
        store.setPermissionState(
            state,
            askedLibrary = requests.getBoolean("library", false),
            externalReadGranted = granted,
            readFailed = readFailed,
            supportsReselection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        )
    }

    private fun requestMediaPermissions(shown: PhotosAccess?) {
        if (requestingMedia || !isActivityResumed || !hasWindowFocus() || !AlphaCrossAppIntents.isUnlocked(this)) return
        syncPermissions()
        if (shown != store.uiState.value.access) {
            refreshLibrary()
            return
        }
        if (shown != PhotosAccess.ASK && shown != PhotosAccess.RESELECT) return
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
        requests.edit().putBoolean("library", true).apply()
        requestingMedia = true
        permissionLauncher.launch(permissions)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        if (!isActivityResumed || !AlphaCrossAppIntents.isUnlocked(this)) return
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
