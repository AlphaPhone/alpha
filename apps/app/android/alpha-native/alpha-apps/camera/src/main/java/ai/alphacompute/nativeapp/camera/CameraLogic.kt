package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// spec/app/camera/recording.md, "Story: Record a video"
enum class RecordingStage { IDLE, OPENING, STOP_WHEN_OPENED, RUNNING, STOPPING, CHECKING }

enum class CameraMode(val label: String, val wireId: String) {
    PHOTO("Photo", "photo"),
    VIDEO("Video", "video"),
    SCAN("Scan", "scan"),
}

enum class FlashMode(val label: String, val wireId: String) {
    AUTO("Auto", "auto"),
    ON("On", "on"),
    OFF("Off", "off"),
    ;

    fun next(): FlashMode = when (this) {
        AUTO -> ON
        ON -> OFF
        OFF -> AUTO
    }

    fun nextFor(cameraMode: CameraMode): FlashMode = when {
        cameraMode != CameraMode.VIDEO -> next()
        this == ON -> OFF
        else -> ON
    }

    companion object {
        fun fromWire(raw: String?): FlashMode? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "auto" -> AUTO
            "on", "true", "torch" -> ON
            "off", "false" -> OFF
            else -> null
        }
    }
}

enum class CameraLens(val label: String, val wireId: String) {
    BACK("Back", "back"),
    FRONT("Front", "front"),
    ;

    fun flipped(): CameraLens = if (this == BACK) FRONT else BACK

    companion object {
        fun fromWire(raw: String?): CameraLens? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "back", "rear", "wide", "main" -> BACK
            "front", "selfie" -> FRONT
            else -> null
        }
    }
}

enum class TimerOption(val seconds: Int, val label: String) {
    OFF(0, "Off"),
    THREE(3, "3s"),
    TEN(10, "10s"),
    ;

    fun next(): TimerOption = when (this) {
        OFF -> THREE
        THREE -> TEN
        TEN -> OFF
    }

    companion object {
        fun fromSeconds(seconds: Int?): TimerOption? = when (seconds) {
            0 -> OFF
            3 -> THREE
            10 -> TEN
            else -> null
        }
    }
}

enum class ZoomPreset(val ratio: Float, val label: String) {
    ULTRA_WIDE(0.5f, "0.5x"),
    STANDARD(1.0f, "1x"),
    TELE(2.0f, "2x"),
}

enum class CameraLaunchMode(val wireId: String, val isExternalCapture: Boolean, val isSecure: Boolean) {
    STANDARD("standard", false, false),
    IMAGE_CAPTURE("image_capture", true, false),
    VIDEO_CAPTURE("video_capture", true, false),
    STILL_IMAGE_CAMERA("still_image", false, false),
    STILL_IMAGE_SECURE("still_image_secure", false, true),
    DOCUMENT_SCAN("document_scan", true, false),
}

data class FocusIndicator(
    val xFraction: Float,
    val yFraction: Float,
    val triggeredAtMs: Long,
)

data class LastCapturedMedia(
    val uriString: String,
    val isVideo: Boolean,
    val capturedAtMs: Long = 0L,
) {
    val description: String get() = if (isVideo) "Open last video" else "Open last photo"

    companion object {
        // spec/app/camera/index.md, "An older library read never replaces a photo taken while it was pending"
        internal val newest = compareBy<LastCapturedMedia> { it.capturedAtMs }
            .thenBy { it.uriString.substringAfterLast('/').toLongOrNull() ?: 0L }
    }
}

data class ScannedDocPage(
    val id: String,
    val filePath: String,
    val filter: DocumentFilterMode,
    val capturedAtMs: Long = 0L,
)

// spec/app/camera/index.md, "Volume keys fire the available shutter while Camera is ready for the owner"
internal fun CameraUiState.volumeShutter(visible: Boolean, reviewing: Boolean): Boolean =
    visible && !reviewing && hasCameraPermission && isCameraReady && !isCapturingPhoto && !isSavingPdf &&
        countdownRemainingSec == null && when (recordingStage) {
            RecordingStage.IDLE -> mode != CameraMode.VIDEO || hasAudioPermission
            RecordingStage.RUNNING -> mode == CameraMode.VIDEO
            else -> false
        }

internal class CameraVolumeKeys {
    private val consumed = mutableMapOf<Int, Long>()

    fun down(key: Int, downTime: Long, repeats: Int, fire: () -> Boolean): Boolean {
        if (consumed[key] == downTime) return true
        if (repeats != 0) return false
        consumed.remove(key)
        if (!fire()) return false
        consumed[key] = downTime
        return true
    }

