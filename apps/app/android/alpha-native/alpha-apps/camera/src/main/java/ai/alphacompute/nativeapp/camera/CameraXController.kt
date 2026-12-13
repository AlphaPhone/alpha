package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ui.ChatAttachmentImages
import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.MediaStore
import android.util.Size
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.UseCase
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.concurrent.futures.await
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PhotoCaptureOutcome(
    val uri: Uri,
    val thumbnail: Bitmap?,
)

// spec/app/camera/recording.md, "A recording and its limits"
internal const val VIDEO_SECONDS = 300L
internal const val VIDEO_BYTES = 104_857_600L
private const val STOP_GRACE_MS = 10_000L

// spec/app/camera/recording.md, "Story: Record a video"
internal class CameraRecording(
    private val scope: CoroutineScope,
    private val onStage: (RecordingStage) -> Unit,
    private val stopRecorder: () -> Unit,
    private val release: (Boolean) -> Unit,
    private val onError: (String, Boolean) -> Unit,
) {
    private var stage = RecordingStage.OPENING
    private var verificationRequired = false
    private var deadline: Job? = null
    private var checking: Job? = null

    init {
        onStage(stage)
    }

    private fun enter(next: RecordingStage, delayMs: Long, expired: () -> Unit) {
        deadline?.cancel()
        stage = next
        deadline = scope.launch {
            delay(delayMs)
            expired()
        }
        onStage(stage)
    }

    fun started() {
        when (stage) {
            RecordingStage.OPENING -> enter(RecordingStage.RUNNING, VIDEO_SECONDS * 1_000, ::stopAndVerify)
            RecordingStage.STOP_WHEN_OPENED -> stopOpened()
            else -> Unit
        }
    }

    fun stop() {
        when (stage) {
            RecordingStage.OPENING -> enter(RecordingStage.STOP_WHEN_OPENED, STOP_GRACE_MS, ::timeout)
            RecordingStage.RUNNING -> stopOpened()
            else -> Unit
        }
    }

    fun stopAndVerify() {
        verificationRequired = true
        stop()
    }

    fun status(tenths: Long, bytes: Long, onProgress: (Long, Long) -> Unit) {
        if (stage != RecordingStage.RUNNING && stage != RecordingStage.STOPPING) return
        if (stage == RecordingStage.RUNNING) onProgress(tenths, bytes)
        if (tenths >= VIDEO_SECONDS * 10 || bytes >= VIDEO_BYTES) stopAndVerify()
    }

    private fun stopOpened() {
        enter(RecordingStage.STOPPING, STOP_GRACE_MS, ::timeout)
        if (runCatching(stopRecorder).isFailure) timeout()
    }

    private fun timeout() = fail("Video could not be confirmed in time.", rebind = true)

    fun finish(
        error: Int,
        bytes: Long,
        durationNanos: Long,
        hasOutput: Boolean,
        verify: suspend () -> Boolean,
        saved: () -> Unit,
    ) {
        if (stage == RecordingStage.IDLE || stage == RecordingStage.CHECKING) return
        if (bytes == 0L || error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) return fail("Nothing recorded.")
        if (stage == RecordingStage.OPENING || stage == RecordingStage.STOP_WHEN_OPENED ||
            !hasOutput || bytes !in 1L..VIDEO_BYTES
        ) return fail("Could not confirm the recorded video.")
        when (error) {
            VideoRecordEvent.Finalize.ERROR_NONE -> if (!verificationRequired && bytes < VIDEO_BYTES &&
                durationNanos < TimeUnit.SECONDS.toNanos(VIDEO_SECONDS)
            ) {
                if (retire()) saved()
                return
            }
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> Unit
            else -> return fail("Unable to save the recording.")
        }
        enter(RecordingStage.CHECKING, STOP_GRACE_MS) { fail("Could not verify the recorded video.") }
        checking = scope.launch {
            if (verify()) {
                if (retire()) saved()
            } else fail("Could not verify the recorded video.")
        }
    }

    fun fail(message: String, rebind: Boolean = false) {
        if (retire(rebind)) onError(message, rebind)
    }

    fun retire(rebind: Boolean = false): Boolean {
        if (stage == RecordingStage.IDLE) return false
        stage = RecordingStage.IDLE
        deadline?.cancel()
        checking?.cancel()
        release(rebind)
        return true
    }
}

