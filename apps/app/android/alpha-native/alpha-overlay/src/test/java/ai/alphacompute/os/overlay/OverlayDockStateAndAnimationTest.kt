package ai.alphacompute.os.overlay

import ai.alphacompute.nativeapp.common.ipc.speechPieces
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.InlineApprovalRequest
import ai.alphacompute.os.overlay.model.OverlayDockMode
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.ui.components.AlphaLucideIcons
import ai.alphacompute.os.overlay.ui.components.AlphaOverlayMotion
import ai.alphacompute.os.overlay.ui.components.AlphaWaveformGeometry
import ai.alphacompute.os.overlay.voice.VoiceCapturePhase
import ai.alphacompute.os.overlay.voice.VoiceCaptureReducer
import ai.alphacompute.os.overlay.voice.VoiceCaptureState
import ai.alphacompute.os.overlay.voice.VoiceNoiseFloorGuard
import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayDockStateAndAnimationTest {

    @Test
    fun assistSheetReducerHandlesAllVoiceAndDockStateTransitions() {
        var state = AssistSheetState.defaultState()
        assertEquals(OverlayDockMode.EXPANDED_SHEET, state.dockMode)
        assertEquals(OverlayVoiceUiPhase.IDLE, state.voicePhase)
        assertFalse(state.isVoiceSessionActive)

        state = AssistSheetReducer.setDockMode(state, OverlayDockMode.CAMERA_BUBBLE)
        assertEquals(OverlayDockMode.CAMERA_BUBBLE, state.dockMode)

        state = AssistSheetReducer.setDockMode(state, OverlayDockMode.COMPACT_PILL)
        assertEquals(OverlayDockMode.COMPACT_PILL, state.dockMode)

        state = AssistSheetReducer.setDockMode(state, OverlayDockMode.IDLE_BAR)
        assertEquals(OverlayDockMode.IDLE_BAR, state.dockMode)

        state = AssistSheetReducer.toggleVoiceListening(state)
        assertTrue(state.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.LISTENING, state.voicePhase)
        assertTrue(state.isVoiceSessionActive)

        state = AssistSheetReducer.setVoiceLevel(state, 0.85f)
        assertEquals(0.85f, state.voiceLevel, 0.001f)
        assertEquals(1f, AssistSheetReducer.setVoiceLevel(state, 5f).voiceLevel, 0.001f)
        assertEquals(0f, AssistSheetReducer.setVoiceLevel(state, Float.NaN).voiceLevel, 0.001f)

        state = AssistSheetReducer.pauseVoice(state)
        assertFalse(state.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.PAUSED, state.voicePhase)
        assertTrue(state.isVoiceSessionActive)
        assertEquals(0f, state.voiceLevel, 0.001f)

        state = AssistSheetReducer.resumeVoice(state)
        assertTrue(state.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.LISTENING, state.voicePhase)

        state = AssistSheetReducer.setVoicePhase(state, OverlayVoiceUiPhase.TRANSCRIBING, "Opening camera")
        assertFalse(state.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.TRANSCRIBING, state.voicePhase)
        assertEquals("Opening camera", state.voicePartialTranscript)

        state = AssistSheetReducer.setVoicePhase(state, OverlayVoiceUiPhase.SPEAKING)
        assertEquals(OverlayVoiceUiPhase.SPEAKING, state.voicePhase)

        val muted = AssistSheetReducer.toggleSpeakerMuted(state)
        assertTrue(muted.isSpeakerMuted)
        assertEquals(OverlayVoiceUiPhase.IDLE, muted.voicePhase)

        val bargedIn = AssistSheetReducer.interruptSpeakingAndListen(state)
        assertTrue(bargedIn.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.LISTENING, bargedIn.voicePhase)

        val stopped = AssistSheetReducer.stopVoice(bargedIn)
        assertFalse(stopped.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.IDLE, stopped.voicePhase)
        assertFalse(stopped.isVoiceSessionActive)

        val approval = InlineApprovalRequest(
            id = "req-1",
            title = "Press Send",
            detail = "Messages will send your draft.",
        )
        val withApproval = AssistSheetReducer.setPendingApproval(stopped, approval)
        assertNotNull(withApproval.pendingApproval)
        assertEquals("Press Send", withApproval.pendingApproval?.title)
        val resolved = AssistSheetReducer.resolvePendingApproval(withApproval)
        assertNull(resolved.pendingApproval)
    }

    @Test
    fun voiceCaptureReducerSupportsPauseResumeAndNormalizedRmsLevel() {
        val initial = VoiceCaptureState()
        val listening = VoiceCaptureReducer.onMicToggle(initial, speechAvailable = true, hasAudioPermission = true)
        assertEquals(VoiceCapturePhase.LISTENING_SYSTEM, listening.phase)
        assertEquals(OverlayVoiceUiPhase.LISTENING, listening.toUiPhase())

        val leveled = VoiceCaptureReducer.onVoiceLevel(listening, 4f)
        assertEquals(0.5f, leveled.voiceLevel, 0.01f)
        assertEquals(0f, VoiceCaptureReducer.normalizeRmsDb(-10f), 0.001f)
        assertEquals(1f, VoiceCaptureReducer.normalizeRmsDb(20f), 0.001f)
        assertEquals(0f, VoiceCaptureReducer.normalizeRmsDb(Float.NaN), 0.001f)

        val paused = VoiceCaptureReducer.onPause(leveled)
        assertEquals(VoiceCapturePhase.PAUSED, paused.phase)
        assertTrue(paused.isPaused)
        assertEquals(OverlayVoiceUiPhase.PAUSED, paused.toUiPhase())
        assertEquals(0f, paused.voiceLevel, 0.001f)

        val resumed = VoiceCaptureReducer.onResume(paused, speechAvailable = true, hasAudioPermission = true)
        assertEquals(VoiceCapturePhase.LISTENING_SYSTEM, resumed.phase)
        assertFalse(resumed.isPaused)
        assertTrue(resumed.isActive)

        val processing = VoiceCaptureReducer.onEndOfSpeech(resumed)
        assertEquals(VoiceCapturePhase.PROCESSING, processing.phase)
        assertEquals(OverlayVoiceUiPhase.TRANSCRIBING, processing.toUiPhase())
    }

    @Test
    fun motionAndWaveformHonorReducedMotionAndExactCadence() {
        assertTrue(AlphaOverlayMotion.isReducedMotionScale(0f))
        assertTrue(AlphaOverlayMotion.isReducedMotionScale(-0.5f))
        assertTrue(AlphaOverlayMotion.isReducedMotionScale(Float.NaN))
        assertFalse(AlphaOverlayMotion.isReducedMotionScale(1f))
        assertFalse(AlphaOverlayMotion.isReducedMotionScale(0.5f))

        assertEquals(0, AlphaOverlayMotion.resolveDurationMs(AlphaOverlayMotion.DURATION_RISE_MS, reducedMotion = true))
        assertEquals(460, AlphaOverlayMotion.resolveDurationMs(AlphaOverlayMotion.DURATION_RISE_MS, reducedMotion = false))
        assertEquals(0.65f, AlphaOverlayMotion.computeBlinkAlpha(0, 0.3f, reducedMotion = true), 0.001f)
        for (dot in 0 until 3) {
            val alpha = AlphaOverlayMotion.computeBlinkAlpha(dot, 0.25f, reducedMotion = false)
            assertTrue(alpha in 0.2f..1.0f)
        }

        assertEquals(920, AlphaWaveformGeometry.cycleDurationMs(OverlayVoiceUiPhase.LISTENING))
        assertEquals(720, AlphaWaveformGeometry.cycleDurationMs(OverlayVoiceUiPhase.TRANSCRIBING))
        assertEquals(1_600, AlphaWaveformGeometry.cycleDurationMs(OverlayVoiceUiPhase.THINKING))
        assertEquals(640, AlphaWaveformGeometry.cycleDurationMs(OverlayVoiceUiPhase.SPEAKING))
        assertEquals(0, AlphaWaveformGeometry.cycleDurationMs(OverlayVoiceUiPhase.PAUSED))

        assertEquals(
            0.24f,
            AlphaWaveformGeometry.computeBarScale(OverlayVoiceUiPhase.PAUSED, 2, 0.5f, 1f, reducedMotion = false),
            0.001f,
        )
        assertEquals(
            0.45f,
            AlphaWaveformGeometry.computeBarScale(OverlayVoiceUiPhase.LISTENING, 2, 0.5f, 1f, reducedMotion = true),
            0.001f,
        )
        val quietScale = AlphaWaveformGeometry.computeBarScale(OverlayVoiceUiPhase.LISTENING, 2, 0.25f, 0.0f, reducedMotion = false)
        val loudScale = AlphaWaveformGeometry.computeBarScale(OverlayVoiceUiPhase.LISTENING, 2, 0.25f, 1.0f, reducedMotion = false)
        assertTrue(loudScale > quietScale)
    }

    @Test
    fun movingWaveformPreservesEachCadenceAndReducedMotionFreezesEveryBar() {
        fun sample(phase: OverlayVoiceUiPhase, level: Float = 0.75f) =
            AlphaWaveformGeometry.computeBarScale(phase, 3, 0.125f, level, reducedMotion = false)
        assertEquals(0.768015f, sample(OverlayVoiceUiPhase.LISTENING), 0.00001f)
        assertEquals(0.699781f, sample(OverlayVoiceUiPhase.TRANSCRIBING), 0.00001f)
        assertEquals(0.508486f, sample(OverlayVoiceUiPhase.THINKING), 0.00001f)
        assertEquals(0.838397f, sample(OverlayVoiceUiPhase.SPEAKING), 0.00001f)
        assertEquals(
            sample(OverlayVoiceUiPhase.LISTENING, 0f),
            sample(OverlayVoiceUiPhase.LISTENING, Float.NaN),
            0f,
        )
        for (phase in OverlayVoiceUiPhase.entries) {
            val still = AlphaWaveformGeometry.computeBarScale(phase, 0, 0f, 0f, reducedMotion = true)
            for (index in 0 until 35) {
                assertEquals(still, AlphaWaveformGeometry.computeBarScale(phase, index, 0.63f, 1f, reducedMotion = true), 0f)
            }
        }
    }

    @Test
    fun officialLucideIconsAndStarburstBuildNonEmptyVectors() {
        val icons = AlphaLucideIcons.allIcons
        assertTrue(icons.size >= 30)
        for (icon in icons) {
            assertTrue(icon.root.size > 0)
            assertTrue(icon.viewportWidth > 0f)
            assertTrue(icon.viewportHeight > 0f)
        }
        assertEquals(200f, AlphaLucideIcons.Starburst.viewportWidth, 0.01f)
        assertEquals(200f, AlphaLucideIcons.Starburst.viewportHeight, 0.01f)
    }

    // spec/app/voice/output.md, "Story: Listen to a message, a note or a page"
    @Test
    fun failedPlaybackStopKeepsTheMicrophoneClosedEvenAfterLateCompletion() {
        val playback = ReadAloudPlayback()
        assertTrue(playback.interruptAudio { error("nothing to stop") })
        playback.begin(1, "first")
        assertTrue(playback.interruptAudio { true })
        val replay = playback.begin(1, "second")
        assertFalse(playback.interruptAudio { false })
        assertTrue(playback.latched)
        assertNull(playback.finish(replay.id) { error("Retired callback stopped a different request") })
        assertFalse(playback.interruptAudio { true })
        val unavailable = ReadAloudPlayback()
        unavailable.begin(2, "interrupted")
        assertFalse(unavailable.interruptAudio { error("engine disconnected") })
    }

    // spec/app/voice/output.md, "Story: Listen to a message, a note or a page"
    @Test
    fun aLongReplyIsSpokenWholeInPiecesTheEngineAccepts() {
        val reply = (1..600).joinToString(" ") { "Sentence $it ends." }
        val pieces = speechPieces(reply, 3_999)
        assertTrue(pieces.all { it.length <= 3_999 && it.endsWith(".") })
        assertEquals(reply, pieces.joinToString(" "))
        assertEquals("😀".repeat(9), speechPieces("😀".repeat(9), 5).joinToString(""))
        assertTrue(speechPieces("😀".repeat(9), 5).all { it.length == 4 || it.length == 2 })
        assertEquals(listOf("short"), speechPieces("short", 3_999))
    }

    // spec/app/voice/output.md, "Story: Listen to a message, a note or a page"
    @Test
    fun aTerminalCallbackConfirmsSilenceExactlyOnceAndBlocksReentrantCapture() {
        val playback = ReadAloudPlayback()
        val request = playback.begin(1, "first")
        var stops = 0
        val confirmed = playback.finish(request.id) {
            stops++
            assertNull(playback.current)
            assertNull(playback.finish(request.id) { error("Duplicate callback stopped audio twice") })
            assertFalse(playback.interruptAudio { error("Still stopping") })
            true
        }
        assertEquals(true, confirmed)
        assertEquals(1, stops)
        assertFalse(playback.latched)
        val replay = playback.begin(1, "replay")
        assertNull(playback.finish(request.id) { error("Stale callback stopped the replay") })
        assertEquals(replay, playback.current)
    }

    @Test
    fun aTerminalCallbackCannotReleaseTheMicrophoneIfTheEngineRefusesOrThrows() {
        for (throws in listOf(false, true)) {
            val playback = ReadAloudPlayback()
            val request = playback.begin(1, "first")
            val confirmed = playback.finish(request.id) {
                if (throws) error("Engine disconnected")
                false
            }
            assertEquals(false, confirmed)
            assertTrue(playback.latched)
            assertNull(playback.current)
            assertNull(playback.finish(request.id) { true })
            assertFalse(playback.interruptAudio { true })
        }
    }

    // spec/app/voice/index.md, "Story: Mute, interrupt and stop"
    @Test
    fun bargeInFromSpeakingStartsListeningOrRequestsPermissionWithoutStopping() {
        val initial = AssistSheetState(composerText = "unsent")
        for (phase in listOf(OverlayVoiceUiPhase.LISTENING, OverlayVoiceUiPhase.PAUSED, OverlayVoiceUiPhase.TRANSCRIBING)) {
            val busy = AssistSheetReducer.setVoicePhase(initial, phase)
            assertFalse(busy.canReadAloud)
            assertEquals(busy, AssistSheetReducer.setReadingAloudTurn(busy, 4))
        }
        val playback = ReadAloudPlayback()
        val first = playback.begin(4, "a reply")
        val speaking = AssistSheetReducer.setReadingAloudTurn(initial, first.turn)
        assertEquals(OverlayVoiceUiPhase.SPEAKING, speaking.voicePhase)
        assertEquals(initial, AssistSheetReducer.setReadingAloudTurn(speaking, null))
        assertEquals(initial.copy(isSpeakerMuted = true), AssistSheetReducer.toggleSpeakerMuted(speaking))
        playback.retire()
        val replay = playback.begin(4, "a reply")
        assertNull(playback.finish(first.id) { error("Old callback stopped replay") })
        assertNull(playback.finish(null) { error("Anonymous callback stopped replay") })
        assertEquals(replay, playback.current)
        assertEquals(true, playback.finish(replay.id) { true })
        assertNull(playback.finish(replay.id) { error("Retired callback stopped a different request") })

        val granted = AlphaAssistSheetActivity.resolveBargeInOutcome(
            state = speaking,
            speechAvailable = true,
            hasAudioPermission = true,
        )
        assertEquals(AlphaAssistSheetActivity.BargeInVoiceAction.START_LISTENING, granted.action)
        assertTrue(granted.nextState.isVoiceListening)
        assertNull(granted.nextState.readingAloudTurnId)
        assertEquals("unsent", granted.nextState.composerText)
        assertEquals(OverlayVoiceUiPhase.LISTENING, granted.nextState.voicePhase)

        val voiceStarted = VoiceCaptureReducer.onMicToggle(
            state = VoiceCaptureState(),
            speechAvailable = true,
            hasAudioPermission = true,
        )
        assertEquals(VoiceCapturePhase.LISTENING_SYSTEM, voiceStarted.phase)
        assertTrue(voiceStarted.isActive)

        val needsPermission = AlphaAssistSheetActivity.resolveBargeInOutcome(
            state = speaking,
            speechAvailable = true,
            hasAudioPermission = false,
        )
        assertEquals(AlphaAssistSheetActivity.BargeInVoiceAction.REQUEST_AUDIO_PERMISSION, needsPermission.action)
        assertFalse(needsPermission.nextState.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.IDLE, needsPermission.nextState.voicePhase)

        val fallback = AlphaAssistSheetActivity.resolveBargeInOutcome(
            state = speaking,
            speechAvailable = false,
            hasAudioPermission = false,
        )
        assertEquals(AlphaAssistSheetActivity.BargeInVoiceAction.START_LISTENING, fallback.action)
        assertTrue(fallback.nextState.isVoiceListening)
        assertEquals(OverlayVoiceUiPhase.LISTENING, fallback.nextState.voicePhase)
    }

    @Test
    fun noiseFloorGuardAdaptsToLoudRoomAndPreservesDeliberateBargeIn() {
        val guard = VoiceNoiseFloorGuard()
        var now = 1_000L
        for (i in 0 until 15) {
            now += 80L
            val decision = guard.onRmsSample(rmsdB = 6.0f, timestampMs = now, alphaSpeaking = true)
            assertFalse(decision.shouldBargeIn)
        }
        assertTrue(guard.currentFloorDb() >= 5.0f)

        val briefSpikeA = guard.onRmsSample(rmsdB = 16.0f, timestampMs = now + 80L, alphaSpeaking = true)
        val briefSpikeB = guard.onRmsSample(rmsdB = 16.0f, timestampMs = now + 160L, alphaSpeaking = true)
        val dropBack = guard.onRmsSample(rmsdB = 6.0f, timestampMs = now + 240L, alphaSpeaking = true)
        assertFalse(briefSpikeA.shouldBargeIn)
        assertFalse(briefSpikeB.shouldBargeIn)
        assertFalse(dropBack.shouldBargeIn)

        var bargedIn = false
        val speechStart = now + 400L
        for (i in 0 until 6) {
            val decision = guard.onRmsSample(rmsdB = 16.5f, timestampMs = speechStart + i * 90L, alphaSpeaking = true)
            if (decision.shouldBargeIn) {
                bargedIn = true
            }
        }
        assertTrue(bargedIn)
    }

    @Test
    fun browserAssistContextPreservesWebUriAndEnforcesZeroSuggestionChips() {
        assertFalse(AntiSlopPolicy.SUGGESTION_CHIPS_ALLOWED)
        val ctx = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = "https://news.ycombinator.com/item?id=42",
            packageName = "ai.alphacompute.native.browser",
            appLabel = "Browser",
        )
        assertNotNull(ctx)
        assertEquals("ai.alphacompute.native.browser", ctx?.packageName)
        assertEquals("https://news.ycombinator.com/item?id=42", ctx?.webUri)

        val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = "call-browser-1",
            conversationId = "conv-1",
            prompt = "What is on screen?",
            activeContext = ctx,
        )
        val body = JSONObject(frame.bodyUtf8)
        val metadata = body.getJSONObject("metadata")
        assertEquals("ai.alphacompute.native.browser", metadata.getString("contextPackage"))
        assertEquals("https://news.ycombinator.com/item?id=42", metadata.getString("webUri"))
    }

    @Test
    fun thinkingShimmerMatchesCalmSweepCadenceAndSubtleVeilContrast() {
        assertEquals(1_800, AlphaOverlayMotion.SWEEP_DURATION_MS)
        val (start0, end0) = AlphaOverlayMotion.computeShimmerSweepSpan(200f, 0f)
        val (startMid, endMid) = AlphaOverlayMotion.computeShimmerSweepSpan(200f, 0.35f)
        val (start1, end1) = AlphaOverlayMotion.computeShimmerSweepSpan(200f, 1f)
        assertTrue("Band should begin calmly off-left", end0 < 0f)
        assertTrue("Band width should match 0.6x text width", kotlin.math.abs((end0 - start0) - 120f) < 0.01f)
        assertTrue("Band should sweep across the label", endMid > 0f && startMid < 200f)
        assertTrue("Band should rest off-right after crossing", start1 > 200f)
        val dimmed = AlphaOverlayMotion.computeShimmerBaseColor(Color.Black, Color.White)
        assertTrue("Veil should be a gentle mid-dim blend, got ${dimmed.red}", dimmed.red in 0.35f..0.65f)
    }
}
