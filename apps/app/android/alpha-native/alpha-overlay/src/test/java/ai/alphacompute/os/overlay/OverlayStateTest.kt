package ai.alphacompute.os.overlay

import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.DigestBundle
import ai.alphacompute.os.overlay.model.ExecutionSurface
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.NotificationDigestEntry
import ai.alphacompute.os.overlay.model.NotificationPrivacyState
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.StepReadbackStatus
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Alpha OS native overlay state machines and anti-slop UX / privacy invariants:
 * - Phone Use HUD lifecycle: running -> readback verified -> takeover pause -> reconcile -> instant stop
 * - Dual-mode VirtualDisplay <-> Foreground transitions
 * - Gist b0ecc04e invariant #2: UI step completion requires observed post-action readback
 * - Anti-slop invariants: zero suggestion chips, zero canned acks, privacy redaction preserved
 */
class OverlayStateTest {

    @Test
    fun phoneUseHud_runningToReadbackVerified_enforcesStrictlyNewerReadbackSnapshot() {
        val initial = PhoneUseHudState.runningVirtualDisplay(initialSnapId = 10, maxOps = 6)
        assertEquals(HudLifecycleState.RUNNING, initial.lifecycle)
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, initial.surface)
        assertEquals("Phone Use · VirtualDisplay", initial.statusPillTitle)
        assertEquals(PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID, initial.displayId)

        // Start a UI actuation step bound to snap #10
        val pending = PhoneUseHudReducer.startStep(
            state = initial,
            tier = ControlLadderTier.CONTROL_BRIDGE_V2,
            summary = "Tap Check-in button in Firefox",
            requiresSnapshot = true,
        )
        assertEquals(1, pending.steps.size)
        val step1 = pending.steps.single()
        assertEquals(10, step1.boundSnapId)
        assertEquals(StepReadbackStatus.PENDING, step1.status)
        assertFalse(step1.isReadbackVerified)

        // Stale readback (<= boundSnapId) MUST be rejected per invariant #2
        val staleAttempt = PhoneUseHudReducer.verifyStepReadback(
            state = pending,
            stepId = step1.id,
            observedReadbackSnapId = 10,
        )
        assertEquals(StepReadbackStatus.BLOCKED_STALE_READBACK, staleAttempt.steps.single().status)
        assertFalse(staleAttempt.steps.single().isReadbackVerified)
        assertEquals(0, staleAttempt.usedOps)