    fun up(key: Int, downTime: Long): Boolean = consumed.remove(key, downTime)
}

internal enum class CameraAccess {
    ASK_CAMERA, ASK_MICROPHONE, CAMERA_SETTINGS, MICROPHONE_SETTINGS,
}

data class CameraUiState(
    val mode: CameraMode = CameraMode.PHOTO,
    val lens: CameraLens = CameraLens.BACK,
    val flashMode: FlashMode = FlashMode.AUTO,
    val timerOption: TimerOption = TimerOption.OFF,
    val zoomRatio: Float = 1.0f,
    val minZoomRatio: Float = 0.5f,
    val maxZoomRatio: Float = 8.0f,
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val askedCamera: Boolean = false,
    val askedMicrophone: Boolean = false,
    val hasBackCamera: Boolean = true,
    val hasFrontCamera: Boolean = true,
    val hasFlashUnit: Boolean = true,
    val isCameraReady: Boolean = false,
    val isCapturingPhoto: Boolean = false,
    val recordingStage: RecordingStage = RecordingStage.IDLE,
    val recordingTenths: Long = 0L,
    val recordingBytes: Long = 0L,
    val countdownRemainingSec: Int? = null,
    val shutterFlashTick: Long = 0L,
    internal val previewRevision: Long = 0L,
    internal val captureBinding: Long = 0L,
    val focusIndicator: FocusIndicator? = null,
    val lastCapturedMedia: LastCapturedMedia? = null,
    val secureSessionMediaUris: List<String> = emptyList(),
    val launchMode: CameraLaunchMode = CameraLaunchMode.STANDARD,
    val externalOutputUri: String? = null,
    val qrScanEnabled: Boolean = true,
    val detectedCode: DetectedCode? = null,
    val documentFilter: DocumentFilterMode = DocumentFilterMode.ENHANCED,
    val scannedPages: List<ScannedDocPage> = emptyList(),
    val isSavingPdf: Boolean = false,
    val lastSavedPdfUri: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    // spec/app/camera/index.md, "Story: Open the camera"
    internal val access: CameraAccess?
        get() = when {
            launchMode.isSecure || isCapturingPhoto || isRecordingVideo || isSavingPdf || countdownRemainingSec != null -> null
            !hasCameraPermission -> if (askedCamera) CameraAccess.CAMERA_SETTINGS else CameraAccess.ASK_CAMERA
            mode != CameraMode.VIDEO || hasAudioPermission -> null
            askedMicrophone -> CameraAccess.MICROPHONE_SETTINGS
            else -> CameraAccess.ASK_MICROPHONE
        }

    val isRecordingVideo get() = recordingStage != RecordingStage.IDLE
    val canStopVideo get() = recordingStage == RecordingStage.OPENING || recordingStage == RecordingStage.RUNNING

    val recordingLabel: String
        get() = when (recordingStage) {
            RecordingStage.OPENING -> "Starting…"
            RecordingStage.STOP_WHEN_OPENED, RecordingStage.STOPPING -> "Stopping…"
            RecordingStage.CHECKING -> "Checking…"
            else -> CameraFormatters.formatRecordingDuration(recordingTenths / 10) + "." + recordingTenths % 10
        }

    // spec/app/camera/recording.md, "Within a minute of a limit, the timer also shows the time left"
    val recordingTimeLeft: String?
        get() {
            if (recordingStage != RecordingStage.RUNNING) return null
            val seconds = recordingTenths / 10
            val byTime = VIDEO_SECONDS - seconds
            val bySize = if (seconds >= 2 && recordingBytes > 0) {
                ((VIDEO_BYTES - recordingBytes) * seconds + recordingBytes - 1) / recordingBytes
            } else byTime
            val left = minOf(byTime, bySize)
            return if (left in 1L..60L) CameraFormatters.formatRecordingDuration(left) + " left" else null
        }

    // spec/app/camera/index.md, "The last capture opens in Photos"
    fun canOpenGallery(shown: LastCapturedMedia?): Boolean =
        !launchMode.isSecure && !isModeLocked && lastCapturedMedia === shown

    internal fun canOpenSavedPdf(shown: String): Boolean =
        !launchMode.isSecure && !isModeLocked && lastSavedPdfUri == shown

    val canExportPdf: Boolean
        get() = mode == CameraMode.SCAN && !launchMode.isSecure && scannedPages.isNotEmpty() &&
            !isSavingPdf && !isCapturingPhoto && !isRecordingVideo && countdownRemainingSec == null

    val canSwitchLens: Boolean
        get() = hasBackCamera && hasFrontCamera && !isRecordingVideo && !isSavingPdf && !isCapturingPhoto && countdownRemainingSec == null

    val isModeLocked: Boolean
        get() = launchMode == CameraLaunchMode.IMAGE_CAPTURE ||
            launchMode == CameraLaunchMode.VIDEO_CAPTURE ||
            launchMode == CameraLaunchMode.DOCUMENT_SCAN ||
            isRecordingVideo || isCapturingPhoto ||
            isSavingPdf ||
            countdownRemainingSec != null

    val availableZoomPresets: List<ZoomPreset>
        get() = ZoomPreset.entries.filter { preset ->
            preset == ZoomPreset.STANDARD ||
                (preset.ratio >= minZoomRatio - 0.05f && preset.ratio <= maxZoomRatio + 0.05f)
        }
}

