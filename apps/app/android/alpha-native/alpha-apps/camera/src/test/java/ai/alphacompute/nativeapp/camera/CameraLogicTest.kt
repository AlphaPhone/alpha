package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraLogicTest {
    @Test
    fun flashAndTimerCycleDeterministically() {
        val store = CameraStore()
        assertEquals(FlashMode.AUTO, store.uiState.value.flashMode)
        assertEquals(FlashMode.ON, store.cycleFlash())
        assertEquals(FlashMode.OFF, store.cycleFlash())
        assertEquals(FlashMode.AUTO, store.cycleFlash())

        assertEquals(TimerOption.OFF, store.uiState.value.timerOption)
        assertEquals(TimerOption.THREE, store.cycleTimer())
        assertEquals(TimerOption.TEN, store.cycleTimer())
        assertEquals(TimerOption.OFF, store.cycleTimer())
    }

    @Test
    fun zoomClampsToHardwareBoundsAndSelectsClosestPreset() {
        val store = CameraStore()
        store.updateHardwareCapabilities(
            hasBackCamera = true,
            hasFrontCamera = true,
            hasFlashUnit = true,
            minZoomRatio = 1.0f,
            maxZoomRatio = 5.0f,
            currentZoomRatio = 1.0f,
        )

        assertEquals(1.0f, store.applyZoomPreset(ZoomPreset.ULTRA_WIDE), 0.001f)
        assertEquals(2.0f, store.applyZoomPreset(ZoomPreset.TELE), 0.001f)
        assertEquals(5.0f, store.scaleZoomBy(10f), 0.001f)
        assertEquals(listOf(ZoomPreset.STANDARD, ZoomPreset.TELE), store.uiState.value.availableZoomPresets)
        assertEquals("2x", CameraFormatters.formatZoomLabel(2.0f))
        assertEquals("0.5x", CameraFormatters.formatZoomLabel(0.5f))
        assertEquals("1.6x", CameraFormatters.formatZoomLabel(1.58f))
    }

    @Test
    fun modeSwitchingAndLensFlipAreBlockedWhileRecording() {
        val store = CameraStore()
        store.updatePermissions(hasCamera = true, hasAudio = true)
        assertTrue(store.selectMode(CameraMode.VIDEO))
        store.markVideoRecordingStarted()
        store.updateRecordingElapsed(12L)

        assertFalse(store.selectMode(CameraMode.PHOTO))
        assertFalse(store.switchLens())
        assertEquals("00:12", CameraFormatters.formatRecordingDuration(store.uiState.value.recordingElapsedSec))

        store.markVideoRecordingStopped("content://media/external/video/media/42", nowMs = 999L)
        assertFalse(store.uiState.value.isRecordingVideo)
        assertEquals("content://media/external/video/media/42", store.uiState.value.lastCapturedMedia?.uriString)
        assertTrue(store.selectMode(CameraMode.PHOTO))
        assertTrue(store.switchLens())
        assertEquals(CameraLens.FRONT, store.uiState.value.lens)
    }

    @Test
    fun captureOutputMustBeUnambiguousAndWritable() {
        val target = "content://provider/output.jpg"
        assertEquals(null, CameraIntentParser.captureOutput(null, null) { error("No output requested") })
        assertEquals(target, CameraIntentParser.captureOutput(null, target) { it == target })
        assertEquals(target, CameraIntentParser.captureOutput(target, target) { it == target })
        assertTrue(runCatching { CameraIntentParser.captureOutput(target, null) { false } }.isFailure)
        assertTrue(runCatching { CameraIntentParser.captureOutput(target, "$target?other") { true } }.isFailure)
        for (invalid in listOf("file:///cache/a", "content:///path", "$target#part", "content://bad path")) {
            assertTrue(runCatching { CameraIntentParser.captureOutput(invalid, null) { true } }.isFailure)
        }
    }

    @Test
    fun intentParserHandlesAllCameraActions() {
        val img = CameraIntentParser.parse(
            action = CameraIntentParser.ACTION_IMAGE_CAPTURE,
            outputUriString = "content://provider/capture.jpg",
            requestedFrontCamera = true,
        )
        assertEquals(CameraLaunchMode.IMAGE_CAPTURE, img.launchMode)
        assertEquals(CameraMode.PHOTO, img.initialMode)
        assertEquals(CameraLens.FRONT, img.preferredLens)
        assertEquals("content://provider/capture.jpg", img.externalOutputUri)

        val vid = CameraIntentParser.parse(
            action = CameraIntentParser.ACTION_VIDEO_CAPTURE,
            cameraFacingExtra = 0,
        )
        assertEquals(CameraLaunchMode.VIDEO_CAPTURE, vid.launchMode)
        assertEquals(CameraMode.VIDEO, vid.initialMode)
        assertEquals(CameraLens.BACK, vid.preferredLens)

        val secure = CameraIntentParser.parse(action = CameraIntentParser.ACTION_STILL_IMAGE_CAMERA_SECURE)
        assertEquals(CameraLaunchMode.STILL_IMAGE_SECURE, secure.launchMode)
        assertTrue(secure.launchMode.isSecure)
    }

    @Test
    fun secureAndExternalLaunchCannotInheritMediaOrExecuteQueuedAgentCapture() {
        val prior = CameraUiState(
            lastCapturedMedia = LastCapturedMedia("content://prior", false),
            lastSavedPdfUri = "content://prior-report",
            scannedPages = listOf(ScannedDocPage("page", "/prior", DocumentFilterMode.ENHANCED)),
            secureSessionMediaUris = listOf("content://prior-secure"),
        )
        for (action in listOf(CameraIntentParser.ACTION_STILL_IMAGE_CAMERA_SECURE, CameraIntentParser.ACTION_IMAGE_CAPTURE)) {
            val store = CameraStore(prior)
            store.applyLaunchIntent(CameraIntentParser.parse(action))
            val current = store.uiState.value
            assertNull(current.lastCapturedMedia)
            assertNull(current.lastSavedPdfUri)
            assertTrue(current.scannedPages.isEmpty())
            assertTrue(current.secureSessionMediaUris.isEmpty())
            val request = VerifiedAgentOpen("alpha://camera/capture", "claim", 1, null, null)
            assertFalse(CameraAgentOpenHandler.apply(store, request) { error("Unexpected capture") })
        }
    }

    @Test
    fun secureCameraIsolatesSessionMediaAndMarksContextSensitive() {
        val store = CameraStore()
        store.applyLaunchIntent(CameraIntentParser.parse(CameraIntentParser.ACTION_STILL_IMAGE_CAMERA_SECURE))
        store.updatePermissions(hasCamera = true, hasAudio = true)

        store.updateLatestMedia(LastCapturedMedia("content://media/external/images/media/1", isVideo = false))
        assertNull(store.uiState.value.lastCapturedMedia)

        store.markPhotoCaptured("content://media/external/images/media/99")
        assertEquals("content://media/external/images/media/99", store.uiState.value.lastCapturedMedia?.uriString)

        val snapshot = CameraContextBuilder.fromState(store.uiState.value)
        assertTrue(snapshot.sensitive)
        assertEquals("camera", snapshot.view)

        val surface = store.cameraScreenSurface(
            state = store.uiState.value,
            onTriggerShutter = { true },
            onOpenGallery = { true },
            onSavePdf = { true },
            onExecuteDetectedCode = { true },
            onRequestPermission = { true },
        )
        assertNull(surface)
    }

    @Test
    fun agentOpenRoutesConfigureModeLensFlashTimerAndZoom() {
        val store = CameraStore()
        store.updateHardwareCapabilities(
            hasBackCamera = true,
            hasFrontCamera = true,
            hasFlashUnit = true,
            minZoomRatio = 0.5f,
            maxZoomRatio = 8.0f,
            currentZoomRatio = 1.0f,
        )
        var replySwitched = false
        var replyError: String? = "unset"
        val verified = VerifiedAgentOpen(
            uri = "alpha://camera/video?lens=front&flash=on&timer=3&zoom=2.0",
            claimId = "claim-1",
            ticket = 1,
            nonce = "n1",
            payload = null,
            replySink = { _, switched, _, errorCode ->
                replySwitched = switched
                replyError = errorCode
            },
        )

        assertTrue(CameraAgentOpenHandler.apply(store, verified))
        assertTrue(replySwitched)
        assertNull(replyError)
        assertEquals(CameraMode.VIDEO, store.uiState.value.mode)
        assertEquals(CameraLens.FRONT, store.uiState.value.lens)
        assertEquals(FlashMode.ON, store.uiState.value.flashMode)
        assertEquals(TimerOption.THREE, store.uiState.value.timerOption)
        assertEquals(2.0f, store.uiState.value.zoomRatio, 0.001f)

        var badError: String? = null
        val rejected = VerifiedAgentOpen(
            uri = "alpha://photos/all",
            claimId = "claim-2",
            ticket = 2,
            nonce = "n2",
            payload = null,
            replySink = { _, _, _, err -> badError = err },
        )
        assertFalse(CameraAgentOpenHandler.apply(store, rejected))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, badError)
    }

    @Test
    fun screenActionsDriveCaptureAndControls() = runTest {
        val store = CameraStore()
        store.updatePermissions(hasCamera = true, hasAudio = true)
        var shutterTriggered = false
        val actions = ScreenActions<String, CameraUiState> { state ->
            store.cameraScreenSurface(
                state = state,
                onTriggerShutter = {
                    shutterTriggered = true
                    true
                },
                onOpenGallery = { true },
                onSavePdf = { true },
                onExecuteDetectedCode = { true },
                onRequestPermission = { true },
            )
        }

        val offer = actions.offer("caller", store.uiState.value)
        assertNotNull(offer)
        val takePhoto = offer!!.targets.first { it.label == CAMERA_SHUTTER_PHOTO_LABEL }
        assertEquals(true, actions.perform("caller", store.uiState.value, takePhoto.id, ScreenInput.Press))
        assertTrue(shutterTriggered)

        val secondOffer = actions.offer("caller", store.uiState.value)!!
        val videoBtn = secondOffer.targets.first { it.label == CameraMode.VIDEO.label }
        assertEquals(true, actions.perform("caller", store.uiState.value, videoBtn.id, ScreenInput.Press))
        assertEquals(CameraMode.VIDEO, store.uiState.value.mode)
    }

    @Test
    fun displayNameAndDurationFormattingCoverEdgeCases() {
        assertEquals("01:01:05", CameraFormatters.formatRecordingDuration(3665L))
        assertEquals("00:00", CameraFormatters.formatRecordingDuration(-5L))
        assertTrue(CameraFormatters.createMediaDisplayName(isVideo = false, nowMs = 1_700_000_000_000L).startsWith("IMG_"))
        assertTrue(CameraFormatters.createMediaDisplayName(isVideo = false, nowMs = 1_700_000_000_000L).endsWith(".jpg"))
        assertTrue(CameraFormatters.createMediaDisplayName(isVideo = true, nowMs = 1_700_000_000_000L).startsWith("VID_"))
        assertTrue(CameraFormatters.createMediaDisplayName(isVideo = true, nowMs = 1_700_000_000_000L).endsWith(".mp4"))
    }

    @Test
    fun agentOpenCaptureRouteSwitchesToPhotoLensAndTriggersCaptureCallback() {
        val store = CameraStore()
        store.updateHardwareCapabilities(
            hasBackCamera = true,
            hasFrontCamera = true,
            hasFlashUnit = true,
            minZoomRatio = 1.0f,
            maxZoomRatio = 4.0f,
            currentZoomRatio = 1.0f,
        )
        store.selectMode(CameraMode.VIDEO)
        var capturedRef: VerifiedAgentOpen? = null
        val verified = VerifiedAgentOpen(
            uri = "alpha://camera/capture?lens=front",
            claimId = "cam-cap-1",
            ticket = 1,
            nonce = "n-cam-1",
            payload = null,
        )

        assertTrue(
            CameraAgentOpenHandler.apply(
                store = store,
                verified = verified,
                onTriggerPhotoCapture = { capturedRef = it },
            ),
        )
        assertEquals(CameraMode.PHOTO, store.uiState.value.mode)
        assertEquals(CameraLens.FRONT, store.uiState.value.lens)
        assertEquals(verified, capturedRef)
    }

    @Test
    fun agentOpenCaptureRefusesWhenRequestedLensUnavailableOrModeLocked() {
        val noFrontStore = CameraStore()
        noFrontStore.updateHardwareCapabilities(
            hasBackCamera = true,
            hasFrontCamera = false,
            hasFlashUnit = true,
            minZoomRatio = 1.0f,
            maxZoomRatio = 4.0f,
            currentZoomRatio = 1.0f,
        )
        var captured = false
        var replyError: String? = null
        val frontCapture = VerifiedAgentOpen(
            uri = "alpha://camera/capture?lens=front",
            claimId = "cam-cap-2",
            ticket = 2,
            nonce = "n-cam-2",
            payload = null,
            replySink = { _, _, _, err -> replyError = err },
        )
        assertFalse(
            CameraAgentOpenHandler.apply(
                store = noFrontStore,
                verified = frontCapture,
                onTriggerPhotoCapture = { captured = true },
            ),
        )
        assertFalse(captured)
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, replyError)

        val lockedVideoStore = CameraStore()
        lockedVideoStore.applyLaunchIntent(CameraIntentParser.parse(CameraIntentParser.ACTION_VIDEO_CAPTURE))
        var lockedError: String? = null
        val captureWhileVideoLocked = VerifiedAgentOpen(
            uri = "alpha://camera/capture",
            claimId = "cam-cap-3",
            ticket = 3,
            nonce = "n-cam-3",
            payload = null,
            replySink = { _, _, _, err -> lockedError = err },
        )
        assertFalse(
            CameraAgentOpenHandler.apply(
                store = lockedVideoStore,
                verified = captureWhileVideoLocked,
                onTriggerPhotoCapture = { captured = true },
            ),
        )
        assertFalse(captured)
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, lockedError)
    }
}
