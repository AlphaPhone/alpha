package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class CameraActivity : ScreenActionActivity<CameraUiState>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var cameraController: CameraXController
    private val store = CameraStore()

    private var previewViewRef: PreviewView? by mutableStateOf(null)
    private var lastThumbnailBitmap: Bitmap? by mutableStateOf(null)
    private var isActivityResumed by mutableStateOf(false)
    private var countdownJob: Job? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        syncPermissions(afterRequest = true)
        if (store.uiState.value.hasCameraPermission) {
            refreshLatestMedia()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "camera")
        cameraController = CameraXController(applicationContext)
        handleIncomingIntent(intent)
        syncPermissions(afterRequest = false)

        if (!store.uiState.value.hasCameraPermission) {
            requestCameraPermissions()
        }

        setContent {
            AlphaAppTheme(themeMode = AlphaThemeMode.InkDark) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { CameraContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                LaunchedEffect(
                    previewViewRef,
                    uiState.hasCameraPermission,
                    uiState.mode,
                    uiState.lens,
                ) {
                    val view = previewViewRef ?: return@LaunchedEffect
                    if (!uiState.hasCameraPermission) return@LaunchedEffect
                    cameraController.bind(
                        lifecycleOwner = this@CameraActivity,
                        previewView = view,
                        mode = uiState.mode,
                        lens = uiState.lens,
                        flashMode = uiState.flashMode,
                        onCapabilities = { hasBack, hasFront, hasFlash, minZoom, maxZoom, currentZoom ->
                            store.updateHardwareCapabilities(
                                hasBackCamera = hasBack,
                                hasFrontCamera = hasFront,
                                hasFlashUnit = hasFlash,
                                minZoomRatio = minZoom,
                                maxZoomRatio = maxZoom,
                                currentZoomRatio = currentZoom,
                            )
                        },
                        onError = { message ->
                            store.setErrorMessage(message)
                        },
                    )
                }

                LaunchedEffect(uiState.flashMode, uiState.mode, uiState.isCameraReady) {
                    if (uiState.isCameraReady) {
                        cameraController.applyFlash(uiState.mode, uiState.flashMode)
                    }
                }

                LaunchedEffect(uiState.zoomRatio, uiState.isCameraReady) {
                    if (uiState.isCameraReady) {
                        cameraController.applyZoom(uiState.zoomRatio)
                    }
                }

                CameraScreen(
                    uiState = uiState,
                    lastThumbnail = lastThumbnailBitmap,
                    onPreviewViewReady = { previewViewRef = it },
                    onTapFocus = { xPx, yPx, widthPx, heightPx ->
                        cameraController.focusAt(xPx, yPx)
                        store.showFocusIndicator(xPx / widthPx, yPx / heightPx)
                    },
                    onPinchZoom = { factor ->
                        val next = store.scaleZoomBy(factor)
                        cameraController.applyZoom(next)
                    },
                    onSelectMode = { mode -> store.selectMode(mode) },
                    onTriggerShutter = { triggerShutterAction() },
                    onSwitchLens = { store.switchLens() },
                    onCycleFlash = { store.cycleFlash() },
                    onCycleTimer = { store.cycleTimer() },
                    onSelectZoomPreset = { preset ->
                        val next = store.applyZoomPreset(preset)
                        cameraController.applyZoom(next)
                    },
                    onOpenGallery = { openPhotosGallery() },
                    onRequestPermissions = { requestCameraPermissions() },
                    onOpenAppSettings = { openAppSettings() },
                    onCancelExternalCapture = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onDismissStatus = { store.setStatusMessage(null) },
                    onClearFocus = { store.clearFocusIndicator() },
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
        syncPermissions(afterRequest = false)
        if (store.uiState.value.hasCameraPermission && !store.uiState.value.launchMode.isSecure) {
            refreshLatestMedia()
        }
    }

    override fun onPause() {
        isActivityResumed = false
        cancelCountdown()
        if (store.uiState.value.isRecordingVideo) {
            cameraController.stopVideoRecording()
        }
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        cancelCountdown()
        cameraController.release()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (store.uiState.value.hasCameraPermission) {
                triggerShutterAction()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun currentScreen(): CameraUiState = store.uiState.value

    override fun describeScreen(state: CameraUiState) = store.cameraScreenSurface(
        state = state,
        onTriggerShutter = ::triggerShutterAction,
        onOpenGallery = ::openPhotosGallery,
        onRequestPermission = {
            requestCameraPermissions()
            true
        },
    )

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            CameraAgentOpenHandler.apply(store, verified)
            return
        }
        val outputUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri::class.java)
        } else {
            intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT)
        }
        val facingExtra = if (intent.hasExtra("android.intent.extras.CAMERA_FACING")) {
            intent.getIntExtra("android.intent.extras.CAMERA_FACING", -1).takeIf { it >= 0 }
        } else {
            null
        }
        val frontRequested = intent.getBooleanExtra("android.intent.extras.LENS_FACING_FRONT", false) ||
            intent.getBooleanExtra("android.intent.extra.USE_FRONT_CAMERA", false)

        val parsed = CameraIntentParser.parse(
            action = intent.action,
            outputUriString = outputUri?.toString(),
            requestedFrontCamera = frontRequested,
            cameraFacingExtra = facingExtra,
        )
        store.applyLaunchIntent(parsed)
        if (parsed.launchMode.isSecure) {
            setShowWhenLocked(true)
        }
    }

    private fun syncPermissions(afterRequest: Boolean) {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        val hasAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val permanentlyDenied = afterRequest && !hasCamera &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        store.updatePermissions(
            hasCamera = hasCamera,
            hasAudio = hasAudio,
            permanentlyDenied = permanentlyDenied,
        )
    }

    private fun requestCameraPermissions() {
        val requested = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        permissionLauncher.launch(requested.toTypedArray())
    }

    private fun openAppSettings() {
        val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        runCatching { startActivity(settingsIntent) }
    }

    private fun triggerShutterAction(): Boolean {
        val state = store.uiState.value
        if (!state.hasCameraPermission || state.isCapturingPhoto) return false

        if (state.countdownRemainingSec != null) {
            cancelCountdown()
            return true
        }

        if (state.mode == CameraMode.VIDEO) {
            if (state.isRecordingVideo) {
                cameraController.stopVideoRecording()
                return true
            }
            if (state.timerOption.seconds > 0) {
                startCountdown(state.timerOption.seconds) { beginVideoRecording() }
            } else {
                beginVideoRecording()
            }
            return true
        }

        if (state.timerOption.seconds > 0) {
            startCountdown(state.timerOption.seconds) { executePhotoCapture() }
        } else {
            executePhotoCapture()
        }
        return true
    }

    private fun startCountdown(seconds: Int, onComplete: () -> Unit) {
        cancelCountdown()
        countdownJob = lifecycleScope.launch {
            for (remaining in seconds downTo 1) {
                store.setCountdown(remaining)
                delay(1_000L)
            }
            store.setCountdown(null)
            onComplete()
        }
    }

    private fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        store.setCountdown(null)
    }

    private fun executePhotoCapture() {
        val state = store.uiState.value
        val outputUri = state.externalOutputUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val needsInlineThumb = state.launchMode == CameraLaunchMode.IMAGE_CAPTURE && outputUri == null
        store.markPhotoCaptureStarted()
        cameraController.takePhoto(
            externalOutputUri = outputUri,
            includeInlineThumbnail = needsInlineThumb,
            onSaved = { outcome ->
                store.markPhotoCaptured(outcome.uri.toString())
                lifecycleScope.launch {
                    lastThumbnailBitmap = outcome.thumbnail
                        ?: LatestMediaLoader.loadThumbnailForUri(applicationContext, outcome.uri.toString())
                }
                if (state.launchMode == CameraLaunchMode.IMAGE_CAPTURE) {
                    val resultIntent = Intent().apply {
                        data = outcome.uri
                        if (needsInlineThumb && outcome.thumbnail != null) {
                            putExtra("data", outcome.thumbnail)
                        }
                    }
                    setResult(Activity.RESULT_OK, resultIntent)
                    finish()
                }
            },
            onError = { message ->
                store.markPhotoCaptureFailed(message)
            },
        )
    }

    private fun beginVideoRecording() {
        val state = store.uiState.value
        val outputUri = state.externalOutputUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        cameraController.startVideoRecording(
            externalOutputUri = outputUri,
            onStarted = { store.markVideoRecordingStarted() },
            onElapsedSec = { sec -> store.updateRecordingElapsed(sec) },
            onFinished = { savedUri ->
                store.markVideoRecordingStopped(savedUri?.toString())
                if (savedUri != null) {
                    lifecycleScope.launch {
                        lastThumbnailBitmap = LatestMediaLoader.loadThumbnailForUri(
                            applicationContext,
                            savedUri.toString(),
                        )
                    }
                }
                if (state.launchMode == CameraLaunchMode.VIDEO_CAPTURE && savedUri != null) {
                    val resultIntent = Intent().setData(savedUri)
                    setResult(Activity.RESULT_OK, resultIntent)
                    finish()
                }
            },
            onError = { message ->
                store.markVideoRecordingFailed(message)
            },
        )
    }

    private fun refreshLatestMedia() {
        lifecycleScope.launch {
            val loaded = LatestMediaLoader.loadLatest(applicationContext)
            if (loaded != null) {
                store.updateLatestMedia(loaded.media)
                lastThumbnailBitmap = loaded.bitmap
            }
        }
    }

    private fun openPhotosGallery(): Boolean {
        val latest = store.uiState.value.lastCapturedMedia
        if (latest != null) {
            val nativePhotos = Intent(Intent.ACTION_VIEW).apply {
                setPackage(NATIVE_PHOTOS_PACKAGE)
                setDataAndType(
                    Uri.parse(latest.uriString),
                    if (latest.isVideo) "video/*" else "image/*",
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (runCatching { startActivity(nativePhotos); true }.getOrDefault(false)) {
                return true
            }
        }
        val launchPhotos = packageManager.getLaunchIntentForPackage(NATIVE_PHOTOS_PACKAGE)
        if (launchPhotos != null && runCatching { startActivity(launchPhotos); true }.getOrDefault(false)) {
            return true
        }
        if (latest != null) {
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse(latest.uriString),
                    if (latest.isVideo) "video/*" else "image/*",
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return runCatching { startActivity(fallback); true }.getOrDefault(false)
        }
        store.setStatusMessage("No photos captured yet")
        return false
    }

    companion object {
        const val NATIVE_PHOTOS_PACKAGE: String = "ai.alphacompute.native.photos"
    }
}