object CameraFormatters {
    fun formatRecordingDuration(totalSeconds: Long): String {
        val safe = totalSeconds.coerceAtLeast(0L)
        val hours = safe / 3600L
        val minutes = (safe % 3600L) / 60L
        val seconds = safe % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatZoomLabel(ratio: Float): String {
        val safe = ratio.coerceAtLeast(0.1f)
        val roundedTenths = (safe * 10f).roundToInt() / 10f
        return if (abs(roundedTenths - roundedTenths.roundToInt()) < 0.05f) {
            "${roundedTenths.roundToInt()}x"
        } else {
            String.format(Locale.US, "%.1fx", roundedTenths)
        }
    }

    fun closestZoomPreset(ratio: Float, presets: List<ZoomPreset>): ZoomPreset? {
        if (presets.isEmpty()) return null
        return presets.minByOrNull { abs(it.ratio - ratio) }
            ?.takeIf { abs(it.ratio - ratio) <= 0.22f }
    }

    fun createMediaDisplayName(isVideo: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val stamp = formatter.format(Date(nowMs))
        return if (isVideo) "VID_$stamp.mp4" else "IMG_$stamp.jpg"
    }
}

data class ParsedCameraIntent(
    val launchMode: CameraLaunchMode,
    val initialMode: CameraMode,
    val preferredLens: CameraLens?,
    val externalOutputUri: String?,
)

object CameraIntentParser {
    const val ACTION_IMAGE_CAPTURE = "android.media.action.IMAGE_CAPTURE"
    const val ACTION_VIDEO_CAPTURE = "android.media.action.VIDEO_CAPTURE"
    const val ACTION_STILL_IMAGE_CAMERA = "android.media.action.STILL_IMAGE_CAMERA"
    const val ACTION_STILL_IMAGE_CAMERA_SECURE = "android.media.action.STILL_IMAGE_CAMERA_SECURE"
    const val ACTION_SCAN_DOCUMENT = "ai.alphacompute.action.SCAN_DOCUMENT"

    fun captureOutput(extra: String?, clip: String?, writable: (String) -> Boolean): String? {
        val target = extra ?: clip ?: return null
        require(clip == null || target == clip)
        val uri = java.net.URI.create(target)
        require(uri.scheme == "content" && !uri.rawAuthority.isNullOrBlank() && uri.rawFragment == null)
        require(writable(target))
        return target
    }

