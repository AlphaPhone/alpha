package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import androidx.camera.video.VideoRecordEvent.Finalize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CameraLogicTest {
    // spec/app/camera/index.md, "Story: Open the camera"
    @Test
    fun cameraAndVideoConsentAreSeparateAcrossVisits() {
        val store = CameraStore()
        assertEquals(CameraAccess.ASK_CAMERA, store.uiState.value.access)
        store.updatePermissions(hasCamera = false, hasAudio = false, askedCamera = true)
        assertEquals(CameraAccess.CAMERA_SETTINGS, store.uiState.value.access)
        store.updatePermissions(hasCamera = true, hasAudio = false, askedCamera = true)
        assertNull(store.uiState.value.access)
        assertTrue(store.selectMode(CameraMode.VIDEO))
        assertEquals(CameraAccess.ASK_MICROPHONE, store.uiState.value.access)
        store.updatePermissions(hasCamera = true, hasAudio = false, askedCamera = true, askedMicrophone = true)
        assertEquals(CameraAccess.MICROPHONE_SETTINGS, store.uiState.value.access)
        store.setRecordingStage(RecordingStage.RUNNING)
        assertNull(store.uiState.value.access)
        store.markVideoRecordingStopped(null)
        store.updatePermissions(hasCamera = true, hasAudio = true, askedCamera = true, askedMicrophone = true)
        assertNull(store.uiState.value.access)
        val secure = CameraStore()
        secure.applyLaunchIntent(CameraIntentParser.parse(CameraIntentParser.ACTION_STILL_IMAGE_CAMERA_SECURE))
        assertNull(secure.uiState.value.access)
    }

    // spec/app/camera/index.md, "Volume keys fire the available shutter while Camera is ready for the owner"
    @Test
    fun volumeRespectsReviewVisibilityAndMicrophoneEvenForCallerOutput() {
        val ready = CameraUiState(hasCameraPermission = true, isCameraReady = true)
        assertTrue(ready.volumeShutter(true, false))
        assertFalse(ready.volumeShutter(false, false))
        assertFalse(ready.volumeShutter(true, true))
        assertFalse(ready.copy(hasCameraPermission = false).volumeShutter(true, false))
        assertFalse(ready.copy(isCameraReady = false).volumeShutter(true, false))
        assertFalse(ready.copy(isCapturingPhoto = true).volumeShutter(true, false))
        assertFalse(ready.copy(countdownRemainingSec = 2).volumeShutter(true, false))
        val video = ready.copy(
            mode = CameraMode.VIDEO, launchMode = CameraLaunchMode.VIDEO_CAPTURE, externalOutputUri = "content://caller/video",
        )
        assertFalse(video.volumeShutter(true, false))
        assertFalse(video.copy(askedMicrophone = true).volumeShutter(true, false))
        assertTrue(video.copy(hasAudioPermission = true).volumeShutter(true, false))
        for (stage in RecordingStage.entries) {
            assertEquals(stage == RecordingStage.RUNNING, video.copy(recordingStage = stage).volumeShutter(true, false))
        }
    }

    @Test
    fun volumeRepeatsAndReleaseFollowOnlyTheOriginalPress() {
        val keys = CameraVolumeKeys()
        assertFalse(keys.down(24, 3L, 0) { false })
        assertFalse(keys.down(24, 3L, 1) { error("Volume became a shutter") })
        assertFalse(keys.up(24, 3L))
        assertTrue(keys.down(24, 5L, 0) { true })
        assertTrue(keys.down(24, 5L, 1) { error("Repeated shutter") })
        assertFalse(keys.up(25, 5L))
        assertFalse(keys.up(24, 3L))
        assertTrue(keys.up(24, 5L))
        assertFalse(keys.up(24, 5L))
        assertTrue(keys.down(24, 7L, 0) { true })
    }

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

    private class Video(
        scope: CoroutineScope,
        val store: CameraStore = CameraStore(
            CameraUiState(mode = CameraMode.VIDEO, isCameraReady = true, hasCameraPermission = true),
        ),
    ) {
        var stops = 0
        var releases = 0
        var saved = 0
        val state get() = store.uiState.value
        val session = CameraRecording(
            scope, store::setRecordingStage, { stops++ }, { releases++ }, store::markVideoRecordingFailed,
        )

        fun finish(
            result: Int = Finalize.ERROR_NONE,
            bytes: Long = 100L,
            hasOutput: Boolean = true,
            durationNanos: Long = 1_000_000_000L,
            verify: suspend () -> Boolean = { error("Unexpected verification") },
        ) {
            session.finish(result, bytes, durationNanos, hasOutput, verify) {
                saved++
                store.markVideoRecordingStopped("content://media/video/7")
            }
        }
    }

    // spec/app/camera/recording.md, "Back stops a recording while it opens or runs"
    @Test
    fun backOrPauseDuringOpenStopsOnceAndKeepsCameraBusyUntilFinalized() = runTest {
        val video = Video(this)
        assertTrue(video.state.canStopVideo)
        assertFalse(video.store.selectMode(CameraMode.PHOTO))
        assertFalse(video.store.switchLens())
        repeat(2) { video.session.stop() }
        assertEquals(RecordingStage.STOP_WHEN_OPENED, video.state.recordingStage)
        assertFalse(video.state.canStopVideo)
        assertEquals(0, video.stops)
        repeat(2) { video.session.started() }
        video.session.stop()
        assertEquals(1, video.stops)
        assertEquals(RecordingStage.STOPPING, video.state.recordingStage)
        repeat(2) { video.finish() }
        assertEquals(1, video.releases)
        assertEquals(1, video.saved)
        assertFalse(video.state.isRecordingVideo)
        assertEquals("content://media/video/7", video.state.lastCapturedMedia?.uriString)
    }

    // spec/app/camera/recording.md, "A stop the phone does not finish in time breaks the recording"
    @Test
    fun stopTimeoutRebindsAndLateEventsCannotFinishTheNextRecording() = runTest {
        for (opened in listOf(false, true)) {
            val old = Video(this)
            if (opened) old.session.started()
            old.session.stop()
            advanceTimeBy(9_999)
            runCurrent()
            assertTrue(old.state.isRecordingVideo)
            advanceTimeBy(1)
            runCurrent()
            assertFalse(old.state.isRecordingVideo)
            assertFalse(old.state.isCameraReady)
            assertEquals(1L, old.state.captureBinding)
            old.store.updateHardwareCapabilities(true, true, true, 1f, 4f, 1f)
            val next = Video(this, old.store)
            next.session.started()
            old.session.started()
            old.finish()
            old.session.fail("late")
            assertEquals(1, old.releases)
            assertEquals(0, old.saved)
            assertEquals(RecordingStage.RUNNING, next.state.recordingStage)
            next.session.retire()
            next.finish()
            assertEquals(1, next.releases)
            assertEquals(0, next.saved)
        }
    }

    // spec/app/camera/recording.md, "The timer runs forward from the recording's start, and five minutes stops it"
    @Test
    fun timerNeverRewindsAndFiveMinutesStopsEvenWhenStatusStalls() = runTest {
        val video = Video(this)
        video.session.started()
        video.session.status(80, 700, video.store::updateRecordingProgress)
        video.session.status(30, 740, video.store::updateRecordingProgress)
        assertEquals(80L, video.state.recordingTenths)
        advanceTimeBy(300_000)
        runCurrent()
        assertEquals(1, video.stops)
        video.finish { true }
        assertEquals(RecordingStage.CHECKING, video.state.recordingStage)
        assertEquals(0, video.saved)
        runCurrent()
        assertEquals(1, video.saved)
    }

    // spec/app/camera/recording.md, "A recording the limit cut is saved only once the phone confirmed what it kept"
    @Test
    fun cappedOrInterruptedVideoNeedsAConfirmedClip() = runTest {
        val outcomes = listOf(
            Finalize.ERROR_FILE_SIZE_LIMIT_REACHED, Finalize.ERROR_DURATION_LIMIT_REACHED, Finalize.ERROR_SOURCE_INACTIVE,
        )
        for (error in outcomes) {
            for (playable in listOf(false, true)) {
                val video = Video(this)
                video.session.started()
                if (error == Finalize.ERROR_FILE_SIZE_LIMIT_REACHED) {
                    repeat(2) { video.session.status(50, 104_857_600L, video.store::updateRecordingProgress) }
                    assertEquals(1, video.stops)
                }
                video.finish(error, 104_857_600L) { playable }
                assertEquals(RecordingStage.CHECKING, video.state.recordingStage)
                video.finish()
                assertEquals(0, video.saved)
                runCurrent()
                assertEquals(playable, video.state.lastCapturedMedia != null)
                assertEquals(1, video.releases)
            }
        }
        for (complete in listOf<Video.() -> Unit>(
            { finish(bytes = 104_857_600L) { false } },
            { finish(durationNanos = 300_000_000_000L) { false } },
            { finish(Finalize.ERROR_SOURCE_INACTIVE) { false } },
            {
                session.stopAndVerify()
                finish { false }
            },
            {
                session.status(50, 104_857_600L, store::updateRecordingProgress)
                finish { false }
            },
        )) {
            val stopped = Video(this)
            stopped.session.started()
            stopped.session.stop()
            stopped.complete()
            assertEquals(1, stopped.stops)
            assertEquals(RecordingStage.CHECKING, stopped.state.recordingStage)
            runCurrent()
            assertEquals(0, stopped.saved)
            assertNotNull(stopped.state.errorMessage)
        }
        val held = CompletableDeferred<Boolean>()
        val video = Video(this)
        video.session.started()
        video.finish(Finalize.ERROR_FILE_SIZE_LIMIT_REACHED) { held.await() }
        advanceTimeBy(10_000)
        runCurrent()
        held.complete(true)
        runCurrent()
        assertEquals(1, video.releases)
        assertEquals(0, video.saved)
        assertNotNull(video.state.errorMessage)
    }

    // spec/app/camera/recording.md, "A recording is settled exactly once"
    @Test
    fun emptyOversizeOrFailedRecordingCannotBeClaimedAsSaved() = runTest {
        val broken = listOf<Video.() -> Unit>(
            { finish(bytes = 0) },
            { finish(bytes = 104_857_601) },
            { finish(hasOutput = false) },
            { finish(Finalize.ERROR_NO_VALID_DATA) },
            { finish(Finalize.ERROR_ENCODING_FAILED) },
        )
        for (invalid in broken) {
            val video = Video(this)
            video.session.started()
            video.invalid()
            video.finish()
            assertEquals(1, video.releases)
            assertEquals(0, video.saved)
            assertNotNull(video.state.errorMessage)
        }
    }

    // spec/app/camera/recording.md, "Within a minute of a limit, the timer also shows the time left"
    @Test
    fun timerRollsAtSixtyAndUsesTheEarlierLimitAfterTwoSeconds() {
        val store = CameraStore()
        store.setRecordingStage(RecordingStage.RUNNING)
        store.updateRecordingProgress(599, 10)
        assertEquals("00:59.9", store.uiState.value.recordingLabel)
        store.updateRecordingProgress(600, 11)
        assertEquals("01:00.0", store.uiState.value.recordingLabel)
        store.updateRecordingProgress(2399, 12)
        assertNull(store.uiState.value.recordingTimeLeft)
        store.updateRecordingProgress(2400, 13)
        assertEquals("01:00 left", store.uiState.value.recordingTimeLeft)
        store.setRecordingStage(RecordingStage.OPENING)
        store.setRecordingStage(RecordingStage.RUNNING)
        store.updateRecordingProgress(19, VIDEO_BYTES / 2 - 1)
        assertNull(store.uiState.value.recordingTimeLeft)
        store.updateRecordingProgress(20, VIDEO_BYTES / 2 - 1)
        assertEquals("00:03 left", store.uiState.value.recordingTimeLeft)
        store.updateRecordingProgress(21, VIDEO_BYTES - 1)
        assertEquals("00:01 left", store.uiState.value.recordingTimeLeft)
        store.setRecordingStage(RecordingStage.STOPPING)
        assertNull(store.uiState.value.recordingTimeLeft)
    }

    // spec/app/camera/index.md, "The last capture opens in Photos"
    @Test
    fun galleryFollowsOnlyTheCaptureShownAndDescribesVideoSeparately() {
        val store = CameraStore()
        assertTrue(store.uiState.value.canOpenGallery(null))
        store.markPhotoCaptured("content://media/photo/4")
        val photo = requireNotNull(store.uiState.value.lastCapturedMedia)
        assertEquals("Open last photo", photo.description)
        assertFalse(store.uiState.value.canOpenGallery(null))
        assertTrue(store.uiState.value.canOpenGallery(photo))
        store.setRecordingStage(RecordingStage.OPENING)
        assertFalse(store.uiState.value.canOpenGallery(photo))
        store.markVideoRecordingStopped("content://media/video/5")
        val video = requireNotNull(store.uiState.value.lastCapturedMedia)
        assertEquals("Open last video", video.description)
        assertFalse(store.uiState.value.canOpenGallery(photo))
        assertTrue(store.uiState.value.canOpenGallery(video))
        store.updateLatestMedia(null)
        store.updateLatestMedia(video.copy())
        assertFalse(store.uiState.value.canOpenGallery(video))
    }

    @Test
    fun modeSwitchingAndLensFlipAreBlockedWhileRecording() {
        val store = CameraStore()
        store.updatePermissions(hasCamera = true, hasAudio = true)
        assertTrue(store.selectMode(CameraMode.VIDEO))
        store.setRecordingStage(RecordingStage.RUNNING)
        store.updateRecordingProgress(120L, 2400L)

        assertFalse(store.selectMode(CameraMode.PHOTO))
        assertFalse(store.switchLens())
        assertEquals("00:12.0", store.uiState.value.recordingLabel)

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

        store.updateHardwareCapabilities(true, true, true, 1f, 2f, 1f)
        val frames = CameraPreviewFrames()
        frames.rendered(CameraPreviewVisit(), store.uiState.value, Any(), true, setOf("Video"), true)
        assertNull(frames.current(store.uiState.value))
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

    // spec/app/camera/index.md, "Alpha confirms a Camera setting on the viewfinder that accepted its press"
    @Test
    fun screenActionsAwaitTheLivePreviewAndLeaveCaptureWithTheOwner() = runTest {
        val store = CameraStore()
        val frames = CameraPreviewFrames()
        val visit = CameraPreviewVisit()
        val caller = Any()
        val actions = ScreenActions<Any, CameraScreenFrame> { store.cameraScreenSurface(it, frames) }
        val denied = store.uiState.value
        val heading = setOf(CAMERA_PERMISSION_HEADING)
        assertNull(frames.permissionNotice(null, denied, heading))
        assertNull(frames.permissionNotice(visit, denied, emptySet()))
        for (mode in CameraLaunchMode.entries.filterNot { it == CameraLaunchMode.STANDARD }) {
            assertNull(frames.permissionNotice(visit, denied.copy(launchMode = mode), heading))
        }
        assertNull(frames.permissionNotice(visit, denied.copy(mode = CameraMode.SCAN), heading))
        val mounted = requireNotNull(frames.permissionNotice(visit, denied, heading))
        val notice = requireNotNull(actions.offer(caller, mounted))
        val title = notice.targets.single()
        assertEquals("camera-permission", notice.layer)
        assertEquals("heading", title.role)
        assertEquals(false, actions.perform(caller, mounted, title.id, ScreenInput.Press))
        assertEquals(false, actions.perform(caller, mounted, title.id, ScreenInput.Fill("Photo")))
        assertFalse(store.uiState.value.hasCameraPermission)
        store.updatePermissions(hasCamera = true, hasAudio = false)
        assertNull(actions.offer(caller, frames.permissionNotice(visit, store.uiState.value, heading)))
        assertNull(actions.offer(caller, mounted))
        store.updateHardwareCapabilities(true, true, true, 1f, 2f, 1f)
        fun render(preview: Any?, vararg labels: String, applied: Boolean = true) {
            frames.rendered(visit, store.uiState.value, preview, applied, labels.toSet(), applied)
        }
        fun offer() = actions.offer(caller, frames.current(store.uiState.value))
        fun press(label: String) = async(start = CoroutineStart.UNDISPATCHED) {
            val id = requireNotNull(offer()).targets.single { it.label == label }.id
            actions.perform(caller, frames.current(store.uiState.value), id, ScreenInput.Press)
        }

        val photo = Any()
        val video = Any()
        render(null, "Video")
        assertNull(offer())
        render(photo, "Video", "Take photo")
        val stale = requireNotNull(offer()).targets.single().id
        render(photo, "Video", "Switch to front camera")
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), stale, ScreenInput.Press))
        render(photo, "Flash off", "Flash auto", "Flash on", "Switch to front camera", "1x")
        val photoFlashOffer = requireNotNull(offer())
        assertEquals("selected", photoFlashOffer.targets.single { it.label == "1x" }.role)
        assertEquals("selected", photoFlashOffer.targets.single { it.label == "Flash auto" }.role)
        assertEquals("button", photoFlashOffer.targets.single { it.label == "Flash on" }.role)
        assertEquals("button", photoFlashOffer.targets.single { it.label == "Flash off" }.role)
        assertEquals(
            false,
            actions.perform(
                caller,
                frames.current(store.uiState.value),
                photoFlashOffer.targets.single { it.label == "Flash auto" }.id,
                ScreenInput.Press,
            ),
        )
        val photoFlashOn = press("Flash on")
        assertEquals(FlashMode.ON, store.uiState.value.flashMode)
        render(photo, "Flash off", "Flash auto", "Flash on", applied = false)
        assertFalse(photoFlashOn.isCompleted)
        render(photo, "Flash off", "Flash auto", "Flash on")
        assertEquals(true, photoFlashOn.await())
        assertEquals("selected", requireNotNull(offer()).targets.single { it.label == "Flash on" }.role)
        val photoFlashOff = press("Flash off")
        assertEquals(FlashMode.OFF, store.uiState.value.flashMode)
        render(photo, "Flash off", "Flash auto", "Flash on")
        assertEquals(true, photoFlashOff.await())
        assertEquals("selected", requireNotNull(offer()).targets.single { it.label == "Flash off" }.role)
        render(photo, "Timer: Off", "Take photo")
        val timer = press("Timer: Off")
        assertEquals(TimerOption.THREE, store.uiState.value.timerOption)
        render(photo, "Timer: Off")
        yield()
        assertNull(offer())
        assertFalse(timer.isCompleted)
        render(photo, "Timer: 3s", "Video")
        assertEquals(true, timer.await())
        assertFalse(store.uiState.value.isCapturingPhoto)
        assertNull(store.uiState.value.countdownRemainingSec)
        val switch = press("Video")
        assertEquals(CameraMode.VIDEO, store.uiState.value.mode)
        render(null, "Photo")
        assertFalse(switch.isCompleted)
        render(video, "Photo", "Light off", "Light on", "Start recording", "Timer: 3s")
        assertEquals(true, switch.await())
        assertEquals("selected", requireNotNull(offer()).targets.single { it.label == "Light off" }.role)
        assertEquals("button", requireNotNull(offer()).targets.single { it.label == "Light on" }.role)
        val longer = press("Timer: 3s")
        render(video, "Timer: 10s", "Start recording")
        assertEquals(true, longer.await())
        assertEquals(1, requireNotNull(offer()).targets.size)
        val off = press("Timer: 10s")
        render(video, "Timer: Off", "Light off", "Light on")
        assertEquals(true, off.await())
        assertEquals(TimerOption.OFF, store.uiState.value.timerOption)
        assertFalse(store.uiState.value.isRecordingVideo)
        assertNull(store.uiState.value.countdownRemainingSec)
        val interruptedTimer = press("Timer: Off")
        store.setTimer(TimerOption.TEN)
        store.setTimer(TimerOption.THREE)
        render(video, "Timer: 3s", "Light off", "Light on")
        assertNull(interruptedTimer.await())
        val light = press("Light on")
        assertEquals(FlashMode.ON, store.uiState.value.flashMode)
        render(video, "Light off", "Light on", applied = false)
        assertNull(offer())
        assertFalse(light.isCompleted)
        render(video, "Light off", "Light on", "2x")
        assertEquals(true, light.await())
        assertEquals(listOf("Light on"), requireNotNull(offer()).targets.filter { it.role == "selected" }.map { it.label })
        val zoom = press("2x")
        assertEquals(2f, store.uiState.value.zoomRatio, 0f)
        render(video, "2x", applied = false)
        assertNull(offer())
        assertFalse(zoom.isCompleted)
        render(video, "2x", "Switch to front camera")
        assertEquals(true, zoom.await())
        assertEquals("selected", requireNotNull(offer()).targets.single { it.label == "2x" }.role)
        assertEquals(false, press("2x").await())
        render(video, "1x", "Light off", "Light on")
        val interruptedZoom = press("1x")
        render(video, "1x", applied = false)
        store.setZoomRatio(1.1f)
        render(video, "1x", "2x")
        assertEquals(
            mapOf("1x" to "button", "2x" to "button"),
            requireNotNull(offer()).targets.associate { it.label to it.role },
        )
        store.setZoomRatio(1f)
        render(video, "1x", "Light off", "Light on")
        assertNull(interruptedZoom.await())
        val interruptedLight = press("Light off")
        render(video, "Light off", "Light on", applied = false)
        store.cycleFlash()
        store.cycleFlash()
        render(video, "Light off", "Light on", "Switch to front camera")
        assertNull(interruptedLight.await())
        val flip = press("Switch to front camera")
        assertEquals(CameraLens.FRONT, store.uiState.value.lens)
        val frontPreview = Any()
        render(frontPreview, "Photo", "Switch to back camera", "Light off", "Light on")
        assertEquals(true, flip.await())
        val frontTargets = requireNotNull(offer()).targets.map { it.label }
        assertTrue("Switch to back camera" in frontTargets)
        assertFalse("Switch to front camera" in frontTargets)
        assertFalse("Light off" in frontTargets)
        assertFalse("Light on" in frontTargets)
        val interruptedFlip = press("Switch to back camera")
        assertEquals(CameraLens.BACK, store.uiState.value.lens)
        frames.rendered(CameraPreviewVisit(), store.uiState.value, Any(), true, setOf("Photo"), true)
        assertNull(interruptedFlip.await())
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

    // spec/app/camera/index.md, "An agent may name a lens, but approval still belongs to the owner looking through it"
    @Test
    fun coldExplicitLensCannotFollowHardwareFallbackInEitherDirection() {
        for (wanted in CameraLens.entries) {
            val store = CameraStore()
            store.updatePermissions(hasCamera = true, hasAudio = false)
            val lens = wanted.wireId
            val verified = VerifiedAgentOpen(
                "alpha://camera/capture?lens=$lens", "claim", 1, "nonce", """{"lens":"$lens"}""",
            ) { _, _, _, _ -> }
            lateinit var request: AgentPhotoRequest
            assertTrue(CameraAgentOpenHandler.apply(store, verified) { request = it })
            val cold = store.uiState.value
            assertFalse(request.canConfirm(cold, wanted, cold))
            store.updateHardwareCapabilities(wanted != CameraLens.BACK, wanted != CameraLens.FRONT, false, 1f, 2f, 1f)
            val bound = store.uiState.value
            assertEquals(wanted.flipped(), bound.lens)
            assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, request.refusal(bound))
            assertFalse(request.canConfirm(bound, bound.lens, bound))
            assertFalse(bound.isCapturingPhoto)
        }
    }

    // spec/app/camera/index.md, "The owner is shown the request only over a live viewfinder, and approves or declines it"
    @Test
    fun reviewRequiresCurrentLiveFrameAndAFreeUnprotectedShutter() {
        val verified = VerifiedAgentOpen("alpha://camera/capture", "claim", 1, null, null)
        val anyLens = AgentPhotoRequest(verified, null)
        val front = AgentPhotoRequest(verified, CameraLens.FRONT)
        val store = CameraStore(CameraUiState(hasCameraPermission = true, isCameraReady = true))
        val back = store.uiState.value
        assertTrue(anyLens.canConfirm(back, CameraLens.BACK, back))
        assertFalse(front.canConfirm(back, CameraLens.BACK, back))
        assertTrue(store.switchLens())
        val shown = store.uiState.value
        assertTrue(front.canConfirm(shown, CameraLens.FRONT, shown))
        assertFalse(front.canConfirm(shown, null, shown))
        assertFalse(front.canConfirm(shown, CameraLens.BACK, shown))
        assertFalse(anyLens.canConfirm(shown, CameraLens.FRONT, back))
        val sensitive = shown.copy(detectedCode = QrPayloadParser.parse("private text"))
        assertEquals("Protected", front.refusal(sensitive))
        for (blocked in listOf(
            sensitive, shown.copy(hasCameraPermission = false), shown.copy(countdownRemainingSec = 2),
            shown.copy(isCapturingPhoto = true), shown.copy(recordingStage = RecordingStage.RUNNING), shown.copy(isSavingPdf = true),
            shown.copy(launchMode = CameraLaunchMode.STILL_IMAGE_SECURE), shown.copy(mode = CameraMode.VIDEO),
            shown.copy(externalOutputUri = "content://test/destination"), shown.copy(errorMessage = "Camera off"),
        )) assertFalse(front.canConfirm(blocked, CameraLens.FRONT, shown))
        assertTrue(store.switchLens())
        assertTrue(store.switchLens())
        assertFalse(front.canConfirm(store.uiState.value, CameraLens.FRONT, shown))
        store.markPhotoCaptureStarted()
        store.retirePhotoCapture()
        assertFalse(store.uiState.value.isCapturingPhoto)
        assertNull(store.uiState.value.lastCapturedMedia)
    }

    // spec/app/camera/agent.md, "Story: Take a photo for Alpha"
    @Test
    fun missingCallbackRetiresOneShutterAndLateRepliesCannotChangeTheNextCapture() {
        val verified = VerifiedAgentOpen("alpha://camera/capture", "claim", 1, "nonce", null)
        val request = AgentPhotoRequest(verified, null)
        val shown = CameraUiState(hasCameraPermission = true, isCameraReady = true, zoomRatio = 2f)
        val store = CameraStore(shown)
        store.markPhotoCaptureStarted()
        var detached = 0
        request.interruptShutter(store) {
            assertTrue(store.uiState.value.isCapturingPhoto)
            assertFalse(request.claimImageResult())
            detached++
        }
        val waiting = store.uiState.value
        assertEquals(1, detached)
        assertFalse(waiting.isCapturingPhoto)
        assertFalse(waiting.isCameraReady)
        assertEquals(1L, waiting.captureBinding)
        assertEquals(2f, waiting.zoomRatio, 0f)
        assertNull(waiting.lastCapturedMedia)
        store.updateHardwareCapabilities(true, true, true, 1f, 4f, waiting.zoomRatio)
        val rebound = store.uiState.value
        assertFalse(request.canConfirm(rebound, rebound.lens, shown))
        val next = AgentPhotoRequest(verified, null)
        assertFalse(next.canConfirm(rebound, rebound.lens, shown))
        assertTrue(next.canConfirm(rebound, rebound.lens, rebound))
        store.markPhotoCaptureStarted()
        val manual = store.uiState.value
        request.interruptShutter(store) { error("Detached the next shutter") }
        assertFalse(request.claimImageResult())
        assertEquals(manual, store.uiState.value)
        store.markPhotoCaptured("content://media/manual")
        assertEquals("content://media/manual", store.uiState.value.lastCapturedMedia?.uriString)
    }

    // spec/app/camera/agent.md, "Story: Take a photo for Alpha"
    @Test
    fun losingAdmissionWhileResolvingDimensionsLeavesManualShutterAlone() {
        val verified = VerifiedAgentOpen("alpha://camera/capture", "claim", 1, "nonce", null)
        val request = AgentPhotoRequest(verified, null)
        val store = CameraStore(CameraUiState(hasCameraPermission = true, isCameraReady = true))
        store.markPhotoCaptureStarted()
        assertTrue(request.claimImageResult())
        store.markPhotoCaptured("content://media/approved")
        store.markPhotoCaptureStarted()
        val manual = store.uiState.value
        request.interruptShutter(store) { error("Detached manual capture") }
        assertFalse(request.claimImageResult())
        assertTrue(manual.isCameraReady && manual.isCapturingPhoto)
        assertEquals(manual, store.uiState.value)
    }

    @Test
    fun signedCaptureRejectsUnsupportedOrConflictingLensesAndMissingCallback() {
        for ((suffix, payload) in listOf(
            "?lens=invalid" to null, "?lens=" to null, "?lens=back" to """{"lens":"front"}""",
            "?facing=front&lens=back" to null, "?mode=video" to null,
        )) {
            var failure: String? = null
            val request = VerifiedAgentOpen("alpha://camera/capture$suffix", "claim", 1, "nonce", payload) {
                _, _, _, error -> failure = error
            }
            assertFalse(CameraAgentOpenHandler.apply(CameraStore(), request) { error("Unexpected review") })
            assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, failure)
        }
        val navigation = VerifiedAgentOpen("alpha://camera/capture", "claim", 1, "nonce", null)
        assertFalse(CameraAgentOpenHandler.apply(CameraStore(), navigation) { error("Unreceipted capture") })
        val verified = VerifiedAgentOpen("alpha://camera/capture", "claim", 1, "nonce", null) { _, _, _, _ -> }
        assertFalse(CameraAgentOpenHandler.apply(CameraStore(), verified))
    }

    @Test
    fun agentOpenCaptureRouteRequestsReviewOnThePhotoLens() {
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
            replySink = { _, _, _, _ -> },
        )

        assertTrue(
            CameraAgentOpenHandler.apply(
                store = store,
                verified = verified,
                onTriggerPhotoCapture = { capturedRef = it.verified },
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
