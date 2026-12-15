package ai.alphacompute.nativeapp.camera

import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.view.PreviewView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DocumentScanTask(application: Application) : AndroidViewModel(application) {
    val directory = File(application.cacheDir, "doc_scans/${UUID.randomUUID()}")
    private var retained: CameraStore? = null
    private var processingPage: Job? = null

    fun retain(store: CameraStore) {
        retained = store.retainScans(processingPage?.isActive == true)
    }

    fun take(): CameraStore? = retained.also { retained = null }

    fun process(store: CameraStore, file: File, filter: DocumentFilterMode, pageId: String) {
        processingPage = viewModelScope.launch {
            try {
                val page = DocumentPdfExporter.processCapturedPage(file, directory, filter, pageId)
                if (page != null) {
                    store.addScannedPage(ScannedDocPage(pageId, page.absolutePath, filter, System.currentTimeMillis()))
                } else {
                    store.markPhotoCaptureFailed("Unable to process scanned page")
                }
            } finally {
                file.delete()
            }
        }
    }

    fun save(store: CameraStore): Boolean {
        if (!store.markPdfSavingStarted()) return false
        val pages = store.uiState.value.scannedPages.map { File(it.filePath) }
        viewModelScope.launch {
            val uri = DocumentPdfExporter.exportPagesToMediaStorePdf(getApplication<Application>(), pages)
            if (uri != null) {
                pages.forEach { it.delete() }
                store.markPdfSaved(uri.toString())
            } else {
                store.markPdfSaveFailed("Unable to export scanned PDF")
            }
        }
        return true
    }

    override fun onCleared() {
        val page = processingPage
        if (page == null) directory.deleteRecursively()
        else page.invokeOnCompletion { directory.deleteRecursively() }
    }
}

private const val AGENT_CAPTURE_TIMEOUT_MS = 15_000L

class SecureCameraActivity : CameraActivity()

open class CameraActivity : ScreenActionActivity<CameraScreenFrame>() {
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var cameraController: CameraXController
    private val scans by viewModels<DocumentScanTask>()
    private lateinit var store: CameraStore

    private var previewViewRef: PreviewView? by mutableStateOf(null)
    private var thumbnail: LoadedLatestThumbnail? by mutableStateOf(null)
    private var isActivityResumed by mutableStateOf(false)
    private var streamingPreview by mutableStateOf<PreviewView?>(null)
    private var cameraFocused by mutableStateOf(false)
    private var pendingAgentCapture by mutableStateOf<AgentPhotoRequest?>(null)
    private var inFlightAgentCapture by mutableStateOf<AgentPhotoRequest?>(null)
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