        // Strictly newer observed readback (> boundSnapId) marks step verified and advances lease
        val verified = PhoneUseHudReducer.verifyStepReadback(
            state = pending,
            stepId = step1.id,
            observedReadbackSnapId = 11,
        )
        val verifiedStep = verified.steps.single()
        assertEquals(StepReadbackStatus.VERIFIED, verifiedStep.status)
        assertTrue(verifiedStep.isReadbackVerified)
        assertEquals(11, verifiedStep.readbackSnapId)
        assertEquals(11, verified.latestSnapId)
        assertEquals(1, verified.usedOps)
    }

    @Test
    fun phoneUseHud_takeoverPauseSurfacesVirtualDisplayAndRequiresReconciliation() {
        val running = PhoneUseHudState.runningVirtualDisplay(initialSnapId = 20)
        val withPendingStep = PhoneUseHudReducer.startStep(
            state = running,
            tier = ControlLadderTier.ACCESSIBILITY,
            summary = "Tap Sign in with Passkey",
        )

        // Trigger mandatory human takeover (Sign-in)
        val paused = PhoneUseHudReducer.triggerTakeover(withPendingStep, TakeoverTrigger.SIGN_IN)
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, paused.lifecycle)
        assertEquals(ExecutionSurface.FOREGROUND, paused.surface)
        assertEquals(PhoneUseHudState.FOREGROUND_DISPLAY_ID, paused.displayId)
        assertTrue(paused.reconciliationRequired)
        assertTrue(paused.takeoverCardExpanded)
        assertEquals(TakeoverTrigger.SIGN_IN, paused.takeoverTrigger)
        assertEquals(StepReadbackStatus.PAUSED_FOR_TAKEOVER, paused.steps.single().status)

        // Cannot sneak back onto VirtualDisplay or run steps while paused for takeover
        val blockedSwitch = PhoneUseHudReducer.switchSurface(paused, ExecutionSurface.VIRTUAL_DISPLAY)
        assertEquals(ExecutionSurface.FOREGROUND, blockedSwitch.surface)
        val blockedStep = PhoneUseHudReducer.startStep(paused, ControlLadderTier.APP_FUNCTIONS, "Retry tap")
        assertEquals(paused.steps.size, blockedStep.steps.size)

        // Owner takes foreground control
        val ownerControlled = PhoneUseHudReducer.ownerTakeOver(paused)
        assertTrue(ownerControlled.ownerInControl)
        assertTrue(ownerControlled.reconciliationRequired)
        assertEquals(ExecutionSurface.FOREGROUND, ownerControlled.surface)

        // Stale snapshot cannot clear reconciliation
        val failedResume = PhoneUseHudReducer.reconcileAndResume(
            state = ownerControlled,
            freshSnapId = 20,
            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
        )
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, failedResume.lifecycle)
        assertTrue(failedResume.reconciliationRequired)

        // Fresh post-takeover snapshot reconciles and cleanly resumes VirtualDisplay
        val resumed = PhoneUseHudReducer.reconcileAndResume(
            state = ownerControlled,
            freshSnapId = 21,
            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
            virtualDisplayId = 3,
        )
        assertEquals(HudLifecycleState.RUNNING, resumed.lifecycle)
        assertFalse(resumed.reconciliationRequired)
        assertFalse(resumed.ownerInControl)
        assertEquals(TakeoverTrigger.NONE, resumed.takeoverTrigger)
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, resumed.surface)
        assertEquals(3, resumed.displayId)
        assertEquals(21, resumed.latestSnapId)
    }

    @Test
    fun phoneUseHud_virtualDisplayAndForegroundTransitionAndInstantStop() {
        val virtualRunning = PhoneUseHudState.runningVirtualDisplay(initialSnapId = 5)
        assertEquals("Phone Use · VirtualDisplay", virtualRunning.statusPillTitle)

        // Transition VirtualDisplay -> Foreground while running
        val foregroundRunning = PhoneUseHudReducer.switchSurface(
            state = virtualRunning,
            targetSurface = ExecutionSurface.FOREGROUND,
        )
        assertEquals(ExecutionSurface.FOREGROUND, foregroundRunning.surface)
        assertEquals(PhoneUseHudState.FOREGROUND_DISPLAY_ID, foregroundRunning.displayId)
        assertEquals("Phone Use · Foreground", foregroundRunning.statusPillTitle)

        // Transition Foreground -> VirtualDisplay while running
        val backToVirtual = PhoneUseHudReducer.switchSurface(
            state = foregroundRunning,
            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
            virtualDisplayId = 4,
        )
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, backToVirtual.surface)
        assertEquals(4, backToVirtual.displayId)
        assertEquals("Phone Use · VirtualDisplay", backToVirtual.statusPillTitle)

        // Instant red Stop kill-switch halts immediately and releases VirtualDisplay
        val stopped = PhoneUseHudReducer.instantStop(backToVirtual)
        assertEquals(HudLifecycleState.STOPPED, stopped.lifecycle)
        assertEquals(ExecutionSurface.FOREGROUND, stopped.surface)
        assertEquals(PhoneUseHudState.FOREGROUND_DISPLAY_ID, stopped.displayId)
        assertFalse(stopped.canStop)
        assertFalse(stopped.takeoverCardExpanded)
        assertEquals("Phone Use · Stopped", stopped.statusPillTitle)

        // Further steps are strictly refused once stopped
        val afterStopAttempt = PhoneUseHudReducer.startStep(
            state = stopped,
            tier = ControlLadderTier.CONTROL_BRIDGE_V2,
            summary = "Should not execute",
        )
        assertTrue(afterStopAttempt.steps.isEmpty())
    }

    @Test
    fun phoneUseHud_boundedLeaseStopsAcceptingOpsAtLimit() {
        var state = PhoneUseHudState.runningVirtualDisplay(maxOps = 1, initialSnapId = 1)
        state = PhoneUseHudReducer.startStep(state, ControlLadderTier.APP_FUNCTIONS, "Open alarm")
        state = PhoneUseHudReducer.verifyStepReadback(state, stepId = 1, observedReadbackSnapId = 2)
        assertEquals(1, state.usedOps)

        // Lease exhausted: next step must be refused
        val exhausted = PhoneUseHudReducer.startStep(state, ControlLadderTier.APP_FUNCTIONS, "Extra step")
        assertEquals(1, exhausted.steps.size)
    }

    @Test
    fun antiSlopInvariants_zeroSuggestionChipsAndZeroCannedAcks() {
        assertFalse(AntiSlopPolicy.SUGGESTION_CHIPS_ALLOWED)
        assertFalse(AntiSlopPolicy.COMPOSER_STATUS_CLUTTER_ALLOWED)

        // Canned ack detector catches prohibited filler phrases
        assertTrue(AntiSlopPolicy.containsCannedAck("On it."))
        assertTrue(AntiSlopPolicy.containsCannedAck("One sec. Checking your Wi-Fi now."))
        assertTrue(AntiSlopPolicy.containsCannedAck("Working on it!"))
        assertFalse(AntiSlopPolicy.containsCannedAck("Wi-Fi disabled and verified."))

        // Prefix sanitizer strips canned filler cleanly
        assertEquals(
            "Brightness set to 22%.",
            AntiSlopPolicy.stripCannedAckPrefix("On it. One sec — Brightness set to 22%."),
        )

        // Default Ask Alpha turns & every routed interactive prompt produce zero canned acks
        var assist = AssistSheetState.defaultState()
        assist.turns.forEach { turn ->
            assertFalse("Default turn contained canned ack: ${turn.answer}", AntiSlopPolicy.containsCannedAck(turn.answer))
            assertTrue(turn.receipts.isNotEmpty())
        }

        val samplePrompts = listOf(
            "Toggle Wi-Fi off",
            "Draft a reply message to Maya",
            "Show notification summary digest",
            "Inspect active settings page",
        )
        for (prompt in samplePrompts) {
            assist = AssistSheetReducer.submitPrompt(assist, prompt)
            val latest = assist.turns.last()
            assertFalse("Prompt '$prompt' produced canned ack: ${latest.answer}", AntiSlopPolicy.containsCannedAck(latest.answer))
            assertTrue(latest.receipts.all { it.verified && it.readbackSnapId > 0 })
            assertEquals("", assist.composerText)
        }
    }

    @Test
    fun notificationDigest_preservesPrivacyRedactionMarkerAndNeverExposesOtpToCloud() {
        val redacted = NotificationDigestEntry.redactedOtp(
            id = "otp-test",
            appName = "Messages",
            senderTitle = "Bank Login Code",
            timestampLabel = "Now",
        )
        assertTrue(redacted.isPrivacyRedacted)
        assertFalse(redacted.sentToCloud)
        assertEquals(DigestBundle.SECURITY_REDACTED, redacted.bundle)
        assertEquals(NotificationPrivacyState.REDACTED_OTP_LOCAL_ONLY, redacted.privacyState)
        assertEquals(AntiSlopPolicy.REDACTED_OTP_BADGE, redacted.privacyState.badgeLabel)
        assertFalse(AntiSlopPolicy.containsPotentialOtpCode(redacted.summaryText))

        // Default sample digest preserves at least one privacy-redacted 2FA entry and zero cloud leaks
        val sampleDigest = NotificationDigestEntry.defaultSampleDigest()
        val otpEntries = sampleDigest.filter { it.privacyState == NotificationPrivacyState.REDACTED_OTP_LOCAL_ONLY }
        assertTrue(otpEntries.isNotEmpty())
        sampleDigest.forEach { entry ->
            assertFalse("Digest entry must stay local-only: ${entry.id}", entry.sentToCloud)
            assertNotEquals("", entry.summaryText.trim())
            if (entry.isPrivacyRedacted) {
                assertEquals(AntiSlopPolicy.REDACTED_OTP_BADGE, entry.privacyState.badgeLabel)
                assertFalse(AntiSlopPolicy.containsPotentialOtpCode(entry.summaryText))
            }
        }
    }
}
