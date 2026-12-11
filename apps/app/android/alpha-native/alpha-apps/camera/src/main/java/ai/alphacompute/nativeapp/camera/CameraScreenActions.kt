package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val CAMERA_SHUTTER_PHOTO_LABEL = "Take photo"
internal const val CAMERA_SHUTTER_SCAN_LABEL = "Scan page"
internal const val CAMERA_START_VIDEO_LABEL = "Start recording"
internal const val CAMERA_STOP_VIDEO_LABEL = "Stop recording"
internal const val CAMERA_CANCEL_TIMER_LABEL = "Cancel timer"
internal const val CAMERA_SWITCH_LENS_LABEL = "Switch camera"
internal const val CAMERA_OPEN_GALLERY_LABEL = "Open gallery"
internal const val CAMERA_GRANT_ACCESS_LABEL = "Grant camera access"
internal const val CAMERA_SAVE_PDF_LABEL = "Save PDF"
internal const val CAMERA_CLEAR_PAGES_LABEL = "Clear scanned pages"
internal const val CAMERA_DISMISS_CODE_LABEL = "Dismiss detected code"

internal fun cameraFlashButtonLabel(mode: FlashMode): String = "Flash: ${mode.label}"

internal fun cameraTimerButtonLabel(option: TimerOption): String = "Timer: ${option.label}"

internal fun cameraFilterButtonLabel(filter: DocumentFilterMode): String = "Filter: ${filter.label}"

internal fun CameraStore.cameraScreenSurface(
    state: CameraUiState,
    onTriggerShutter: () -> Boolean,
    onOpenGallery: () -> Boolean,
    onSavePdf: () -> Boolean,
    onExecuteDetectedCode: (DetectedCode) -> Boolean,
    onRequestPermission: () -> Boolean,
    onClearScans: () -> Unit = { clearScannedPages() },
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
        state.mode == CameraMode.SCAN -> "camera-scan"
        state.mode == CameraMode.VIDEO -> "camera-video"
        else -> "camera-photo"
    }
    val controls = buildList {
        val shutterLabel = when {
            state.countdownRemainingSec != null -> CAMERA_CANCEL_TIMER_LABEL
            state.mode == CameraMode.SCAN -> CAMERA_SHUTTER_SCAN_LABEL
            state.mode == CameraMode.VIDEO && state.isRecordingVideo -> CAMERA_STOP_VIDEO_LABEL
            state.mode == CameraMode.VIDEO -> CAMERA_START_VIDEO_LABEL
            else -> CAMERA_SHUTTER_PHOTO_LABEL
        }
        add(ScreenControl.Button(shutterLabel) { onTriggerShutter() })

        if (state.mode == CameraMode.SCAN) {
            add(ScreenControl.Button(cameraFilterButtonLabel(state.documentFilter)) {
                val prev = uiState.value.documentFilter
                cycleDocumentFilter() != prev
            })
            if (state.canExportPdf) {
                add(ScreenControl.Button(CAMERA_SAVE_PDF_LABEL) { onSavePdf() })
                add(ScreenControl.Button(CAMERA_CLEAR_PAGES_LABEL) {
                    onClearScans()
                    uiState.value.scannedPages.isEmpty()
                })
            }
        }

        state.detectedCode?.let { detected ->
            if (!detected.requiresOwner) {
                add(ScreenControl.Button(detected.primaryActionLabel) { onExecuteDetectedCode(detected) })
            }
            add(ScreenControl.Button(CAMERA_DISMISS_CODE_LABEL) {
                dismissDetectedCode()
                uiState.value.detectedCode == null
            })
        }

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
            if (state.mode != CameraMode.SCAN) {
                add(ScreenControl.Button(cameraTimerButtonLabel(state.timerOption)) {
                    val previous = uiState.value.timerOption
                    cycleTimer() != previous
                })
            }
        }
        for (preset in state.availableZoomPresets) {
            add(ScreenControl.Button(preset.label) {
                applyZoomPreset(preset)
                true
            })
        }
        if (!state.isRecordingVideo && !state.launchMode.isExternalCapture && state.mode != CameraMode.SCAN) {
            add(ScreenControl.Button(CAMERA_OPEN_GALLERY_LABEL) { onOpenGallery() })
        }
    }
    return ScreenSurface(view = "camera", layer = layer, controls = controls.take(16))
}