    private var latestMediaJob: Job? = null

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
                    if (isActivityResumed) store.onCodeDetected(detected)
                }
            },
        )
    }

    private val requests by lazy { getSharedPreferences("permission_requests", MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        syncPermissions()
        if (store.uiState.value.hasCameraPermission) {
            refreshLatestMedia()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (this is SecureCameraActivity) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "camera")
        cameraController = CameraXController(applicationContext, lifecycleScope)
        val restored = scans.take()
        store = restored ?: CameraStore()
        syncPermissions()
        if (restored == null) handleIncomingIntent(intent)
        if (isFinishing) return

        setContent {
            AlphaAppTheme(themeMode = AlphaThemeMode.InkDark) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { CameraContextBuilder.fromState(uiState) }
                BackHandler(enabled = uiState.isRecordingVideo) { cameraController.stopVideoRecording() }

                LaunchedEffect(isActivityResumed, uiState.lastSavedPdfUri) {
                    val saved = uiState.lastSavedPdfUri ?: return@LaunchedEffect
                    if (isActivityResumed && uiState.launchMode == CameraLaunchMode.DOCUMENT_SCAN && !isFinishing) {
                        setResult(Activity.RESULT_OK, AlphaIntentUriGrants.buildResultUriIntent(saved.toUri()))
                        finish()
                    }
                }

                val pending = pendingAgentCapture
                PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot.takeUnless {
                    uiState.launchMode.isSecure || pending != null || inFlightAgentCapture != null
                })

                LaunchedEffect(uiState.detectedCode?.detectedAtMs) {
                    val code = uiState.detectedCode ?: return@LaunchedEffect
                    delay(8_000L)
                    store.clearExpiredDetectedCode(System.currentTimeMillis(), ttlMs = 7_500L)
                }

                LaunchedEffect(
                    previewViewRef,
                    uiState.hasCameraPermission,
                    uiState.captureBinding,
                ) {
                    val view = previewViewRef ?: return@LaunchedEffect
                    if (!uiState.hasCameraPermission) return@LaunchedEffect
                    val restoreZoom = uiState.zoomRatio.takeIf {
                        uiState.captureBinding > 0L && !uiState.isCameraReady && boundPreview === view &&
                            boundLens == uiState.lens && boundMode == uiState.mode
                    }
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
                    if (restoreZoom != null && boundPreview === view && boundLens == targetLens) {
                        store.setZoomRatio(restoreZoom)
                    }
                }

                LaunchedEffect(pending, uiState) {
                    if (pending != null && pending === pendingAgentCapture) {
                        pending.refusal(store.uiState.value)?.let(::failPendingAgentCapture)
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
                    val shownAccess = uiState.access
                    val shownMedia = uiState.lastCapturedMedia
                    CameraScreen(
                        uiState = uiState,
                        lastThumbnail = thumbnail?.takeIf { it.media === shownMedia }?.bitmap,
                        onPreviewViewReady = ::attachPreview,
                        onTapFocus = { xPx, yPx, widthPx, heightPx ->
                            cameraController.focusAt(xPx, yPx)
                            store.showFocusIndicator(xPx / widthPx, yPx / heightPx)
                        },
                        onPinchZoom = { store.scaleZoomBy(it) },
                        onSelectMode = { mode -> store.selectMode(mode) },
                        onTriggerShutter = { triggerShutterAction() },
                        onSwitchLens = { store.switchLens() },
                        onSelectFlash = { store.setFlash(it) },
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
                        onOpenGallery = { openPhotosGallery(shownMedia) },
                        onManageAccess = { manageAccess(shownAccess) },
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
                        onAgentDecision = if (pending != null && bound != null && bound === streamingPreview &&
                            isActivityResumed && cameraFocused && foregroundVisitToken != null && bound === livePreview(uiState) &&
                            pending.canConfirm(uiState, boundLens, uiState) && permitsAgentCapture(pending)
                        ) {
                            { approved -> decidePhoto(pending, bound, uiState, approved) }
                        } else null,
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
        if (this is SecureCameraActivity) return
        val current = store.uiState.value
        if (intent.action != AlphaAgentOpenContract.ACTION_AGENT_OPEN &&
            (current.launchMode.isExternalCapture || current.isCapturingPhoto || current.isSavingPdf || current.isRecordingVideo ||
                CameraIntentParser.parse(intent.action).launchMode.isExternalCapture)
        ) return
        failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
        visit = if (isActivityResumed) CameraPreviewVisit() else null
        setIntent(intent)
        handleIncomingIntent(intent)
        publishPreview()
    }

    // spec/app/shell/index.md, "Standalone Camera keeps the resting dock off its controls"
    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foregroundAppBar.setTopResumed(topResumed)
        if (!topResumed) failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (cameraFocused && !hasFocus) failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
        cameraFocused = hasFocus
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        visit = CameraPreviewVisit()
        isActivityResumed = true
        syncPermissions()
        publishPreview()
        if (store.uiState.value.hasCameraPermission && !store.uiState.value.launchMode.isSecure) {
            refreshLatestMedia()
        }
    }

    override fun onPause() {
        failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
        visit = null
        isActivityResumed = false
        cameraController.orientation.observe(false)
        latestMediaJob?.cancel()
        if (!store.uiState.value.launchMode.isSecure) {
            store.updateLatestMedia(null)
            thumbnail = null
        }
        publishPreview()
        cancelCountdown()
        cameraController.interruptVideoRecording()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        cancelCountdown()
        failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
        cameraController.release()
        if (isChangingConfigurations) scans.retain(store)
        contextPublisher.close()
        super.onDestroy()
    }

    // spec/app/camera/index.md, "Volume keys fire the available shutter while Camera is ready for the owner"
    private val volumeKeys = CameraVolumeKeys()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            val handled = volumeKeys.down(keyCode, event.downTime, event.repeatCount) {
                volumeShutterReady() && triggerShutterAction()
            }
            if (handled) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
        (event != null && volumeKeys.up(keyCode, event.downTime)) || super.onKeyUp(keyCode, event)

    private fun volumeShutterReady(): Boolean {
        val state = store.uiState.value
        val shown = displayedState ?: return false
        val visible = isActivityResumed && !isFinishing && foregroundVisitToken != null && hasWindowFocus() &&
            shown.previewRevision == state.previewRevision && shown.recordingStage == state.recordingStage &&
            shown.access == state.access && livePreview(state) != null
        if (!state.volumeShutter(visible, pendingAgentCapture != null || inFlightAgentCapture != null)) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return false
        return state.mode != CameraMode.VIDEO || state.isRecordingVideo ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun attachPreview(view: PreviewView) {
        previewViewRef?.previewStreamState?.removeObservers(this)
        previewViewRef = view
        streamingPreview = null
        view.previewStreamState.observe(this) { stream ->
            streamingPreview = view.takeIf { stream == PreviewView.StreamState.STREAMING }
            publishPreview()
        }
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

    private fun handleIncomingIntent(intent: Intent?) {
        if (this is SecureCameraActivity) {
            store.applyLaunchIntent(CameraIntentParser.parse(CameraIntentParser.ACTION_STILL_IMAGE_CAMERA_SECURE))
            return
        }
        if (intent == null) return
        if (intent.action == CameraIntentParser.ACTION_STILL_IMAGE_CAMERA_SECURE) {
            startActivity(Intent(this, SecureCameraActivity::class.java).setAction(intent.action))
            finish()
            return
        }
        if (intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN) {
            val verified = AlphaNativeAgentOpenActivity.consumeLiveHandoff(intent) ?: return
            CameraAgentOpenHandler.apply(
                store = store,
                verified = verified,
                onTriggerPhotoCapture = ::queueAgentPhotoCapture,
            )
            return
        }
        val expectsOutput = intent.action == CameraIntentParser.ACTION_IMAGE_CAPTURE ||
            intent.action == CameraIntentParser.ACTION_VIDEO_CAPTURE
        val outputUri = runCatching {
            if (!expectsOutput) return@runCatching null
            val extra = if (intent.hasExtra(MediaStore.EXTRA_OUTPUT)) {
                requireNotNull(IntentCompat.getParcelableExtra(intent, MediaStore.EXTRA_OUTPUT, Uri::class.java)).toString()
            } else null
            val clip = intent.clipData?.let {
                require(it.itemCount == 1)
                requireNotNull(it.getItemAt(0).uri).toString()
            }
            CameraIntentParser.captureOutput(extra, clip) { candidate ->
                checkUriPermission(candidate.toUri(), Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }.getOrElse {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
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
            outputUriString = outputUri,
            requestedFrontCamera = frontRequested,
            cameraFacingExtra = facingExtra,
        )
        store.applyLaunchIntent(parsed)
    }

    private fun syncPermissions() {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        val hasAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        cameraController.orientation.observe(isActivityResumed && hasCamera)
        if (!hasCamera || (!hasAudio && store.uiState.value.hasAudioPermission)) cameraController.interruptVideoRecording()
        store.updatePermissions(
            hasCamera = hasCamera,
            hasAudio = hasAudio,
            askedCamera = requests.getBoolean(Manifest.permission.CAMERA, false),
            askedMicrophone = requests.getBoolean(Manifest.permission.RECORD_AUDIO, false),
        )
    }

    private fun manageAccess(shown: CameraAccess?) {
        if (!isActivityResumed || !hasWindowFocus() || !AlphaCrossAppIntents.isUnlocked(this)) return
        syncPermissions()
        if (shown != store.uiState.value.access) return
        val permission = when (shown) {
            CameraAccess.ASK_CAMERA -> Manifest.permission.CAMERA
            CameraAccess.ASK_MICROPHONE -> Manifest.permission.RECORD_AUDIO
            CameraAccess.CAMERA_SETTINGS, CameraAccess.MICROPHONE_SETTINGS -> return openAppSettings()
            null -> return
        }
        requests.edit { putBoolean(permission, true) }
        permissionLauncher.launch(permission)
    }

    private fun openAppSettings() {
        val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        runCatching { startActivity(settingsIntent) }
    }

    private fun triggerShutterAction(): Boolean {
        val state = store.uiState.value
        if (state.isRecordingVideo) {
            cameraController.stopVideoRecording()
            return true
        }
        if (!state.hasCameraPermission || state.isCapturingPhoto || state.isSavingPdf) return false
        if (state.mode == CameraMode.PHOTO && !state.isCameraReady) return false
        if (pendingAgentCapture != null) failPendingAgentCapture("Declined")

        if (state.countdownRemainingSec != null) {
            cancelCountdown()
            return true
        }

        if (state.mode == CameraMode.SCAN) {
            captureDocumentPage()
            return true
        }

        if (state.mode == CameraMode.VIDEO) {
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
        val rawTempFile = File(scans.directory, "raw_$pageId.jpg")
        store.markPhotoCaptureStarted()
        cameraController.captureToTempFile(
            destinationFile = rawTempFile,
            onCaptured = { file ->
                if (isDestroyed || isFinishing) file.delete() else scans.process(store, file, filter, pageId)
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

    private fun saveScannedPdf(): Boolean = isActivityResumed && scans.save(store)

    private fun openSavedPdfInFiles(uriString: String) {
        if (!store.uiState.value.canOpenSavedPdf(uriString)) return
        if (!openMedia(NATIVE_FILES_PACKAGE, uriString, "application/pdf")) {
            store.setStatusMessage("Unable to open PDF in Files")
        }
    }

    private fun executeDetectedCodeAction(code: DetectedCode): Boolean {
        if (!isActivityResumed || store.uiState.value.detectedCode?.rawValue != code.rawValue) return false
        store.dismissDetectedCode()
        return when (code.kind) {
            DetectedCodeKind.URL -> launchPreferringPackage(
                preferredPackage = NATIVE_BROWSER_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_VIEW, code.rawValue.toUri()) },
            )
            DetectedCodeKind.SIGNAL_LINK -> {
                if (code.isSignalPairing) return true
                val opened = runCatching {
                    check(packageManager.checkSignatures(packageName, NATIVE_SIGNAL_PACKAGE) == PackageManager.SIGNATURE_MATCH)
                    startActivity(Intent(Intent.ACTION_VIEW, code.rawValue.toUri()).setPackage(NATIVE_SIGNAL_PACKAGE))
                }.isSuccess
                if (!opened) store.setStatusMessage("Alpha Signal is unavailable.")
                opened
            }
            DetectedCodeKind.WIFI -> {
                val panelIntent = Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                runCatching { startActivity(panelIntent); true }.getOrElse {
                    runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)); true }.getOrDefault(false)
                }
            }
            DetectedCodeKind.PHONE -> launchPreferringPackage(
                preferredPackage = NATIVE_PHONE_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_DIAL, code.rawValue.toUri()) },
            )
            DetectedCodeKind.SMS -> launchPreferringPackage(
                preferredPackage = NATIVE_MESSAGES_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_SENDTO, code.rawValue.toUri()) },
            )
            DetectedCodeKind.EMAIL -> launchPreferringPackage(
                preferredPackage = NATIVE_INBOX_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_SENDTO, code.rawValue.toUri()) },
            )
            DetectedCodeKind.GEO -> launchPreferringPackage(
                preferredPackage = NATIVE_MAPS_PACKAGE,
                intentFactory = { Intent(Intent.ACTION_VIEW, code.rawValue.toUri()) },
            )
            DetectedCodeKind.BARCODE, DetectedCodeKind.TEXT -> copyCodeToClipboard(code)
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

    private fun copyCodeToClipboard(code: DetectedCode): Boolean {
        if (!isActivityResumed || code.isSignalPairing) return false
        val text = code.wifi?.password?.takeIf { it.isNotEmpty() } ?: code.rawValue
        val copied = runCatching {
            val clip = ClipData.newPlainText(code.kind.badgeLabel, text)
            if (code.requiresOwner) {
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            requireNotNull(getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
        }.isSuccess
        store.setStatusMessage(if (copied) "Copied to clipboard" else "Could not copy to clipboard")
        return copied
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

    private fun permitsAgentCapture(request: AgentPhotoRequest): Boolean =
        !isFinishing && !isDestroyed && AlphaCrossAppIntents.isUnlocked(this) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            request.verified.admissionCurrent(AGENT_CAPTURE_TIMEOUT_MS)

    private fun queueAgentPhotoCapture(request: AgentPhotoRequest) {
        val refusal = request.refusal(store.uiState.value)
        if (refusal != null || !permitsAgentCapture(request)) {
            request.verified.reply(false, null, refusal ?: AlphaAgentOpenContract.FAIL_NOT_READY)
            return
        }
        pendingAgentCapture = request
        lifecycleScope.launch {
            request.verified.awaitAdmissionLost(AGENT_CAPTURE_TIMEOUT_MS)
            if (pendingAgentCapture === request || inFlightAgentCapture === request) {
                failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
            }
        }
    }

    // spec/app/camera/index.md, "The owner is shown the request only over a live viewfinder, and approves or declines it"
    private fun decidePhoto(request: AgentPhotoRequest, preview: PreviewView, shown: CameraUiState, approved: Boolean) {
        if (request !== pendingAgentCapture) return
        if (!approved) return failPendingAgentCapture("Declined")
        val state = store.uiState.value
        if (!isActivityResumed || foregroundVisitToken == null || !hasWindowFocus() ||
            preview !== livePreview(state) || !request.canConfirm(state, boundLens, shown) ||
            !permitsAgentCapture(request)
        ) return failPendingAgentCapture(request.refusal(state) ?: AlphaAgentOpenContract.FAIL_NOT_READY)
        pendingAgentCapture = null
        inFlightAgentCapture = request
        executePhotoCapture(request)
    }

    private fun failPendingAgentCapture(reason: String) {
        val pending = pendingAgentCapture
        val dispatched = inFlightAgentCapture
        pendingAgentCapture = null
        inFlightAgentCapture = null
        pending?.verified?.reply(false, null, reason)
        if (dispatched != null) {
            dispatched.interruptShutter(store, cameraController::detachPhotoCapture)
            dispatched.verified.reply(false, null, "Unconfirmed")
        }
    }

    private fun resolvePhotoDimensions(uri: Uri): Pair<Int, Int>? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
            val w = opts.outWidth
            val h = opts.outHeight
            if (w > 0 && h > 0) w to h else null
        }.getOrNull()
    }

    private fun executePhotoCapture(agentCapture: AgentPhotoRequest? = null) {
        val state = store.uiState.value
        val outputUri = state.externalOutputUri?.let { runCatching { it.toUri() }.getOrNull() }
        val needsInlineThumb = state.launchMode == CameraLaunchMode.IMAGE_CAPTURE && outputUri == null
        store.markPhotoCaptureStarted()
        cameraController.takePhoto(
            externalOutputUri = outputUri,
            includeInlineThumbnail = needsInlineThumb,
            onSaved = saved@ { outcome ->
                if (agentCapture != null && !agentCapture.claimImageResult()) return@saved
                if (agentCapture != null && (inFlightAgentCapture !== agentCapture || !permitsAgentCapture(agentCapture))) {
                    store.retirePhotoCapture()
                    if (inFlightAgentCapture === agentCapture) failPendingAgentCapture(AlphaAgentOpenContract.FAIL_NOT_READY)
                    return@saved
                }
                store.markPhotoCaptured(outcome.uri.toString())
                showCaptureThumbnail(outcome.thumbnail)
                lifecycleScope.launch {
                    if (agentCapture != null && inFlightAgentCapture === agentCapture) {
                        val dimensions = withContext(Dispatchers.IO) { resolvePhotoDimensions(outcome.uri) }
                        if (inFlightAgentCapture !== agentCapture) return@launch
                        inFlightAgentCapture = null
                        val mediaId = outcome.uri.lastPathSegment
                        if (dimensions == null || mediaId.isNullOrBlank() || !permitsAgentCapture(agentCapture)) {
                            agentCapture.verified.reply(false, null, "Unconfirmed")
                            return@launch
                        }
                        val (width, height) = dimensions
                        val id = BinderJsonCodec.escape(mediaId)
                        val payload = """{"view":"camera","action":"capture","mediaId":"$id","width":$width,"height":$height,"mime":"image/jpeg"}"""
                        agentCapture.verified.reply(true, payload, null)
                    }
                }
                if (state.launchMode == CameraLaunchMode.IMAGE_CAPTURE) {
                    val resultIntent = captureResult(outcome.uri, outputUri)
                    if (needsInlineThumb && outcome.thumbnail != null) resultIntent.putExtra("data", outcome.thumbnail)
                    setResult(Activity.RESULT_OK, resultIntent)
                    finish()
                }
            },
            onError = failed@ { message ->
                if (agentCapture != null && !agentCapture.claimImageResult()) return@failed
                store.markPhotoCaptureFailed(message)
                if (agentCapture != null && inFlightAgentCapture === agentCapture) {
                    inFlightAgentCapture = null
                    agentCapture.verified.reply(false, null, "Unconfirmed")
                }
            },
        )
    }

    private fun captureResult(saved: Uri, provided: Uri?): Intent =
        if (provided == null) AlphaIntentUriGrants.buildResultUriIntent(saved)
        else Intent().setData(provided)

    private fun beginVideoRecording() {
        val state = store.uiState.value
        if (!isActivityResumed || state.mode != CameraMode.VIDEO || state.isRecordingVideo ||
            !state.hasCameraPermission || livePreview(state) == null
        ) return
        val outputUri = state.externalOutputUri?.let { runCatching { it.toUri() }.getOrNull() }
        cameraController.startVideoRecording(
            externalOutputUri = outputUri,
            onStage = store::setRecordingStage,
            onProgress = store::updateRecordingProgress,
            onFinished = { savedUri ->
                store.markVideoRecordingStopped(savedUri.toString())
                showCaptureThumbnail()
                if (state.launchMode == CameraLaunchMode.VIDEO_CAPTURE && !isFinishing) {
                    val resultIntent = captureResult(savedUri, outputUri)
                    setResult(Activity.RESULT_OK, resultIntent)
                    finish()
                }
            },
            onError = store::markVideoRecordingFailed,
        )
    }

    // spec/app/camera/index.md, "A saved video becomes the last capture"
    private fun showCaptureThumbnail(inline: Bitmap? = null) {
        latestMediaJob?.cancel()
        thumbnail = null
        val state = store.uiState.value
        val media = state.lastCapturedMedia ?: return
        if (!isActivityResumed || !state.canOpenGallery(media)) return
        latestMediaJob = lifecycleScope.launch {
            val image = inline ?: LatestMediaLoader.loadThumbnailForUri(applicationContext, media.uriString)
            if (isActivityResumed && store.uiState.value.lastCapturedMedia === media) {
                thumbnail = LoadedLatestThumbnail(media, image)
            }
        }
    }

    private fun refreshLatestMedia() {
        latestMediaJob?.cancel()
        val mode = store.uiState.value.launchMode
        if (!isActivityResumed || mode.isSecure || mode.isExternalCapture) return
        latestMediaJob = lifecycleScope.launch {
            val loaded = LatestMediaLoader.loadLatest(applicationContext)
            if (isActivityResumed && store.uiState.value.launchMode == mode) {
                store.updateLatestMedia(loaded?.media)
                thumbnail = loaded
            }
        }
    }

    private fun openPhotosGallery(latest: LastCapturedMedia?): Boolean {
        if (!store.uiState.value.canOpenGallery(latest)) return false
        val type = if (latest?.isVideo == true) "video/*" else "image/*"
        val opened = openMedia(NATIVE_PHOTOS_PACKAGE, latest?.uriString, type)
        if (!opened) store.setStatusMessage("Unable to open Photos")
        return opened
    }

    private fun openMedia(target: String, uriString: String?, mimeType: String): Boolean {
        if (!isActivityResumed || !cameraFocused || isFinishing || isDestroyed ||
            !AlphaCrossAppIntents.isUnlocked(this) || pendingAgentCapture != null || inFlightAgentCapture != null
        ) return false
        return runCatching {
            val signature = packageManager.checkSignatures(packageName, target)
            val view = cameraMediaIntent(target, signature, uriString, mimeType) ?: return false
            startActivity(view)
            true
        }.getOrDefault(false)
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

// spec/app/camera/index.md, "The last capture opens in Photos"
internal fun cameraMediaIntent(target: String, signature: Int, uriString: String?, mimeType: String): Intent? {
    if (signature != PackageManager.SIGNATURE_MATCH) return null
    if (target != CameraActivity.NATIVE_PHOTOS_PACKAGE && target != CameraActivity.NATIVE_FILES_PACKAGE) return null
    if (uriString == null) {
        if (target != CameraActivity.NATIVE_PHOTOS_PACKAGE) return null
        return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(target)
    }
    val uri = uriString.toUri()
    if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return null
    return AlphaIntentUriGrants.buildViewUriIntent(uri, mimeType, target)
}