// spec/app/camera/index.md, "A photo is taken in Photo mode over a ready preview, one shutter at a time"
internal class CaptureOrientation(private val context: Context) {
    private var listener: OrientationEventListener? = null
    private var rotation: Int? = null

    fun observe(enabled: Boolean) {
        if (!enabled) {
            val previous = listener
            listener = null
            rotation = null
            previous?.disable()
            return
        }
        if (listener != null) return
        val next = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (listener === this && orientation in 0..359) {
                    rotation = UseCase.snapToSurfaceRotation(orientation)
                }
            }
        }
        if (next.canDetectOrientation()) {
            listener = next
            next.enable()
        }
    }

    private fun target(display: Display?): Int = rotation ?: display?.rotation ?: Surface.ROTATION_0

    fun atShutter(capture: ImageCapture, display: Display?) {
        capture.targetRotation = target(display)
    }

    fun atStart(capture: VideoCapture<*>, display: Display?) {
        capture.targetRotation = target(display)
    }
}

class CameraXController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    internal val orientation = CaptureOrientation(context)
    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AlphaCameraQrAnalysis").apply { isDaemon = true }
    }
    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: CameraRecording? = null
    private var activePreviewView: PreviewView? = null
    private var observedZoomState: LiveData<ZoomState>? = null
    private var zoomObserver: Observer<ZoomState>? = null

    suspend fun bind(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        mode: CameraMode,
        lens: CameraLens,
        flashMode: FlashMode,
        qrAnalyzer: ImageAnalysis.Analyzer?,
        onCapabilities: (
            hasBack: Boolean,
            hasFront: Boolean,
            boundLens: CameraLens,
            hasFlash: Boolean,
            minZoom: Float,
            maxZoom: Float,
            currentZoom: Float,
        ) -> Unit,
        onError: (String) -> Unit,
    ) {
        activePreviewView = previewView
        val provider = try {
            cameraProvider ?: ProcessCameraProvider.getInstance(context).await().also {
                cameraProvider = it
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            onError(t.message ?: "Unable to initialize camera hardware")
            return
        }

        val hasBack = runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
        val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
        if (!hasBack && !hasFront) {
            onError("No camera hardware detected on this device")
            return
        }

        val resolvedBoundLens = when {
            lens == CameraLens.FRONT && hasFront -> CameraLens.FRONT
            lens == CameraLens.BACK && hasBack -> CameraLens.BACK
            hasBack -> CameraLens.BACK
            else -> CameraLens.FRONT
        }
        val selector = if (resolvedBoundLens == CameraLens.FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }
        try {
            clearZoomObserver()
            unbindOwnedUseCases()
            previewUseCase = preview

            val boundCamera = when (mode) {
                CameraMode.PHOTO -> {
                    videoCapture = null
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setFlashMode(toCameraXFlash(flashMode))
                        .build()
                    imageCapture = capture
                    if (qrAnalyzer != null) {
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .setResolutionSelector(
                                ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            Size(1280, 720),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                        ),
                                    )
                                    .build(),
                            )
                            .build()
                            .also { it.setAnalyzer(analysisExecutor, qrAnalyzer) }
                        imageAnalysis = analysis
                        try {
                            provider.bindToLifecycle(lifecycleOwner, selector, preview, capture, analysis)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            analysis.clearAnalyzer()
                            imageAnalysis = null
                            provider.unbind(preview, capture, analysis)
                            provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                        }
                    } else {
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                    }
                }
                CameraMode.SCAN -> {
                    videoCapture = null
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setFlashMode(toCameraXFlash(flashMode))
                        .build()
                    imageCapture = capture
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                }
                CameraMode.VIDEO -> {
                    imageCapture = null
                    val recorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.fromOrderedList(
                                listOf(Quality.FHD, Quality.HD, Quality.SD),
                                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                            ),
                        )
                        .build()
                    val capture = VideoCapture.withOutput(recorder)
                    videoCapture = capture
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                }
            }
            activeCamera = boundCamera
            val zoom = boundCamera.cameraInfo.zoomState.value
            onCapabilities(
                hasBack,
                hasFront,
                resolvedBoundLens,
                boundCamera.cameraInfo.hasFlashUnit(),
                zoom?.minZoomRatio ?: 1.0f,
                zoom?.maxZoomRatio ?: 4.0f,
                zoom?.zoomRatio ?: 1.0f,
            )
            val zoomLiveData = boundCamera.cameraInfo.zoomState
            val observer = Observer<ZoomState> { state ->
                if (activeCamera === boundCamera && activePreviewView === previewView) {
                    onCapabilities(
                        hasBack,
                        hasFront,
                        resolvedBoundLens,
                        boundCamera.cameraInfo.hasFlashUnit(),
                        state.minZoomRatio,
                        state.maxZoomRatio,
                        state.zoomRatio,
                    )
                }
            }
            observedZoomState = zoomLiveData
            zoomObserver = observer
            zoomLiveData.observe(lifecycleOwner, observer)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            onError(t.message ?: "Unable to start camera preview")
        }
    }

    suspend fun applyFlash(mode: CameraMode, flashMode: FlashMode): Boolean {
        val camera = activeCamera ?: return false
        return try {
            val torch = mode == CameraMode.VIDEO && flashMode == FlashMode.ON
            if (camera.cameraInfo.hasFlashUnit()) {
                camera.cameraControl.enableTorch(torch).await()
                if (camera.cameraInfo.torchState.value != if (torch) TorchState.ON else TorchState.OFF) return false
            }
            if (activeCamera !== camera) return false
            if (mode == CameraMode.VIDEO) return camera.cameraInfo.hasFlashUnit()
            val capture = imageCapture ?: return false
            val desired = toCameraXFlash(flashMode)
            capture.flashMode = desired
            capture.flashMode == desired
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun applyZoom(ratio: Float): Boolean {
        val camera = activeCamera ?: return false
        val zoom = camera.cameraInfo.zoomState.value
        val clamped = if (zoom != null) {
            ratio.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
        } else {
            ratio.coerceAtLeast(1.0f)
        }
        return try {
            camera.cameraControl.setZoomRatio(clamped).await()
            activeCamera === camera && camera.cameraInfo.zoomState.value?.zoomRatio == ratio
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    fun focusAt(xPx: Float, yPx: Float) {
        val view = activePreviewView ?: return
        val camera = activeCamera ?: return
        val point = view.meteringPointFactory.createPoint(xPx, yPx)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        camera.cameraControl.startFocusAndMetering(action)
    }

    fun captureToTempFile(
        destinationFile: File,
        onCaptured: (File) -> Unit,
        onError: (String) -> Unit,
    ) {
        val capture = imageCapture
        if (capture == null) {
            onError("Camera is not ready for document scanning")
            return
        }
        orientation.atShutter(capture, activePreviewView?.display)
        destinationFile.parentFile?.mkdirs()
        val options = ImageCapture.OutputFileOptions.Builder(destinationFile).build()
        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    onCaptured(destinationFile)
                }

                override fun onError(exception: ImageCaptureException) {
                    onError(exception.message ?: "Document page capture failed")
                }
            },
        )
    }

    // spec/app/camera/agent.md, "Story: Take a photo for Alpha"
    internal fun detachPhotoCapture() {
        val pending = imageCapture ?: return
        clearZoomObserver()
        runCatching {
            cameraProvider?.unbind(pending)
            imageCapture = null
        }
    }

    fun takePhoto(
        externalOutputUri: Uri?,
        includeInlineThumbnail: Boolean,
        onSaved: (PhotoCaptureOutcome) -> Unit,
        onError: (String) -> Unit,
    ) {
        val capture = imageCapture
        if (capture == null) {
            onError("Camera is not ready for photo capture")
            return
        }

        orientation.atShutter(capture, activePreviewView?.display)
        if (externalOutputUri != null) {
            val stream = runCatching { context.contentResolver.openOutputStream(externalOutputUri) }.getOrNull()
            if (stream == null) {
                onError("Unable to open destination output URI")
                return
            }
            val options = ImageCapture.OutputFileOptions.Builder(stream).build()
            capture.takePicture(
                options,
                mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        if (runCatching { stream.use { it.flush() } }.isFailure) {
                            onError("Unable to finalize photo at destination")
                            return
                        }
                        val thumb = if (includeInlineThumbnail) {
                            decodeSmallThumbnail(context, externalOutputUri)
                        } else {
                            null
                        }
                        onSaved(PhotoCaptureOutcome(uri = externalOutputUri, thumbnail = thumb))
                    }

                    override fun onError(exception: ImageCaptureException) {
                        runCatching { stream.close() }
                        onError(exception.message ?: "Photo capture failed")
                    }
                },
            )
            return
        }

        val displayName = CameraFormatters.createMediaDisplayName(isVideo = false)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Camera")
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values,
        ).build()

        capture.takePicture(
            outputOptions,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val savedUri = outputFileResults.savedUri
                    if (savedUri == null || savedUri == Uri.EMPTY) {
                        onError("Photo saved without a usable media reference")
                        return
                    }
                    val thumb = if (includeInlineThumbnail) {
                        decodeSmallThumbnail(context, savedUri)
                    } else {
                        null
                    }
                    onSaved(PhotoCaptureOutcome(uri = savedUri, thumbnail = thumb))
                }

                override fun onError(exception: ImageCaptureException) {
                    onError(exception.message ?: "Photo capture failed")
                }
            },
        )
    }

    @SuppressLint("MissingPermission")
    fun startVideoRecording(
        externalOutputUri: Uri?,
        onStage: (RecordingStage) -> Unit,
        onProgress: (Long, Long) -> Unit,
        onFinished: (Uri) -> Unit,
        onError: (String, Boolean) -> Unit,
    ) {
        val capture = videoCapture
        if (capture == null) {
            onError("Camera is not ready for video recording", false)
            return
        }
        if (activeRecording != null) return

        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        var externalPfd = externalOutputUri?.let { uri ->
            runCatching { context.contentResolver.openFileDescriptor(uri, "w") }.getOrNull()
        }

        if (externalOutputUri != null && externalPfd == null) {
            onError("Unable to open destination output URI", false)
            return
        }
        fun closeOutput(): Boolean {
            val open = externalPfd ?: return true
            externalPfd = null
            return runCatching { open.close() }.isSuccess
        }

        var recorder: Recording? = null
        val attempt = CameraRecording(
            scope, onStage, stopRecorder = { recorder?.stop() },
            release = { rebind ->
                activeRecording = null
                runCatching { recorder?.close() }
                recorder = null
                closeOutput()
                if (rebind) {
                    clearZoomObserver()
                    runCatching { unbindOwnedUseCases() }
                }
            },
            onError = onError,
        )
        activeRecording = attempt
        try {
            orientation.atStart(capture, activePreviewView?.display)
            val destination = externalPfd
            val pending = if (destination != null) {
                val fdOptions = FileDescriptorOutputOptions.Builder(destination).apply {
                    setDurationLimitMillis(VIDEO_SECONDS * 1_000)
                    setFileSizeLimit(VIDEO_BYTES)
                }.build()
                capture.output.prepareRecording(context, fdOptions)
            } else {
                val displayName = CameraFormatters.createMediaDisplayName(isVideo = true)
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Camera")
                }
                val mediaOptions = MediaStoreOutputOptions.Builder(
                    context.contentResolver,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                ).apply {
                    setContentValues(values)
                    setDurationLimitMillis(VIDEO_SECONDS * 1_000)
                    setFileSizeLimit(VIDEO_BYTES)
                }.build()
                capture.output.prepareRecording(context, mediaOptions)
            }

            val configured = if (hasAudio) pending.withAudioEnabled() else pending
            recorder = configured.start(mainExecutor) { event ->
                if (activeRecording !== attempt) return@start
                when (event) {
                    is VideoRecordEvent.Start -> attempt.started()
                    is VideoRecordEvent.Status -> {
                        val stats = event.recordingStats
                        val tenths = TimeUnit.NANOSECONDS.toMillis(stats.recordedDurationNanos) / 100
                        attempt.status(tenths, stats.numBytesRecorded, onProgress)
                    }
                    is VideoRecordEvent.Finalize -> {
                        val uri = externalOutputUri ?: event.outputResults.outputUri
                        attempt.finish(
                            event.error, event.recordingStats.numBytesRecorded, event.recordingStats.recordedDurationNanos,
                            hasOutput = closeOutput() && uri != Uri.EMPTY,
                            verify = { verifyVideo(uri, externalOutputUri != null) }, saved = { onFinished(uri) },
                        )
                    }
                }
            }
        } catch (_: Exception) {
            attempt.fail("Unable to start video recording")
        }
    }

    // spec/app/camera/recording.md, "A recording the limit cut is saved only once the phone confirmed what it kept"
    private suspend fun verifyVideo(uri: Uri, external: Boolean): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (external && context.checkUriPermission(
                    uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                ) != PackageManager.PERMISSION_GRANTED
            ) return@runCatching false
            context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
                if (file.statSize !in 1L..VIDEO_BYTES) return@use false
                val media = MediaMetadataRetriever()
                try {
                    media.setDataSource(file.fileDescriptor)
                    media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes" &&
                        (media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) > 0L
                } finally {
                    media.release()
                }
            } == true
        }.getOrDefault(false)
    }

    fun stopVideoRecording() {
        activeRecording?.stop()
    }

    fun interruptVideoRecording() {
        activeRecording?.stopAndVerify()
    }

    fun release() {
        orientation.observe(false)
        clearZoomObserver()
        activeRecording?.retire()
        runCatching { unbindOwnedUseCases() }
        activePreviewView = null
        runCatching { analysisExecutor.shutdown() }
    }

    private fun unbindOwnedUseCases() {
        val owned = listOfNotNull(previewUseCase, imageCapture, imageAnalysis, videoCapture)
        imageAnalysis?.clearAnalyzer()
        if (owned.isNotEmpty()) cameraProvider?.unbind(*owned.toTypedArray())
        activeCamera = null
        imageAnalysis = null
        imageCapture = null
        videoCapture = null
        previewUseCase = null
    }

    private fun clearZoomObserver() {
        val observer = zoomObserver
        val liveData = observedZoomState
        zoomObserver = null
        observedZoomState = null
        if (observer != null && liveData != null) {
            runCatching { liveData.removeObserver(observer) }
        }
    }

    private fun toCameraXFlash(flashMode: FlashMode): Int = when (flashMode) {
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
        FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
    }
}

