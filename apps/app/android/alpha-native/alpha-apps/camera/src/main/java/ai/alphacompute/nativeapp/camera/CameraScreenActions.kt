package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal const val CAMERA_SHUTTER_PHOTO_LABEL = "Take photo"
internal const val CAMERA_SHUTTER_SCAN_LABEL = "Scan page"
internal const val CAMERA_START_VIDEO_LABEL = "Start recording"
internal const val CAMERA_STOP_VIDEO_LABEL = "Stop recording"
internal const val CAMERA_CANCEL_TIMER_LABEL = "Cancel timer"
internal const val CAMERA_SWITCH_TO_FRONT_LABEL = "Switch to front camera"
internal const val CAMERA_SWITCH_TO_BACK_LABEL = "Switch to back camera"
internal const val CAMERA_OPEN_GALLERY_LABEL = "Open gallery"
internal const val CAMERA_PERMISSION_HEADING = "Allow camera access"
internal const val CAMERA_GRANT_ACCESS_LABEL = "Grant camera access"
internal const val CAMERA_DISMISS_CODE_LABEL = "Dismiss detected code"

internal fun cameraSwitchLensLabel(lens: CameraLens): String = when (lens) {
    CameraLens.BACK -> CAMERA_SWITCH_TO_FRONT_LABEL
    CameraLens.FRONT -> CAMERA_SWITCH_TO_BACK_LABEL
}

internal fun cameraFlashChoices(cameraMode: CameraMode): List<FlashMode> = when (cameraMode) {
    CameraMode.VIDEO -> listOf(FlashMode.OFF, FlashMode.ON)
    else -> listOf(FlashMode.OFF, FlashMode.AUTO, FlashMode.ON)
}

internal fun cameraEffectiveFlash(cameraMode: CameraMode, flash: FlashMode): FlashMode =
    if (cameraMode == CameraMode.VIDEO && flash != FlashMode.ON) FlashMode.OFF else flash

internal fun cameraFlashChoiceLabel(cameraMode: CameraMode, choice: FlashMode): String = when (cameraMode) {
    CameraMode.VIDEO -> if (choice == FlashMode.ON) "Light on" else "Light off"
    else -> when (choice) {
        FlashMode.OFF -> "Flash off"
        FlashMode.AUTO -> "Flash auto"
        FlashMode.ON -> "Flash on"
    }
}

internal fun cameraTimerButtonLabel(option: TimerOption): String = "Timer: ${option.label}"

internal fun cameraFilterButtonLabel(filter: DocumentFilterMode): String = "Filter: ${filter.label}"

internal data class CameraPreviewSettings(
    val mode: CameraMode,
    val lens: CameraLens,
    val flashMode: FlashMode,
    val timerOption: TimerOption,
    val hasFlashUnit: Boolean,
    val canSwitchLens: Boolean,
    val zoomRatio: Float,
    val zoomPresets: List<ZoomPreset>,
    val revision: Long,
)

internal fun CameraUiState.previewSettings(): CameraPreviewSettings? =
    if (!isCameraReady || !hasCameraPermission || launchMode != CameraLaunchMode.STANDARD || mode == CameraMode.SCAN ||
        isCapturingPhoto || isRecordingVideo || countdownRemainingSec != null || detectedCode != null ||
        isSavingPdf || errorMessage != null
    ) null else CameraPreviewSettings(
        mode, lens, flashMode, timerOption, hasFlashUnit, canSwitchLens, zoomRatio,
        availableZoomPresets.filter { lens == CameraLens.BACK && it.ratio in minZoomRatio..maxZoomRatio },
        previewRevision,
    )

internal class CameraPreviewVisit

sealed interface CameraScreenFrame

internal class CameraPermissionFrame(val visit: CameraPreviewVisit, val state: CameraUiState) : CameraScreenFrame

@ConsistentCopyVisibility
data class CameraPreviewFrame internal constructor(
    internal val visit: CameraPreviewVisit,
    internal val settings: CameraPreviewSettings,
    internal val preview: Any,
    internal val flashApplied: Boolean,
    internal val mountedControls: Set<String>,
    internal val zoomApplied: Boolean,
) : CameraScreenFrame

internal class CameraPreviewFrames {
    var notice: CameraPermissionFrame? = null
        private set

    fun permissionNotice(visit: CameraPreviewVisit?, state: CameraUiState, controls: Set<String>): CameraPermissionFrame? {
        notice = if (visit == null || state.hasCameraPermission || state.launchMode != CameraLaunchMode.STANDARD ||
            state.mode == CameraMode.SCAN || state.externalOutputUri != null || state.detectedCode != null ||
            state.isCapturingPhoto || state.isModeLocked || state.scannedPages.isNotEmpty() ||
            controls.singleOrNull() != CAMERA_PERMISSION_HEADING
        ) null else notice?.takeIf { it.visit === visit && it.state === state } ?: CameraPermissionFrame(visit, state)
        return notice
    }

    private data class Observation(
        val visit: CameraPreviewVisit,
        val settings: CameraPreviewSettings,
        val frame: CameraPreviewFrame?,
    )

    private val current = MutableStateFlow<Observation?>(null)

    fun rendered(
        visit: CameraPreviewVisit?,
        state: CameraUiState,
        preview: Any?,
        flashApplied: Boolean,
        controls: Set<String>,
        zoomApplied: Boolean,
    ) {
        val settings = state.previewSettings()
        current.value = if (visit == null || settings == null) null else {
            val frame = preview?.let { CameraPreviewFrame(visit, settings, it, flashApplied, controls, zoomApplied) }
            Observation(visit, settings, frame)
        }
    }

