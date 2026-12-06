package ai.alphacompute.os.overlay

import android.content.Intent
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.AssistTurn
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
import ai.alphacompute.os.overlay.storage.InMemoryOverlayStore
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.voice.VoiceCapturePhase
import ai.alphacompute.os.overlay.voice.VoiceCaptureReducer
import ai.alphacompute.os.overlay.voice.VoiceCaptureState
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Alpha OS native overlay state machines, Phase 3 system hooks, and anti-slop invariants:
 * - Phone Use HUD lifecycle: running -> readback verified -> takeover pause -> reconcile -> instant stop
 * - Dual-mode VirtualDisplay <-> Foreground transitions
 * - Gist b0ecc04e invariant #2: UI step completion requires observed post-action readback
 * - Anti-slop invariants: zero suggestion chips, zero canned acks, privacy redaction preserved
 * - Phase 3: Quick Settings TileService intent contract, IAlphaAgentBroker Binder framing,
 *   durable receipt persistence, foreground AssistContent extraction, and voice state machine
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
            AntiSlopPolicy.stripCannedAckPrefix("On it. One sec \u2014 Brightness set to 22%."),
        )

        val assist = AssistSheetState.defaultState()
        assertTrue(assist.turns.isEmpty())
        assertTrue(assist.contexts.isEmpty())
        assertNull(assist.activeContext)
        assertFalse(assist.brokerConnected)
        assertFalse(assist.isSending)
    }

    @Test
    fun assistSheet_executesRealBrokerChatAndSurfacesHonestDisconnectedOrErrorState() = runBlocking {
        val sentPrompts = mutableListOf<String>()
        val sentAttachments = mutableListOf<List<String>>()
        val liveTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
                sentPrompts += prompt
                sentAttachments += sharedAttachments
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(
                    AlphaOverlayBrokerProtocol.BrokerChatReply(
                        text = "On it. Display brightness is now 22%.",
                        receipts = listOf(
                            AssistToolReceipt(
                                id = "r-$nextSnapId",
                                tier = ControlLadderTier.DIRECT_OS,
                                toolLabel = "Direct OS - Display",
                                detail = "Brightness set to 22%",
                                readbackSnapId = nextSnapId,
                                verified = true,
                            ),
                        ),
                    ),
                )
            }
        }

        val sharedPayload = AlphaOverlayBrokerProtocol.extractSharedPrompt(
            action = "android.intent.action.SEND_MULTIPLE",
            mimeType = "image/*",
            subject = "Receipt photos",
            text = "Summarize these",
            streamUris = listOf("content://media/1/photo-a.jpg", "content://media/1/photo-b.jpg"),
        )
        assertNotNull(sharedPayload)
        assertEquals(2, sharedPayload!!.attachments.size)
        assertEquals("Shared 2 images", sharedPayload.context.pillLabel)

        val prepared = AssistSheetReducer.applySharedPayload(
            AssistSheetReducer.setBrokerConnected(AssistSheetState.defaultState(), true),
            sharedPayload,
        )
        assertTrue(prepared.composerText.contains("Summarize these"))
        assertEquals(2, prepared.sharedAttachments.size)

        val settled = AssistSheetReducer.executeChatTurn(prepared, liveTransport)
        assertEquals(1, settled.turns.size)
        val turn = settled.turns.single()
        assertFalse(turn.isPending)
        assertFalse(turn.isError)
        assertEquals("Display brightness is now 22%.", turn.answer)
        assertFalse(AntiSlopPolicy.containsCannedAck(turn.answer))
        assertEquals(1, turn.receipts.size)
        assertEquals(1, sentPrompts.size)
        assertEquals(listOf("content://media/1/photo-a.jpg", "content://media/1/photo-b.jpg"), sentAttachments.single())
        assertTrue(settled.sharedAttachments.isEmpty())

        val offlineTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome =
                AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                    "Alpha Core is not connected. Open Alpha Phone to chat.",
                )
        }
        val offlineResult = AssistSheetReducer.executeChatTurn(
            AssistSheetState.defaultState(),
            offlineTransport,
            "Toggle Wi-Fi off",
        )
        val offlineTurn = offlineResult.turns.single()
        assertTrue(offlineTurn.isError)
        assertFalse(offlineTurn.isPending)
        assertTrue(offlineTurn.receipts.isEmpty())
        assertEquals("Alpha Core is not connected. Open Alpha Phone to chat.", offlineTurn.answer)
        assertFalse(offlineResult.isSending)

        val failingTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome =
                AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(503, "Alpha Core returned HTTP 503.")
        }
        val failedResult = AssistSheetReducer.executeChatTurn(
            AssistSheetState.defaultState(),
            failingTransport,
            "Check calendar",
        )
        val failedTurn = failedResult.turns.single()
        assertTrue(failedTurn.isError)
        assertTrue(failedTurn.receipts.isEmpty())
        assertEquals("Alpha Core returned HTTP 503.", failedTurn.answer)
    }

    @Test
    fun binderProtocol_chatFramingAndSharedIntentParsing() {
        val ctx = ActiveAppContext(
            appName = "Firefox",
            packageName = "org.mozilla.firefox",
            pillLabel = "Reading page - example.com",
            availableAppFunctions = 0,
            usesAppFunctions = false,
        )
        val chatFrame = AlphaOverlayBrokerProtocol.buildChatRequest(
            callId = "call-chat-1",
            prompt = "Summarize this page",
            activeContext = ctx,
            sharedAttachments = listOf("content://docs/report.pdf"),
        )
        assertEquals("POST", chatFrame.method)
        assertEquals("/api/chat", chatFrame.path)
        val body = JSONObject(chatFrame.bodyUtf8)
        assertEquals("Summarize this page", body.getString("message"))
        assertEquals("os-overlay", body.getString("source"))
        assertEquals("org.mozilla.firefox", body.getString("contextPackage"))
        assertEquals(1, body.getJSONArray("attachments").length())

        val parsed = AlphaOverlayBrokerProtocol.parseChatResponse(
            """{"reply":"One sec - Ready.","toolTitle":"Direct OS - Audio","toolSummary":"Muted media","executionTier":"Direct OS","readbackSnapId":9}""",
            nextSnapId = 3,
        )
        assertNotNull(parsed)
        assertEquals("Ready.", parsed!!.text)
        assertEquals(1, parsed.receipts.size)
        assertEquals(9, parsed.receipts.single().readbackSnapId)
        assertNull(AlphaOverlayBrokerProtocol.parseChatResponse("""{"reply":""}"""))

        val singleShare = AlphaOverlayBrokerProtocol.extractSharedPrompt(
            action = "android.intent.action.SEND",
            mimeType = "text/plain",
            subject = "Article",
            text = "https://example.com/post",
            streamUris = emptyList(),
        )
        assertNotNull(singleShare)
        assertEquals("Article\nhttps://example.com/post", singleShare!!.draftPrompt)
        assertEquals("Shared text", singleShare.context.pillLabel)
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

    @Test
    fun quickSettingsTile_launchContractTargetsAssistSheetWithSafeFlags() {
        val contract = AlphaQuickSettingsTileService.buildLaunchContract("ai.alphacompute.os.overlay")
        assertEquals(AlphaAssistSheetActivity.ACTION_TEXT_ASK, contract.action)
        assertEquals("ai.alphacompute.os.overlay", contract.targetPackage)
        assertEquals(
            "ai.alphacompute.os.overlay.AlphaAssistSheetActivity",
            contract.targetActivityClass,
        )
        assertEquals(AlphaQuickSettingsTileService.SOURCE_QUICK_SETTINGS_TILE, contract.launchSource)
        assertTrue((contract.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((contract.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0)
        assertTrue((contract.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
    }

    @Test
    fun binderProtocol_controlStopInterruptAndStatePayloadFraming() {
        assertEquals("ai.alphacompute.ipc.ACTION_AGENT_BROKER", AlphaOverlayBrokerProtocol.ACTION_AGENT_BROKER)
        assertEquals("ai.alphacompute.ipc.IAlphaAgentBroker", AlphaOverlayBrokerProtocol.BROKER_DESCRIPTOR)
        assertEquals("ai.alphacompute.ipc.IAlphaRequestCallback", AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
        assertEquals(3, AlphaOverlayBrokerProtocol.TRANSACTION_REQUEST)

        val stateFrame = AlphaOverlayBrokerProtocol.buildControlStateRequest("call-state-1")
        assertEquals("GET", stateFrame.method)
        assertEquals("/api/alpha/control/state", stateFrame.path)
        assertNull(stateFrame.inlineBody)

        val stopFrame = AlphaOverlayBrokerProtocol.buildControlStopRequest("call-stop-1")
        assertEquals("POST", stopFrame.method)
        assertEquals("/api/alpha/control/stop", stopFrame.path)
        val stopJson = JSONObject(stopFrame.bodyUtf8)
        assertEquals("kill_switch", stopJson.getString("reason"))

        val interruptFrame = AlphaOverlayBrokerProtocol.buildControlInterruptRequest("call-int-1", "owner_stop")
        assertEquals("POST", interruptFrame.method)
        assertEquals("/api/alpha-control/interrupt", interruptFrame.path)
        assertEquals("owner_stop", JSONObject(interruptFrame.bodyUtf8).getString("reason"))

        val resumeFrame = AlphaOverlayBrokerProtocol.buildControlResumeRequest("call-resume-1")
        assertEquals("POST", resumeFrame.method)
        assertEquals("/api/alpha/control/lease", resumeFrame.path)
        assertEquals("{\"resumeTakeover\":true}", resumeFrame.bodyUtf8)

        val notifFrame = AlphaOverlayBrokerProtocol.buildNotificationsStatusRequest("call-notif-1")
        assertEquals("GET", notifFrame.method)
        assertEquals("/api/alpha/notifications/status", notifFrame.path)

        // Parse live control state JSON & apply cleanly onto HUD state
        val controlPayload = """
            {
              "tier": "TierPrivileged",
              "lease": {
                "status": "LeaseActive",
                "packageName": "org.mozilla.firefox",
                "usedOps": 3,
                "maxOps": 6,
                "mode": "ModeVirtualDisplay",
                "displayId": 5
              },
              "takeover": {
                "paused": true,
                "reason": "TakeoverPayment"
              }
            }
        """.trimIndent()
        val parsed = AlphaOverlayBrokerProtocol.parseControlStateResponse(controlPayload)
        assertNotNull(parsed)
        assertTrue(parsed!!.leaseActive)
        assertEquals("org.mozilla.firefox", parsed.packageName)
        assertEquals(3, parsed.usedOps)
        assertEquals(6, parsed.maxOps)
        assertEquals(ControlLadderTier.CONTROL_BRIDGE_V2, parsed.tier)
        // Takeover automatically surfaces to Foreground display 0
        assertTrue(parsed.takeoverPaused)
        assertEquals(TakeoverTrigger.PAYMENT, parsed.takeoverTrigger)
        assertEquals(ExecutionSurface.FOREGROUND, parsed.surface)
        assertEquals(0, parsed.displayId)

        val updatedHud = AlphaOverlayBrokerProtocol.applyControlSnapshot(
            current = PhoneUseHudState.runningVirtualDisplay(),
            snapshot = parsed,
            resolvedAppLabel = "Firefox",
        )
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, updatedHud.lifecycle)
        assertEquals(TakeoverTrigger.PAYMENT, updatedHud.takeoverTrigger)
        assertEquals("Firefox", updatedHud.targetAppName)
        assertEquals(3, updatedHud.usedOps)

        val stringTakeoverPayload = """
            {
              "tier": "TierPrivileged",
              "needsReconcile": true,
              "lease": {
                "status": "LeaseRevoked",
                "packageName": "org.mozilla.firefox",
                "usedOps": 2,
                "maxOps": 6,
                "mode": "ModeForeground",
                "displayId": 0
              },
              "takeover": "TakeoverAuth"
            }
        """.trimIndent()
        val parsedStringTakeover = AlphaOverlayBrokerProtocol.parseControlStateResponse(stringTakeoverPayload)
        assertNotNull(parsedStringTakeover)
        assertTrue(parsedStringTakeover!!.takeoverPaused)
        assertTrue(parsedStringTakeover.needsReconcile)
        assertEquals(TakeoverTrigger.SIGN_IN, parsedStringTakeover.takeoverTrigger)
        assertEquals(ExecutionSurface.FOREGROUND, parsedStringTakeover.surface)

        val reconciledPausedPayload = """
            {
              "tier": "TierPrivileged",
              "needsReconcile": false,
              "lease": {
                "status": "LeaseActive",
                "packageName": "org.mozilla.firefox",
                "usedOps": 2,
                "maxOps": 6,
                "mode": "ModeForeground",
                "displayId": 0
              },
              "takeover": "TakeoverAuth"
            }
        """.trimIndent()
        val parsedReconciledPaused = AlphaOverlayBrokerProtocol.parseControlStateResponse(reconciledPausedPayload)
        assertNotNull(parsedReconciledPaused)
        assertTrue(parsedReconciledPaused!!.takeoverPaused)
        assertFalse(parsedReconciledPaused.needsReconcile)
        val reconciledHud = AlphaOverlayBrokerProtocol.applyControlSnapshot(
            current = PhoneUseHudState.runningVirtualDisplay(),
            snapshot = parsedReconciledPaused,
            resolvedAppLabel = "Firefox",
        )
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, reconciledHud.lifecycle)
        assertFalse(reconciledHud.reconciliationRequired)
        assertEquals(TakeoverTrigger.SIGN_IN, reconciledHud.takeoverTrigger)

        // Parse live notification intelligence status
        val notifPayload = """
            {"llmMode":"local","localReady":true,"freeRamMb":4800,"digestCount":4,"redactedCount":2}
        """.trimIndent()
        val notifStatus = AlphaOverlayBrokerProtocol.parseNotificationsStatusResponse(notifPayload)
        assertNotNull(notifStatus)
        assertTrue(notifStatus!!.localReady)
        assertEquals(4, notifStatus.digestCount)
        assertEquals(2, notifStatus.redactedCount)
    }

    @Test
    fun receiptStore_persistsAndHydratesRecentToolReceiptsWithAntiSlopSanitization() {
        val backing = InMemoryOverlayStore()
        val store = OverlayReceiptStore(backing, maxRetainedTurns = 2)
        assertNull(store.loadTurns())

        val turns = listOf(
            AssistTurn(
                id = 1,
                userPrompt = "Turn off Bluetooth",
                receipts = listOf(
                    AssistToolReceipt(
                        id = "r-10",
                        tier = ControlLadderTier.DIRECT_OS,
                        toolLabel = "Direct OS · Bluetooth",
                        detail = "Bluetooth radio disabled",
                        readbackSnapId = 20,
                        verified = true,
                    ),
                ),
                answer = "On it. Bluetooth is now off.",
            ),
            AssistTurn(
                id = 2,
                userPrompt = "Summarize unread notifications",
                receipts = listOf(
                    AssistToolReceipt(
                        id = "r-11",
                        tier = ControlLadderTier.DIRECT_OS,
                        toolLabel = "Direct OS · Notification Digest",
                        detail = "Grouped 3 threads locally",
                        readbackSnapId = 21,
                        verified = true,
                    ),
                ),
                answer = "One sec \u2014 3 threads grouped locally; 1 OTP redacted.",
            ),
            AssistTurn(
                id = 3,
                userPrompt = "Open flight details",
                receipts = listOf(
                    AssistToolReceipt(
                        id = "r-12",
                        tier = ControlLadderTier.APP_FUNCTIONS,
                        toolLabel = "AppFunction · Calendar",
                        detail = "Opened itinerary entry",
                        readbackSnapId = 22,
                        verified = true,
                    ),
                ),
                answer = "Opened your flight itinerary.",
            ),
        )

        store.saveTurns(turns)
        val reloaded = store.loadTurns()
        assertNotNull(reloaded)
        // Bounded retention kept the 2 most recent turns
        assertEquals(2, reloaded!!.size)
        assertEquals(2, reloaded[0].id)
        assertEquals(3, reloaded[1].id)
        // Canned ack prefixes stripped durably
        assertFalse(AntiSlopPolicy.containsCannedAck(reloaded[0].answer))
        assertEquals("3 threads grouped locally; 1 OTP redacted.", reloaded[0].answer)
        assertEquals(ControlLadderTier.APP_FUNCTIONS, reloaded[1].receipts.single().tier)
        assertEquals(22, reloaded[1].receipts.single().readbackSnapId)

        // Hydrating into AssistSheetState advances nextSnapId strictly past persisted max
        val hydrated = AssistSheetReducer.withLoadedTurns(AssistSheetState.defaultState(), reloaded)
        assertEquals(2, hydrated.turns.size)
        assertEquals(23, hydrated.nextSnapId)
    }

    @Test
    fun voiceControllerStateMachine_transitionsCleanlyWithZeroCannedAcksOrErrorClutter() {
        val idle = VoiceCaptureState()
        assertEquals(VoiceCapturePhase.IDLE, idle.phase)
        assertFalse(idle.isActive)

        // 1. SpeechRecognizer available + RECORD_AUDIO granted -> real system listening
        val listening = VoiceCaptureReducer.onMicToggle(
            state = idle,
            speechAvailable = true,
            hasAudioPermission = true,
        )
        assertEquals(VoiceCapturePhase.LISTENING_SYSTEM, listening.phase)
        assertTrue(listening.isActive)
        assertTrue(listening.usesSystemRecognizer)

        // 2. Partial transcript streams cleanly into state
        val partial = VoiceCaptureReducer.onPartialTranscript(listening, "  dim display to ")
        assertEquals("dim display to", partial.partialTranscript)

        // 3. End of speech -> processing
        val processing = VoiceCaptureReducer.onEndOfSpeech(partial)
        assertEquals(VoiceCapturePhase.PROCESSING, processing.phase)
        assertTrue(processing.isActive)

        // 4. Final transcript settles to IDLE and strips any canned ack filler
        val completed = VoiceCaptureReducer.onFinalTranscript(processing, "On it. Dim display to 20%")
        assertEquals(VoiceCapturePhase.IDLE, completed.phase)
        assertFalse(completed.isActive)
        assertEquals("Dim display to 20%", completed.lastCompletedTranscript)
        assertFalse(AntiSlopPolicy.containsCannedAck(completed.lastCompletedTranscript))

        // 5. Fallback when recognizer absent or permission ungranted: smooth orb without error clutter
        val fallback = VoiceCaptureReducer.onMicToggle(
            state = idle,
            speechAvailable = false,
            hasAudioPermission = false,
        )
        assertEquals(VoiceCapturePhase.LISTENING_FALLBACK, fallback.phase)
        assertTrue(fallback.isActive)
        assertFalse(fallback.usesSystemRecognizer)

        // 6. Stop or error settles quietly back to IDLE
        val settled = VoiceCaptureReducer.onStopOrError(fallback)
        assertEquals(VoiceCapturePhase.IDLE, settled.phase)
        assertFalse(settled.isActive)
        assertEquals("", settled.partialTranscript)
    }

    @Test
    fun assistContext_extractsForegroundWebUriAndPackageCleanly() {
        val webContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = "https://www.developer.android.com/guide/appfunctions",
            packageName = "org.mozilla.firefox",
        )
        assertNotNull(webContext)
        assertEquals("Reading page · developer.android.com", webContext!!.pillLabel)

        val appContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = null,
            packageName = "com.android.settings",
            appLabel = "Settings",
            availableAppFunctions = 4,
        )
        assertNotNull(appContext)
        assertEquals("AppFunctions · Settings (4)", appContext!!.pillLabel)
        assertTrue(appContext.usesAppFunctions)

        // Self-package and system/shell launch referrers are ignored so overlay never claims to read them
        for (ignoredPkg in listOf("ai.alphacompute.os.overlay", "com.android.shell", "com.android.systemui", "android")) {
            assertNull(
                "Expected ignored package $ignoredPkg to return null context",
                AlphaOverlayBrokerProtocol.extractAssistContext(
                    webUri = null,
                    packageName = ignoredPkg,
                ),
            )
        }

        val base = AssistSheetState.defaultState()
        val withContext = AssistSheetReducer.withForegroundContext(base, webContext)
        assertEquals(webContext.pillLabel, withContext.activeContext!!.pillLabel)
        // Re-inserting identical context does not duplicate entries
        val deduplicated = AssistSheetReducer.withForegroundContext(withContext, webContext)
        assertEquals(withContext.contexts.size, deduplicated.contexts.size)
    }
}