// spec/app/camera/index.md, "A photo is taken in Photo mode over a ready preview, one shutter at a time"
internal fun decodeSmallThumbnail(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver
    runCatching { resolver.loadThumbnail(uri, Size(512, 512), null) }.getOrNull()?.let { return it }
    return runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val (width, height) = ChatAttachmentImages.targetDimensions(info.size.width, info.size.height, 512)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(width, height)
        }
    }.getOrNull()
}

data class LoadedLatestThumbnail(
    val media: LastCapturedMedia,
    val bitmap: Bitmap?,
)

object LatestMediaLoader {
    suspend fun loadLatest(context: Context): LoadedLatestThumbnail? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val latestImage = queryLatest(
            resolver = resolver,
            owner = context.packageName,
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
        )
        val latestVideo = queryLatest(
            resolver = resolver,
            owner = context.packageName,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
        )
        val winner = listOfNotNull(latestImage, latestVideo).maxWithOrNull(LastCapturedMedia.newest)
            ?: return@withContext null
        val bitmap = loadThumbnailBitmap(context, winner.uriString.toUri())
        LoadedLatestThumbnail(media = winner, bitmap = bitmap)
    }

    suspend fun loadThumbnailForUri(context: Context, uriString: String): Bitmap? =
        withContext(Dispatchers.IO) {
            loadThumbnailBitmap(context, uriString.toUri())
        }

    private fun loadThumbnailBitmap(context: Context, uri: Uri): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(uri, Size(192, 192), null)
    }.getOrNull()

    private fun queryLatest(
        resolver: ContentResolver,
        owner: String,
        collection: Uri,
        isVideo: Boolean,
    ): LastCapturedMedia? = runCatching {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATE_ADDED,
        )
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.SIZE} > 0",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(owner))
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns._ID))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
        }
        resolver.query(collection, projection, args, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
            val dateSec = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED))
            val uri = ContentUris.withAppendedId(collection, id)
            LastCapturedMedia(
                uriString = uri.toString(),
                isVideo = isVideo,
                capturedAtMs = dateSec * 1_000L,
            )
        }
    }.getOrNull()
}
