package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CameraActivity : ScreenActionActivity<CameraScreenFrame>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var cameraController: CameraXController
    private val store = CameraStore()

    private var previewViewRef: PreviewView? by mutableStateOf(null)
    private var lastThumbnailBitmap: Bitmap? by mutableStateOf(null)
    private var isActivityResumed by mutableStateOf(false)
    private var pendingAgentCapture by mutableStateOf<VerifiedAgentOpen?>(null)
    private var inFlightAgentCapture: VerifiedAgentOpen? = null
    private var boundMode by mutableStateOf<CameraMode?>(null)
    private var boundLens by mutableStateOf<CameraLens?>(null)
    private val frames = CameraPreviewFrames()
    private val mounts = ScreenPlacements(Unit) { publishPreview() }
    private var visit: CameraPreviewVisit? = null
    private var displayedState: CameraUiState? = null
    private var boundPreview by mutableStateOf<PreviewView?>(null)
    private var appliedFlash: Pair<PreviewView, FlashMode>? = null
    private var appliedZoom: Pair<PreviewView, Float>? = null
    private var countdownJob: Job? = null
    private var permissionRequestLaunchedInCreate = false

    private val scanCacheDir: File
        get() = File(cacheDir, "doc_scans")

    private val qrAnalyzer by lazy {
        CameraQrAnalyzer(
            isEnabled = {
                val state = store.uiState.value
                isActivityResumed &&
                    state.hasCameraPermission &&
                    state.qrScanEnabled &&
                    state.mode == CameraMode.PHOTO &&
                    !state.launchMode.isSecure &&
                    !state.isCapturingPhoto &&
                    state.countdownRemainingSec == null
            },
            onCodeDetected = { detected ->
                runOnUiThread {
                    store.onCodeDetected(detected)
                }
            },
        )
    }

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
        syncPermissions(afterRequest = false)
        handleIncomingIntent(intent)

        if (!store.uiState.value.hasCameraPermission && !permissionRequestLaunchedInCreate) {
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

                LaunchedEffect(uiState.detectedCode?.detectedAtMs) {
                    val code = uiState.detectedCode ?: return@LaunchedEffect
                    delay(8_000L)
                    store.clearExpiredDetectedCode(System.currentTimeMillis(), ttlMs = 7_500L)
                }

                LaunchedEffect(
                    previewViewRef,
                    uiState.hasCameraPermission,
                ) {
                    val view = previewViewRef ?: return@LaunchedEffect
                    if (!uiState.hasCameraPermission) return@LaunchedEffect
                    boundPreview = null
                    boundMode = null
                    boundLens = null
                    val targetMode = uiState.mode
                    val targetLens = uiState.lens
                    val analyzer = if (targetMode == CameraMode.PHOTO && !uiState.launchMode.isSecure) {
                        qrAnalyzer
                    } else {
                        null
                    }
                    cameraController.bind(
                        lifecycleOwner = this@CameraActivity,
                        previewView = view,
                        mode = targetMode,
                        lens = targetLens,
                        flashMode = uiState.flashMode,
                        qrAnalyzer = analyzer,
                        onCapabilities = { hasBack, hasFront, actualBoundLens, hasFlash, minZoom, maxZoom, currentZoom ->
                            store.updateHardwareCapabilities(
                                hasBackCamera = hasBack,
                                hasFrontCamera = hasFront,
                                hasFlashUnit = hasFlash,
                                minZoomRatio = minZoom,
                                maxZoomRatio = maxZoom,
                                currentZoomRatio = currentZoom,
                            )
                            boundMode = targetMode
                            boundLens = actualBoundLens
                            boundPreview = view
                        },
                        onError = { message ->
                            store.setErrorMessage(message)
                            failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
                        },
                    )
                }

                LaunchedEffect(
                    pendingAgentCapture,
                    uiState.isCameraReady,
                    uiState.isCapturingPhoto,
                    boundMode,
                    boundLens,
                    uiState.mode,
                    uiState.lens,
                ) {
                    if (pendingAgentCapture != null &&
                        uiState.isCameraReady &&
                        !uiState.isCapturingPhoto &&
                        boundMode == uiState.mode &&
                        boundLens == uiState.lens
                    ) {
                        executePhotoCapture()
                    }
                }

                val bound = boundPreview?.takeIf {
                    it === previewViewRef && boundMode == uiState.mode && boundLens == uiState.lens &&
                        uiState.hasCameraPermission && uiState.isCameraReady
                }
                LaunchedEffect(bound, uiState.flashMode, isActivityResumed) {
                    appliedFlash = null
                    publishPreview()
                    if (bound != null && isActivityResumed && cameraController.applyFlash(uiState.mode, uiState.flashMode)) {
                        appliedFlash = bound to uiState.flashMode
                        publishPreview()
                    }
                }

                LaunchedEffect(bound, uiState.zoomRatio, isActivityResumed) {
                    appliedZoom = null
                    publishPreview()
                    if (bound != null && isActivityResumed && cameraController.applyZoom(uiState.zoomRatio)) {
                        appliedZoom = bound to uiState.zoomRatio
                        publishPreview()
                    }
                }

                CompositionLocalProvider(LocalCameraControlMounts provides mounts) {
                    CameraScreen(
                        uiState = uiState,
                        lastThumbnail = lastThumbnailBitmap,
                        onPreviewViewReady = ::attachPreview,
                        onTapFocus = { xPx, yPx, widthPx, heightPx ->
                            cameraController.focusAt(xPx, yPx)
                            store.showFocusIndicator(xPx / widthPx, yPx / heightPx)
                        },
                        onPinchZoom = { store.scaleZoomBy(it) },
                        onSelectMode = { mode -> store.selectMode(mode) },
                        onTriggerShutter = { triggerShutterAction() },
                        onSwitchLens = { store.switchLens() },
                        onCycleFlash = { store.cycleFlash() },
                        onCycleTimer = { store.cycleTimer() },
                        onCycleDocumentFilter = { store.cycleDocumentFilter() },
                        onSelectZoomPreset = { store.applyZoomPreset(it) },
                        onExecuteDetectedCode = { code -> executeDetectedCodeAction(code) },
                        onCopyDetectedCode = { code -> copyCodeToClipboard(code) },
                        onDismissDetectedCode = { store.dismissDetectedCode() },
                        onRemoveScannedPage = { pageId -> removeScannedPage(pageId) },
                        onClearScannedPages = { clearAllScannedPages() },
                        onSaveScannedPdf = { saveScannedPdf() },
                        onOpenSavedPdf = { uriStr -> openSavedPdfInFiles(uriStr) },
                        onOpenGallery = { openPhotosGallery() },
                        onRequestPermissions = { requestCameraPermissions() },
                        onOpenAppSettings = { openAppSettings() },
                        onCancelExternalCapture = {
                            clearAllScannedPages()
                            setResult(Activity.RESULT_CANCELED)
                            finish()
                        },
                        onDismissStatus = {
                            store.setStatusMessage(null)
                            store.clearLastSavedPdfUri()
                        },
                        onClearFocus = { store.clearFocusIndicator() },
                    )
                }

                SideEffect {
                    displayedState = uiState
                    publishPreview()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        visit = if (isActivityResumed) CameraPreviewVisit() else null
        setIntent(intent)
        handleIncomingIntent(intent)
        publishPreview()
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        visit = CameraPreviewVisit()
        isActivityResumed = true
        syncPermissions(afterRequest = false)
        publishPreview()
        if (store.uiState.value.hasCameraPermission && !store.uiState.value.launchMode.isSecure) {
            refreshLatestMedia()
        }
    }

    override fun onPause() {
        visit = null
        isActivityResumed = false
        publishPreview()
        cancelCountdown()
        if (store.uiState.value.isRecordingVideo) {
            cameraController.stopVideoRecording()
        }
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        pendingAgentCapture?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
        pendingAgentCapture = null
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        cancelCountdown()
        failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
        cameraController.release()
        runCatching { scanCacheDir.deleteRecursively() }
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

    private fun attachPreview(view: PreviewView) {
        previewViewRef?.previewStreamState?.removeObservers(this)
        previewViewRef = view
        view.previewStreamState.observe(this) { publishPreview() }
    }

    private fun livePreview(state: CameraUiState): PreviewView? = boundPreview?.takeIf {
        it === previewViewRef && it.isAttachedToWindow && it.isShown &&
            it.previewStreamState.value == PreviewView.StreamState.STREAMING &&
            boundMode == state.mode && boundLens == state.lens && state.isCameraReady
    }

    private fun publishPreview() {
        val state = store.uiState.value
        val preview = livePreview(state)?.takeIf { displayedState?.previewSettings() == state.previewSettings() }
        val active = visit.takeIf { pendingAgentCapture == null && inFlightAgentCapture == null }
        frames.rendered(
            active, state, preview,
            appliedFlash == (preview to state.flashMode), mounts.visible(Unit),
            appliedZoom == (preview to state.zoomRatio),
        )
        screenRendered(currentScreen())
    }

    override fun currentScreen(): CameraScreenFrame? {
        val state = store.uiState.value
        val active = visit.takeIf { pendingAgentCapture == null && inFlightAgentCapture == null }
        val controls = mounts.visible(Unit)
        val plain = active?.takeIf {
            displayedState === state && intent?.data == null && (intent?.action == null || intent?.action == Intent.ACTION_MAIN)
        }
        val notice = frames.permissionNotice(plain, state, controls)
        return notice ?: frames.current(state)?.takeIf {
            it.visit === active && it.preview === livePreview(state) && it.mountedControls == controls
        }
    }

    override fun describeScreen(state: CameraScreenFrame) = store.cameraScreenSurface(state, frames)

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            CameraAgentOpenHandler.apply(
                store = store,
                verified = verified,
                onTriggerPhotoCapture = ::queueAgentPhotoCapture,
            )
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
        permissionRequestLaunchedInCreate = true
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
        if (!state.hasCameraPermission || state.isCapturingPhoto || state.isSavingPdf) return false

        if (state.countdownRemainingSec != null) {
            cancelCountdown()
            return true
        }

        if (state.mode == CameraMode.SCAN) {
            captureDocumentPage()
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

    private fun captureDocumentPage() {
        val pageId = UUID.randomUUID().toString().take(8)
        val filter = store.uiState.value.documentFilter
        val rawTempFile = File(scanCacheDir, "raw_$pageId.jpg")
        store.markPhotoCaptureStarted()
        cameraController.captureToTempFile(
            destinationFile = rawTempFile,
            onCaptured = { file ->
                lifecycleScope.launch {
                    val processed = DocumentPdfExporter.processCapturedPage(
                        rawImageFile = file,
                        outputDir = scanCacheDir,
                        filter = filter,
                        pageId = pageId,
                    )
                    runCatching { file.delete() }
                    if (processed != null) {
                        store.addScannedPage(
                            ScannedDocPage(
                                id = pageId,
                                filePath = processed.absolutePath,
                                filter = filter,
                                capturedAtMs = System.currentTimeMillis(),
                            ),
                        )
                    } else {
                        store.markPhotoCaptureFailed("Unable to process scanned page")
                    }
                }
            },
            onError = { message ->
                runCatching { rawTempFile.delete() }
                store.markPhotoCaptureFailed(message)
            },
        )
    }

    private fun removeScannedPage(pageId: String) {
        val removed = store.removeScannedPage(pageId)
        if (removed != null) {
            runCatching { File(removed.filePath).delete() }
        }
    }

    private fun clearAllScannedPages() {
        val previous = store.clearScannedPages()
        for (page in previous) {
            runCatching { File(page.filePath).delete() }
        }
    }

    private fun saveScannedPdf(): Boolean {
        val state = store.uiState.value
        if (state.scannedPages.isEmpty() || state.isSavingPdf) return false
        val pageFiles = state.scannedPages.map { File(it.filePath) }
        store.markPdfSavingStarted()
        lifecycleScope.launch {
            val savedUri = DocumentPdfExporter.exportPagesToMediaStorePdf(
                context = applicationContext,
                pageFiles = pageFiles,
            )
            if (savedUri != null) {
                pageFiles.forEach { runCatching { it.delete() } }
                store.markPdfSaved(savedUri.toString())
                if (state.launchMode == CameraLaunchMode.DOCUMENT_SCAN) {
                    val result = AlphaIntentUriGrants.buildResultUriIntent(savedUri)
                    setResult(Activity.RESULT_OK, result)
                    finish()
                }
            } else {
                store.markPdfSaveFailed("Unable to export scanned PDF")
            }
        }
        return true
    }

    private fun openSavedPdfInFiles(uriString: String) {
        val uri = Uri.parse(uriString)
        val nativeFiles = AlphaIntentUriGrants.buildViewUriIntent(
            uri = uri,
            mimeType = "application/pdf",
            targetPackage = NATIVE_FILES_PACKAGE,
        )
        if (runCatching { startActivity(nativeFiles); true }.getOrDefault(false)) {
            return
        }
        val fallback = AlphaIntentUriGrants.buildViewUriIntent(
            uri = uri,
            mimeType = "application/pdf",
        )
        runCatching { startActivity(fallback) }
    }

    private fun executeDetectedCodeAction(code: DetectedCode): Boolean {
        store.dismissDetectedCode()
        return when (code.kind) {
            DetectedCodeKind.URL -> launchPreferringPackage(
                preferredPackage = NATIVE_BROWSER_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_VIEW, Uri.parse(code.rawValue)) },
            )
            DetectedCodeKind.SIGNAL_LINK -> launchPreferringPackage(
                preferredPackage = NATIVE_SIGNAL_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_VIEW, Uri.parse(code.rawValue)) },
            )
            DetectedCodeKind.WIFI -> {
                val wifi = code.wifi
                if (wifi != null && wifi.password.isNotEmpty()) {
                    copyText("Wi-Fi password", wifi.password)
                    store.setStatusMessage("Copied password for ${wifi.ssid}")
                }
                val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
                runCatching { startActivity(panelIntent); true }.getOrElse {
                    runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)); true }.getOrDefault(false)
                }
            }
            DetectedCodeKind.PHONE -> launchPreferringPackage(
                preferredPackage = NATIVE_PHONE_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_DIAL, Uri.parse(code.rawValue)) },
            )
            DetectedCodeKind.SMS -> launchPreferringPackage(
                preferredPackage = NATIVE_MESSAGES_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_SENDTO, Uri.parse(code.rawValue)) },
            )
            DetectedCodeKind.EMAIL -> launchPreferringPackage(
                preferredPackage = NATIVE_INBOX_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_SENDTO, Uri.parse(code.rawValue)) },
            )
            DetectedCodeKind.GEO -> launchPreferringPackage(
                preferredPackage = NATIVE_MAPS_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_VIEW, Uri.parse(code.rawValue)) },
            )
            DetectedCodeKind.BARCODE, DetectedCodeKind.TEXT -> {
                copyCodeToClipboard(code)
                true
            }
        }
    }

    private fun launchPreferringPackage(
        preferredPackage: String,
        intentFactory: () -> Intent,
    ): Boolean {
        val nativeIntent = intentFactory().setPackage(preferredPackage)
        if (runCatching { startActivity(nativeIntent); true }.getOrDefault(false)) {
            return true
        }
        val fallback = intentFactory()
        val ok = runCatching { startActivity(fallback); true }.getOrDefault(false)
        if (!ok) {
            store.setStatusMessage("No app available to handle scanned code")
        }
        return ok
    }

    private fun copyCodeToClipboard(code: DetectedCode) {
        val text = code.wifi?.password?.takeIf { it.isNotEmpty() } ?: code.rawValue
        copyText(code.kind.badgeLabel, text)
        store.setStatusMessage("Copied to clipboard")
    }

    private fun copyText(label: String, text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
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

    private fun queueAgentPhotoCapture(verified: VerifiedAgentOpen) {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            verified.reply(false, null, "PermissionDenied")
            requestCameraPermissions()
            return
        }
        pendingAgentCapture?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
        pendingAgentCapture = verified
    }

    private fun failPendingAgentCapture(reason: String) {
        pendingAgentCapture?.reply(false, null, reason)
        pendingAgentCapture = null
        inFlightAgentCapture?.reply(false, null, reason)
        inFlightAgentCapture = null
    }

    private fun resolvePhotoDimensions(uri: Uri): Pair<Int, Int> {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
            val w = opts.outWidth
            val h = opts.outHeight
            if (w > 0 && h > 0) w to h else 1920 to 1080
        }.getOrDefault(1920 to 1080)
    }

    private fun executePhotoCapture() {
        val state = store.uiState.value
        val outputUri = state.externalOutputUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val needsInlineThumb = state.launchMode == CameraLaunchMode.IMAGE_CAPTURE && outputUri == null
        val agentCapture = pendingAgentCapture
        if (agentCapture != null) {
            pendingAgentCapture = null
            inFlightAgentCapture = agentCapture
        }
        store.markPhotoCaptureStarted()
        cameraController.takePhoto(
            externalOutputUri = outputUri,
            includeInlineThumbnail = needsInlineThumb,
            onSaved = { outcome ->
                store.markPhotoCaptured(outcome.uri.toString())
                lifecycleScope.launch {
                    lastThumbnailBitmap = outcome.thumbnail
                        ?: LatestMediaLoader.loadThumbnailForUri(applicationContext, outcome.uri.toString())
                    if (agentCapture != null) {
                        val (width, height) = withContext(Dispatchers.IO) {
                            resolvePhotoDimensions(outcome.uri)
                        }
                        if (inFlightAgentCapture === agentCapture) {
                            inFlightAgentCapture = null
                            val mediaId = outcome.uri.lastPathSegment?.takeIf { it.isNotBlank() }
                                ?: outcome.uri.toString()
                            val payload = """{"view":"camera","action":"capture","mediaId":"${BinderJsonCodec.escape(mediaId)}","width":$width,"height":$height,"mime":"image/jpeg","uri":"${BinderJsonCodec.escape(outcome.uri.toString())}"}"""
                            agentCapture.reply(true, payload, null)
                        }
                    }
                }
                if (state.launchMode == CameraLaunchMode.IMAGE_CAPTURE) {
                    val resultIntent = Intent().apply {
                        data = outcome.uri
                        clipData = ClipData.newRawUri("Captured photo", outcome.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
                if (agentCapture != null && inFlightAgentCapture === agentCapture) {
                    inFlightAgentCapture = null
                    agentCapture.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                }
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
            val nativePhotos = AlphaIntentUriGrants.buildViewUriIntent(
                uri = Uri.parse(latest.uriString),
                mimeType = if (latest.isVideo) "video/*" else "image/*",
                targetPackage = NATIVE_PHOTOS_PACKAGE,
            )
            if (runCatching { startActivity(nativePhotos); true }.getOrDefault(false)) {
                return true
            }
        }
        val launchPhotos = packageManager.getLaunchIntentForPackage(NATIVE_PHOTOS_PACKAGE)
        if (launchPhotos != null && runCatching { startActivity(launchPhotos); true }.getOrDefault(false)) {
            return true
        }
        if (latest != null) {
            val fallback = AlphaIntentUriGrants.buildViewUriIntent(
                uri = Uri.parse(latest.uriString),
                mimeType = if (latest.isVideo) "video/*" else "image/*",
            )
            return runCatching { startActivity(fallback); true }.getOrDefault(false)
        }
        store.setStatusMessage("No photos captured yet")
        return false
    }

    companion object {
        const val NATIVE_PHOTOS_PACKAGE: String = "ai.alphacompute.native.photos"
        const val NATIVE_FILES_PACKAGE: String = "ai.alphacompute.native.files"
        const val NATIVE_BROWSER_PACKAGE: String = "ai.alphacompute.native.browser"
        const val NATIVE_SIGNAL_PACKAGE: String = "ai.alphacompute.native.signal"
        const val NATIVE_PHONE_PACKAGE: String = "ai.alphacompute.native.phone"
        const val NATIVE_MESSAGES_PACKAGE: String = "ai.alphacompute.native.messages"
        const val NATIVE_INBOX_PACKAGE: String = "ai.alphacompute.native.inbox"
        const val NATIVE_MAPS_PACKAGE: String = "ai.alphacompute.native.maps"
    }
}
