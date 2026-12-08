package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val CAMERA_SHUTTER_PHOTO_LABEL = "Take photo"
internal const val CAMERA_START_VIDEO_LABEL = "Start recording"
internal const val CAMERA_STOP_VIDEO_LABEL = "Stop recording"
internal const val CAMERA_CANCEL_TIMER_LABEL = "Cancel timer"
internal const val CAMERA_SWITCH_LENS_LABEL = "Switch camera"
internal const val CAMERA_OPEN_GALLERY_LABEL = "Open gallery"
internal const val CAMERA_GRANT_ACCESS_LABEL = "Grant camera access"

internal fun cameraFlashButtonLabel(mode: FlashMode): String = "Flash: ${mode.label}"

internal fun cameraTimerButtonLabel(option: TimerOption): String = "Timer: ${option.label}"

internal fun CameraStore.cameraScreenSurface(
    state: CameraUiState,
    onTriggerShutter: () -> Boolean,
    onOpenGallery: () -> Boolean,
    onRequestPermission: () -> Boolean,
): ScreenSurface? {
    if (state.launchMode.isSecure) return null
    if (!state.hasCameraPermission) {
        return ScreenSurface(
            view = "camera",
            layer = "camera-permission",
            controls = listOf(
                ScreenControl.Button(CAMERA_GRANT_ACCESS_LABEL) {
                    onRequestPermission()
                },
            ),
        )
    }
    val layer = when {
        state.isRecordingVideo -> "camera-recording"
        state.mode == CameraMode.VIDEO -> "camera-video"
        else -> "camera-photo"
    }
    val controls = buildList {
        val shutterLabel = when {
            state.countdownRemainingSec != null -> CAMERA_CANCEL_TIMER_LABEL
            state.mode == CameraMode.VIDEO && state.isRecordingVideo -> CAMERA_STOP_VIDEO_LABEL
            state.mode == CameraMode.VIDEO -> CAMERA_START_VIDEO_LABEL
            else -> CAMERA_SHUTTER_PHOTO_LABEL
        }
        add(ScreenControl.Button(shutterLabel) { onTriggerShutter() })

        if (!state.isModeLocked) {
            for (mode in CameraMode.entries) {
                add(ScreenControl.Button(mode.label) {
                    selectMode(mode)
                    uiState.value.mode == mode
                })
            }
        }
        if (state.canSwitchLens) {
            add(ScreenControl.Button(CAMERA_SWITCH_LENS_LABEL) {
                val previous = uiState.value.lens
                switchLens() && uiState.value.lens != previous
            })
        }
        if (!state.isRecordingVideo) {
            add(ScreenControl.Button(cameraFlashButtonLabel(state.flashMode)) {
                val previous = uiState.value.flashMode
                cycleFlash() != previous
            })
            add(ScreenControl.Button(cameraTimerButtonLabel(state.timerOption)) {
                val previous = uiState.value.timerOption
                cycleTimer() != previous
            })
        }
        for (preset in state.availableZoomPresets) {
            add(ScreenControl.Button(preset.label) {
                applyZoomPreset(preset)
                true
            })
        }
        if (!state.isRecordingVideo && !state.launchMode.isExternalCapture) {
            add(ScreenControl.Button(CAMERA_OPEN_GALLERY_LABEL) { onOpenGallery() })
        }
    }
    return ScreenSurface(view = "camera", layer = layer, controls = controls)
}