    fun current(state: CameraUiState): CameraPreviewFrame? =
        current.value?.takeIf { it.settings == state.previewSettings() }?.frame

    suspend fun confirm(
        origin: CameraPreviewFrame,
        expectedMode: CameraMode,
        expectedLens: CameraLens,
        expectedFlash: FlashMode? = null,
        expectedZoom: ZoomPreset? = null,
        expectedTimer: TimerOption? = null,
    ): Boolean? {
        val revision = origin.settings.revision + 1
        val samePreview = expectedZoom != null || expectedFlash != null || expectedTimer != null
        fun expected(settings: CameraPreviewSettings): Boolean =
            settings.revision == revision && settings.mode == expectedMode && settings.lens == expectedLens &&
                settings.timerOption == (expectedTimer ?: origin.settings.timerOption) &&
                (!samePreview || (settings.flashMode == (expectedFlash ?: origin.settings.flashMode) &&
                    settings.zoomRatio == (expectedZoom?.ratio ?: origin.settings.zoomRatio)))

        fun confirms(frame: CameraPreviewFrame?): Boolean {
            if (frame == null || !expected(frame.settings)) return false
            return when {
                expectedZoom != null -> frame.preview === origin.preview && frame.zoomApplied &&
                    expectedZoom.label in frame.mountedControls
                expectedFlash != null -> frame.preview === origin.preview && frame.flashApplied &&
                    cameraFlashChoices(expectedMode).all {
                        cameraFlashChoiceLabel(expectedMode, it) in frame.mountedControls
                    }
                expectedTimer != null -> frame.preview === origin.preview &&
                    cameraTimerButtonLabel(expectedTimer) in frame.mountedControls
                else -> frame.preview !== origin.preview
            }
        }

        val observed = current.first { candidate ->
            candidate == null || candidate.visit !== origin.visit ||
                (candidate.settings != origin.settings && !expected(candidate.settings)) ||
                (samePreview && candidate.frame != null && candidate.frame.preview !== origin.preview) ||
                confirms(candidate.frame)
        }
        return true.takeIf { observed != null && observed.visit === origin.visit && confirms(observed.frame) }
    }
}

// spec/app/camera/index.md, "Alpha confirms a Camera setting on the viewfinder that accepted its press"
internal fun CameraStore.cameraScreenSurface(frame: CameraScreenFrame, frames: CameraPreviewFrames): ScreenSurface? =
    when (frame) {
        is CameraPermissionFrame -> if (frame === frames.notice && uiState.value === frame.state) {
            ScreenSurface("camera", "camera-permission", listOf(ScreenControl.Heading(CAMERA_PERMISSION_HEADING)))
        } else null
        is CameraPreviewFrame -> previewSurface(frame, frames)
    }

private fun CameraStore.previewSurface(frame: CameraPreviewFrame, frames: CameraPreviewFrames): ScreenSurface? {
    val state = frame.settings
    suspend fun change(
        mode: CameraMode = state.mode,
        lens: CameraLens = state.lens,
        flash: FlashMode? = null,
        zoom: ZoomPreset? = null,
        timer: TimerOption? = null,
        set: () -> Boolean,
    ): Boolean? {
        if (frames.current(uiState.value) !== frame || !set()) return false
        return frames.confirm(frame, mode, lens, flash, zoom, timer)?.takeIf {
            frames.current(uiState.value)?.settings?.revision == state.revision + 1
        }
    }

    val controls = buildList {
        val otherMode = if (state.mode == CameraMode.PHOTO) CameraMode.VIDEO else CameraMode.PHOTO
        if (otherMode.label in frame.mountedControls) {
            add(ScreenControl.Button(otherMode.label) { change(mode = otherMode) { selectMode(otherMode) } })
        }
        val switchLensLabel = cameraSwitchLensLabel(state.lens)
        if (state.canSwitchLens && switchLensLabel in frame.mountedControls) {
            add(ScreenControl.Button(switchLensLabel) { change(lens = state.lens.flipped(), set = ::switchLens) })
        }
        for (preset in state.zoomPresets) {
            if (!frame.zoomApplied || preset.label !in frame.mountedControls) continue
            if (preset.ratio == state.zoomRatio) {
                add(ScreenControl.SelectedOption(preset.label))
            } else {
                add(ScreenControl.Button(preset.label) {
                    change(zoom = preset) { applyZoomPreset(preset) == preset.ratio }
                })
            }
        }
        if (state.hasFlashUnit && state.lens == CameraLens.BACK && frame.flashApplied) {
            val activeFlash = cameraEffectiveFlash(state.mode, state.flashMode)
            val choices = cameraFlashChoices(state.mode)
            if (choices.all { cameraFlashChoiceLabel(state.mode, it) in frame.mountedControls }) {
                for (choice in choices) {
                    val label = cameraFlashChoiceLabel(state.mode, choice)
                    if (choice == activeFlash) {
                        add(ScreenControl.SelectedOption(label))
                    } else {
                        add(ScreenControl.Button(label) {
                            change(flash = choice) { setFlash(choice) }
                        })
                    }
                }
            }
        }
        val timerLabel = cameraTimerButtonLabel(state.timerOption)
        if (timerLabel in frame.mountedControls) {
            add(ScreenControl.Button(timerLabel) {
                val next = state.timerOption.next()
                change(timer = next) { cycleTimer() == next }
            })
        }
    }
    val layer = if (state.mode == CameraMode.PHOTO) "camera-photo" else "camera-video"
    return ScreenSurface("camera", layer, controls).takeIf { controls.isNotEmpty() }
}
