package ai.alphacompute.nativeapp.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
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
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PhotoCaptureOutcome(
    val uri: Uri,
    val thumbnail: Bitmap?,
)

class CameraXController(
    private val context: Context,
) {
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
    private var activeRecording: Recording? = null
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
        onStarted: () -> Unit,
        onElapsedSec: (Long) -> Unit,
        onFinished: (Uri?) -> Unit,
        onError: (String) -> Unit,
    ) {
        val capture = videoCapture
        if (capture == null) {
            onError("Camera is not ready for video recording")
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
            onError("Unable to open destination output URI")
            return
        }
        try {
            val pending = if (externalPfd != null) {
                val fdOptions = FileDescriptorOutputOptions.Builder(externalPfd).build()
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
                ).setContentValues(values).build()
                capture.output.prepareRecording(context, mediaOptions)
            }

            val configured = if (hasAudio) pending.withAudioEnabled() else pending
            activeRecording = configured.start(mainExecutor) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> onStarted()
                    is VideoRecordEvent.Status -> {
                        val elapsedSec = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                        onElapsedSec(elapsedSec)
                    }
                    is VideoRecordEvent.Finalize -> {
                        activeRecording = null
                        runCatching { externalPfd?.close() }
                        externalPfd = null
                        if (event.hasError()) {
                            onError(event.cause?.message ?: "Video recording failed (${event.error})")
                        } else {
                            val savedUri = externalOutputUri ?: event.outputResults.outputUri
                            if (savedUri == Uri.EMPTY) {
                                onError("Video saved without a usable media reference")
                            } else {
                                onFinished(savedUri)
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            activeRecording = null
            runCatching { externalPfd?.close() }
            externalPfd = null
            onError(t.message ?: "Unable to start video recording")
        }
    }

    fun stopVideoRecording() {
        activeRecording?.stop()
    }

    fun release() {
        clearZoomObserver()
        runCatching { activeRecording?.stop() }
        activeRecording = null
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

    private fun decodeSmallThumbnail(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        runCatching { resolver.loadThumbnail(uri, Size(512, 512), null) }.getOrNull()?.let { return it }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (maxDim / inSampleSize > 512) inSampleSize *= 2
            }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }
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
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
        )
        val latestVideo = queryLatest(
            resolver = resolver,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
        )
        val winner = listOfNotNull(latestImage, latestVideo).maxByOrNull { it.capturedAtMs }
            ?: return@withContext null
        val bitmap = loadThumbnailBitmap(context, Uri.parse(winner.uriString))
        LoadedLatestThumbnail(media = winner, bitmap = bitmap)
    }

    suspend fun loadThumbnailForUri(context: Context, uriString: String): Bitmap? =
        withContext(Dispatchers.IO) {
            loadThumbnailBitmap(context, Uri.parse(uriString))
        }

    private fun loadThumbnailBitmap(context: Context, uri: Uri): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(uri, Size(192, 192), null)
    }.getOrNull()

    private fun queryLatest(
        resolver: android.content.ContentResolver,
        collection: Uri,
        isVideo: Boolean,
    ): LastCapturedMedia? = runCatching {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATE_ADDED,
        )
        val sortOrder = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        resolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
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