    fun parse(
        action: String?,
        outputUriString: String? = null,
        requestedFrontCamera: Boolean = false,
        cameraFacingExtra: Int? = null,
    ): ParsedCameraIntent {
        val lens = when {
            requestedFrontCamera -> CameraLens.FRONT
            cameraFacingExtra == 1 -> CameraLens.FRONT
            cameraFacingExtra == 0 -> CameraLens.BACK
            else -> null
        }
        return when (action) {
            ACTION_IMAGE_CAPTURE -> ParsedCameraIntent(
                launchMode = CameraLaunchMode.IMAGE_CAPTURE,
                initialMode = CameraMode.PHOTO,
                preferredLens = lens,
                externalOutputUri = outputUriString?.trim()?.takeIf { it.isNotEmpty() },
            )
            ACTION_VIDEO_CAPTURE -> ParsedCameraIntent(
                launchMode = CameraLaunchMode.VIDEO_CAPTURE,
                initialMode = CameraMode.VIDEO,
                preferredLens = lens,
                externalOutputUri = outputUriString?.trim()?.takeIf { it.isNotEmpty() },
            )
            ACTION_STILL_IMAGE_CAMERA -> ParsedCameraIntent(
                launchMode = CameraLaunchMode.STILL_IMAGE_CAMERA,
                initialMode = CameraMode.PHOTO,
                preferredLens = lens,
                externalOutputUri = null,
            )
            ACTION_STILL_IMAGE_CAMERA_SECURE -> ParsedCameraIntent(
                launchMode = CameraLaunchMode.STILL_IMAGE_SECURE,
                initialMode = CameraMode.PHOTO,
                preferredLens = lens,
                externalOutputUri = null,
            )
            ACTION_SCAN_DOCUMENT -> ParsedCameraIntent(
                launchMode = CameraLaunchMode.DOCUMENT_SCAN,
                initialMode = CameraMode.SCAN,
                preferredLens = CameraLens.BACK,
                externalOutputUri = null,
            )
            else -> ParsedCameraIntent(
                launchMode = CameraLaunchMode.STANDARD,
                initialMode = CameraMode.PHOTO,
                preferredLens = lens,
                externalOutputUri = null,
            )
        }
    }
}

private const val DISMISSED_CODE_MS = 5_000L

class CameraStore(
    initialState: CameraUiState = CameraUiState(),
) {
    private val _uiState = MutableStateFlow(initialState)
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()
    private val dismissedCodes = mutableMapOf<String, Long>()

    internal fun retainScans(processingPage: Boolean): CameraStore? {
        val state = _uiState.value
        if (state.launchMode.isSecure ||
            (state.launchMode.isExternalCapture && state.launchMode != CameraLaunchMode.DOCUMENT_SCAN) ||
            (state.mode != CameraMode.SCAN && state.scannedPages.isEmpty())
        ) return null
        val restored = CameraUiState(
            launchMode = state.launchMode,
            mode = state.mode,
            documentFilter = state.documentFilter,
            scannedPages = state.scannedPages,
            isSavingPdf = state.isSavingPdf,
            isCapturingPhoto = processingPage,
            lastSavedPdfUri = state.lastSavedPdfUri,
        )
        if (!processingPage && !state.isSavingPdf) return CameraStore(restored)
        _uiState.value = restored
        return this
    }

    private inline fun editPreview(change: (CameraUiState) -> CameraUiState) {
        _uiState.update { before ->
            val after = change(before)
            if (before.mode == after.mode && before.lens == after.lens && before.zoomRatio == after.zoomRatio &&
                before.flashMode == after.flashMode && before.timerOption == after.timerOption
            ) after else after.copy(previewRevision = before.previewRevision + 1)
        }
    }

    fun applyLaunchIntent(parsed: ParsedCameraIntent) {
        editPreview { state ->
            val resetMedia = state.launchMode.isSecure || parsed.launchMode.isSecure || parsed.launchMode.isExternalCapture
            state.copy(
                lastCapturedMedia = if (resetMedia) null else state.lastCapturedMedia,
                lastSavedPdfUri = if (resetMedia) null else state.lastSavedPdfUri,
                scannedPages = if (resetMedia) emptyList() else state.scannedPages,
                secureSessionMediaUris = emptyList(),
                launchMode = parsed.launchMode,
                mode = parsed.initialMode,
                lens = parsed.preferredLens ?: state.lens,
                externalOutputUri = parsed.externalOutputUri,
                detectedCode = null,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun updatePermissions(
        hasCamera: Boolean,
        hasAudio: Boolean,
        askedCamera: Boolean = false,
        askedMicrophone: Boolean = false,
    ) {
        _uiState.update { state ->
            state.copy(
                hasCameraPermission = hasCamera,
                hasAudioPermission = hasAudio,
                askedCamera = askedCamera,
                askedMicrophone = askedMicrophone,
                errorMessage = if (hasCamera) null else state.errorMessage,
            )
        }
    }

    fun updateHardwareCapabilities(
        hasBackCamera: Boolean,
        hasFrontCamera: Boolean,
        hasFlashUnit: Boolean,
        minZoomRatio: Float,
        maxZoomRatio: Float,
        currentZoomRatio: Float,
        isReady: Boolean = true,
    ) {
        val safeMin = minZoomRatio.coerceAtLeast(0.25f)
        val safeMax = maxZoomRatio.coerceAtLeast(safeMin)
        val clampedZoom = currentZoomRatio.coerceIn(safeMin, safeMax)
        _uiState.update { state ->
            val resolvedLens = when {
                state.lens == CameraLens.BACK && !hasBackCamera && hasFrontCamera -> CameraLens.FRONT
                state.lens == CameraLens.FRONT && !hasFrontCamera && hasBackCamera -> CameraLens.BACK
                else -> state.lens
            }
            state.copy(
                hasBackCamera = hasBackCamera,
                hasFrontCamera = hasFrontCamera,
                hasFlashUnit = hasFlashUnit,
                minZoomRatio = safeMin,
                maxZoomRatio = safeMax,
                zoomRatio = clampedZoom,
                lens = resolvedLens,
                isCameraReady = isReady,
                errorMessage = if (isReady) null else state.errorMessage,
            )
        }
    }

    fun selectMode(mode: CameraMode): Boolean {
        val current = _uiState.value
        if (current.isModeLocked) return false
        if (current.mode == mode) return true
        editPreview {
            it.copy(
                mode = mode,
                detectedCode = if (mode == CameraMode.PHOTO) it.detectedCode else null,
                statusMessage = null,
                errorMessage = null,
            )
        }
        return true
    }

    fun switchLens(): Boolean {
        val current = _uiState.value
        if (!current.canSwitchLens) return false
        editPreview {
            it.copy(
                lens = it.lens.flipped(),
                zoomRatio = 1.0f.coerceIn(it.minZoomRatio, it.maxZoomRatio),
                focusIndicator = null,
                detectedCode = null,
                errorMessage = null,
            )
        }
        return true
    }

    fun setLens(lens: CameraLens): Boolean {
        val current = _uiState.value
        if (current.isRecordingVideo || current.isCapturingPhoto || current.isSavingPdf || current.countdownRemainingSec != null) return false
        if (lens == CameraLens.BACK && !current.hasBackCamera) return false
        if (lens == CameraLens.FRONT && !current.hasFrontCamera) return false
        editPreview {
            it.copy(
                lens = lens,
                zoomRatio = 1.0f.coerceIn(it.minZoomRatio, it.maxZoomRatio),
                focusIndicator = null,
                detectedCode = null,
            )
        }
        return true
    }

    fun cycleFlash(): FlashMode {
        var nextMode = FlashMode.AUTO
        editPreview { state ->
            nextMode = state.flashMode.nextFor(state.mode)
            state.copy(flashMode = nextMode, statusMessage = "Flash: ${nextMode.label}")
        }
        return nextMode
    }

    fun setFlash(mode: FlashMode): Boolean {
        val current = _uiState.value
        val normalized = cameraEffectiveFlash(current.mode, mode)
        val effectiveCurrent = cameraEffectiveFlash(current.mode, current.flashMode)
        if (effectiveCurrent == normalized && current.flashMode == normalized) return false
        editPreview { state ->
            val label = if (state.mode == CameraMode.VIDEO) {
                cameraFlashChoiceLabel(CameraMode.VIDEO, normalized)
            } else {
                "Flash: ${normalized.label}"
            }
            state.copy(flashMode = normalized, statusMessage = label)
        }
        return true
    }

    fun cycleTimer(): TimerOption {
        var nextTimer = TimerOption.OFF
        editPreview { state ->
            nextTimer = state.timerOption.next()
            state.copy(timerOption = nextTimer, statusMessage = "Timer: ${nextTimer.label}")
        }
        return nextTimer
    }

    fun setTimer(option: TimerOption) {
        editPreview { it.copy(timerOption = option, statusMessage = "Timer: ${option.label}") }
    }

    fun cycleDocumentFilter(): DocumentFilterMode {
        var next = DocumentFilterMode.ENHANCED
        _uiState.update { state ->
            next = state.documentFilter.next()
            state.copy(documentFilter = next, statusMessage = "Scan filter: ${next.label}")
        }
        return next
    }

    fun setDocumentFilter(filter: DocumentFilterMode) {
        _uiState.update { it.copy(documentFilter = filter, statusMessage = "Scan filter: ${filter.label}") }
    }

    fun onCodeDetected(code: DetectedCode) {
        val dismissedAtMs = dismissedCodes.remove(code.rawValue)
        if (dismissedAtMs != null && code.detectedAtMs - dismissedAtMs < DISMISSED_CODE_MS) {
            dismissedCodes[code.rawValue] = code.detectedAtMs
            return
        }
        _uiState.update { state ->
            if (!state.qrScanEnabled || state.mode != CameraMode.PHOTO || state.launchMode.isSecure || state.countdownRemainingSec != null) {
                state
            } else {
                state.copy(detectedCode = code)
            }
        }
    }

    fun dismissDetectedCode(nowMs: Long = System.currentTimeMillis()) {
        _uiState.value.detectedCode?.let { dismissedCodes[it.rawValue] = nowMs }
        clearDetectedCode()
    }

    fun clearDetectedCode() {
        _uiState.update { it.copy(detectedCode = null) }
    }

    fun clearExpiredDetectedCode(nowMs: Long, ttlMs: Long = 8_000L) {
        _uiState.update { state ->
            val current = state.detectedCode ?: return@update state
            if (nowMs - current.detectedAtMs >= ttlMs) {
                state.copy(detectedCode = null)
            } else {
                state
            }
        }
    }

    fun addScannedPage(page: ScannedDocPage) {
        _uiState.update { state ->
            val updated = state.scannedPages + page
            state.copy(
                isCapturingPhoto = false,
                scannedPages = updated,
                lastSavedPdfUri = null,
                statusMessage = if (updated.size == 1) "Page 1 captured" else "${updated.size} pages ready",
                errorMessage = null,
            )
        }
    }

    fun removeScannedPage(pageId: String): ScannedDocPage? {
        if (_uiState.value.isSavingPdf) return null
        var removed: ScannedDocPage? = null
        _uiState.update { state ->
            removed = state.scannedPages.firstOrNull { it.id == pageId }
            val remaining = state.scannedPages.filterNot { it.id == pageId }
            state.copy(scannedPages = remaining)
        }
        return removed
    }

    fun clearScannedPages(): List<ScannedDocPage> {
        if (_uiState.value.isSavingPdf) return emptyList()
        val previous = _uiState.value.scannedPages
        _uiState.update { it.copy(scannedPages = emptyList(), statusMessage = null) }
        return previous
    }

    fun markPdfSavingStarted(): Boolean {
        val state = _uiState.value
        if (!state.canExportPdf) return false
        return _uiState.compareAndSet(state, state.copy(isSavingPdf = true, errorMessage = null, statusMessage = "Saving PDF…"))
    }

    fun markPdfSaved(uriString: String) {
        _uiState.update {
            it.copy(
                isSavingPdf = false,
                scannedPages = emptyList(),
                lastSavedPdfUri = uriString,
                statusMessage = "PDF saved.",
                errorMessage = null,
            )
        }
    }

    fun markPdfSaveFailed(message: String) {
        _uiState.update {
            it.copy(
                isSavingPdf = false,
                statusMessage = null,
                errorMessage = message.ifBlank { "Unable to save PDF" },
            )
        }
    }

    fun clearLastSavedPdfUri() {
        _uiState.update { if (it.launchMode == CameraLaunchMode.DOCUMENT_SCAN) it else it.copy(lastSavedPdfUri = null) }
    }

    fun setZoomRatio(requestedRatio: Float): Float {
        if (!requestedRatio.isFinite()) return _uiState.value.zoomRatio
        var applied = 1.0f
        editPreview { state ->
            applied = requestedRatio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
            state.copy(zoomRatio = applied)
        }
        return applied
    }

    fun applyZoomPreset(preset: ZoomPreset): Float = setZoomRatio(preset.ratio)

    fun scaleZoomBy(scaleFactor: Float): Float {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return _uiState.value.zoomRatio
        return setZoomRatio(_uiState.value.zoomRatio * scaleFactor)
    }

    fun showFocusIndicator(xFraction: Float, yFraction: Float, nowMs: Long = System.currentTimeMillis()) {
        _uiState.update {
            it.copy(
                focusIndicator = FocusIndicator(
                    xFraction = xFraction.coerceIn(0f, 1f),
                    yFraction = yFraction.coerceIn(0f, 1f),
                    triggeredAtMs = nowMs,
                ),
            )
        }
    }

    fun clearFocusIndicator() {
        _uiState.update { it.copy(focusIndicator = null) }
    }

    fun setCountdown(remainingSeconds: Int?) {
        _uiState.update { it.copy(countdownRemainingSec = remainingSeconds?.coerceAtLeast(1)) }
    }

    fun markPhotoCaptureStarted(nowMs: Long = System.currentTimeMillis()) {
        _uiState.update {
            it.copy(
                isCapturingPhoto = true,
                countdownRemainingSec = null,
                shutterFlashTick = nowMs,
                errorMessage = null,
            )
        }
    }

    fun markPhotoCaptured(uriString: String, nowMs: Long = System.currentTimeMillis()) {
        _uiState.update { state ->
            val updatedSecure = if (state.launchMode.isSecure) {
                (listOf(uriString) + state.secureSessionMediaUris).distinct()
            } else {
                state.secureSessionMediaUris
            }
            state.copy(
                isCapturingPhoto = false,
                lastCapturedMedia = LastCapturedMedia(uriString = uriString, isVideo = false, capturedAtMs = nowMs),
                secureSessionMediaUris = updatedSecure,
                statusMessage = "Photo saved",
                errorMessage = null,
            )
        }
    }

    internal fun retirePhotoCapture(rebind: Boolean = false) {
        _uiState.update {
            if (rebind) it.copy(isCapturingPhoto = false, isCameraReady = false, captureBinding = it.captureBinding + 1)
            else it.copy(isCapturingPhoto = false)
        }
    }

    fun markPhotoCaptureFailed(message: String) {
        _uiState.update {
            it.copy(
                isCapturingPhoto = false,
                countdownRemainingSec = null,
                errorMessage = message.ifBlank { "Unable to capture photo" },
            )
        }
    }

    fun setRecordingStage(stage: RecordingStage) {
        _uiState.update {
            it.copy(
                recordingStage = stage,
                recordingTenths = if (stage == RecordingStage.OPENING) 0L else it.recordingTenths,
                recordingBytes = if (stage == RecordingStage.OPENING) 0L else it.recordingBytes,
                countdownRemainingSec = null,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun updateRecordingProgress(tenths: Long, bytes: Long) {
        _uiState.update { state ->
            if (state.recordingStage != RecordingStage.RUNNING) state
            else state.copy(
                recordingTenths = tenths.coerceIn(state.recordingTenths, VIDEO_SECONDS * 10),
                recordingBytes = bytes.coerceIn(state.recordingBytes, VIDEO_BYTES),
            )
        }
    }

    fun markVideoRecordingStopped(uriString: String?, nowMs: Long = System.currentTimeMillis()) {
        _uiState.update { state ->
            val media = uriString?.takeIf { it.isNotBlank() }?.let {
                LastCapturedMedia(uriString = it, isVideo = true, capturedAtMs = nowMs)
            } ?: state.lastCapturedMedia
            val updatedSecure = if (state.launchMode.isSecure && !uriString.isNullOrBlank()) {
                (listOf(uriString) + state.secureSessionMediaUris).distinct()
            } else {
                state.secureSessionMediaUris
            }
            state.copy(
                recordingStage = RecordingStage.IDLE,
                recordingTenths = 0L,
                recordingBytes = 0L,
                lastCapturedMedia = media,
                secureSessionMediaUris = updatedSecure,
                statusMessage = if (!uriString.isNullOrBlank()) "Video saved" else state.statusMessage,
                errorMessage = null,
            )
        }
    }

    fun markVideoRecordingFailed(message: String, rebind: Boolean) {
        _uiState.update {
            it.copy(
                recordingStage = RecordingStage.IDLE,
                recordingTenths = 0L,
                recordingBytes = 0L,
                isCameraReady = it.isCameraReady && !rebind,
                captureBinding = if (rebind) it.captureBinding + 1 else it.captureBinding,
                statusMessage = if (rebind) message else null,
                errorMessage = if (rebind) null else message.ifBlank { "Unable to record video" },
            )
        }
    }

    fun updateLatestMedia(media: LastCapturedMedia?) {
        _uiState.update { state ->
            if (state.launchMode.isSecure && media != null && media.uriString !in state.secureSessionMediaUris) {
                state
            } else {
                state.copy(lastCapturedMedia = media)
            }
        }
    }

    fun setStatusMessage(message: String?) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun setErrorMessage(message: String?) {
        _uiState.update { it.copy(errorMessage = message) }
    }
}

object CameraContextBuilder {
    fun fromState(state: CameraUiState): ForegroundContextSnapshot {
        val screen = when {
            !state.hasCameraPermission -> "permission"
            state.isRecordingVideo -> "recording"
            state.mode == CameraMode.SCAN -> "scan"
            else -> state.mode.wireId
        }
        val summary = when {
            !state.hasCameraPermission -> "Camera permission required"
            state.isRecordingVideo -> "Recording video ${state.recordingLabel}"
            state.mode == CameraMode.SCAN -> "Document scan (${state.scannedPages.size} pages, ${state.documentFilter.label})"
            state.countdownRemainingSec != null -> "Timer countdown ${state.countdownRemainingSec}s"
            else -> "${state.mode.label} mode (${state.lens.label} lens, ${CameraFormatters.formatZoomLabel(state.zoomRatio)})"
        }
        return ForegroundContextSnapshot(
            view = "camera",
            route = "/camera/${state.mode.wireId}",
            screen = screen,
            summary = summary,
            sensitive = state.launchMode.isSecure || state.detectedCode?.requiresOwner == true,
            metadata = buildMap {
                put("mode", state.mode.wireId)
                put("lens", state.lens.wireId)
                put("flash", state.flashMode.wireId)
                put("timerSec", state.timerOption.seconds.toString())
                put("zoom", CameraFormatters.formatZoomLabel(state.zoomRatio))
                put("recording", state.isRecordingVideo.toString())
                put("scannedPages", state.scannedPages.size.toString())
                put("permissionGranted", state.hasCameraPermission.toString())
            },
        )
    }
}

// spec/app/camera/index.md, "An agent may name a lens, but approval still belongs to the owner looking through it"
internal class AgentPhotoRequest(val verified: VerifiedAgentOpen, private val lens: CameraLens?) {
    private var awaitingImage = true

    fun claimImageResult(): Boolean = awaitingImage.also { awaitingImage = false }

    // spec/app/camera/agent.md, "Story: Take a photo for Alpha"
    fun interruptShutter(store: CameraStore, detach: () -> Unit) {
        if (!claimImageResult()) return
        detach()
        store.retirePhotoCapture(rebind = true)
    }

    fun refusal(state: CameraUiState): String? = when {
        !state.hasCameraPermission -> "PermissionDenied"
        state.detectedCode?.requiresOwner == true -> "Protected"
        state.launchMode != CameraLaunchMode.STANDARD || state.mode != CameraMode.PHOTO ||
            state.isModeLocked || state.externalOutputUri != null || state.errorMessage != null ||
            (lens == CameraLens.FRONT && !state.hasFrontCamera) ||
            (lens == CameraLens.BACK && !state.hasBackCamera) -> AlphaAgentOpenContract.FAIL_NOT_READY
        else -> null
    }

    fun canConfirm(state: CameraUiState, liveLens: CameraLens?, shown: CameraUiState): Boolean =
        awaitingImage && refusal(state) == null && state.isCameraReady && liveLens == state.lens &&
            (lens == null || state.lens == lens) && state.lens == shown.lens &&
            state.previewRevision == shown.previewRevision && state.captureBinding == shown.captureBinding
}

internal object CameraAgentOpenHandler {
    fun apply(
        store: CameraStore,
        verified: VerifiedAgentOpen,
        onTriggerPhotoCapture: ((AgentPhotoRequest) -> Unit)? = null,
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "camera")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val state = store.uiState.value
        if (state.launchMode.isSecure || state.launchMode.isExternalCapture || state.isRecordingVideo ||
            state.isCapturingPhoto || state.isSavingPdf || state.countdownRemainingSec != null
        ) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val first = target.firstSegment()?.lowercase(Locale.ROOT)
        val isCapture = first == "capture" || first == "take" || first == "shutter"
        if (isCapture) {
            val lenses = listOfNotNull(
                target.queryParams["lens"], target.queryParams["facing"],
                target.payloadString("lens"), target.payloadString("facing"),
            ).map { CameraLens.fromWire(it) }.distinct()
            val requested = lenses.singleOrNull()
            if (!verified.expectsReceipt || onTriggerPhotoCapture == null || target.pathSegments.size != 1 ||
                (lenses.isNotEmpty() && requested == null) ||
                target.queryOrPayload("mode")?.let { !it.equals("photo", ignoreCase = true) } == true
            ) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
            if (state.detectedCode?.requiresOwner == true) {
                verified.reply(false, null, "Protected")
                return false
            }
            if (state.launchMode != CameraLaunchMode.STANDARD || !store.selectMode(CameraMode.PHOTO) ||
                (requested != null && !store.setLens(requested))
            ) {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                return false
            }
            onTriggerPhotoCapture(AgentPhotoRequest(verified, requested))
            return true
        }
        when (first) {
            "photo", "still", "qr" -> store.selectMode(CameraMode.PHOTO)
            "video", "record" -> store.selectMode(CameraMode.VIDEO)
            "scan", "document", "doc" -> store.selectMode(CameraMode.SCAN)
            "selfie", "front" -> store.setLens(CameraLens.FRONT)
            "back", "rear" -> store.setLens(CameraLens.BACK)
            null, "open", "camera" -> Unit
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
        target.queryOrPayload("mode")?.lowercase(Locale.ROOT)?.let { rawMode ->
            when (rawMode) {
                "photo", "qr" -> store.selectMode(CameraMode.PHOTO)
                "video" -> store.selectMode(CameraMode.VIDEO)
                "scan", "document", "doc" -> store.selectMode(CameraMode.SCAN)
            }
        }
        target.queryOrPayload("lens", "facing")?.let { rawLens ->
            CameraLens.fromWire(rawLens)?.let { requestedLens ->
                store.setLens(requestedLens)
            }
        }
        target.queryOrPayload("flash")?.let { rawFlash ->
            FlashMode.fromWire(rawFlash)?.let(store::setFlash)
        }
        target.queryOrPayload("timer")?.toIntOrNull()?.let { sec ->
            TimerOption.fromSeconds(sec)?.let(store::setTimer)
        }
        target.queryOrPayload("zoom")?.toFloatOrNull()?.let { zoom ->
            store.setZoomRatio(zoom)
        }
        val current = store.uiState.value
        val resultJson =
            """{"view":"camera","mode":"${BinderJsonCodec.escape(current.mode.wireId)}","lens":"${BinderJsonCodec.escape(current.lens.wireId)}"}"""
        verified.reply(true, resultJson, null)
        return true
    }
}
