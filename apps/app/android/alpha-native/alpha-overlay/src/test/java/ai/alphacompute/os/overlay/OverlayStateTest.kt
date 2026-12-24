package ai.alphacompute.os.overlay

import android.content.Intent
import android.os.RemoteException
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.notifications.NotificationPrivacyFilter
import ai.alphacompute.os.overlay.ipc.AlphaOverlayAgentClient
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport
import ai.alphacompute.os.overlay.ipc.OverlayHudTransport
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
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.NotificationDigestEntry
import ai.alphacompute.os.overlay.model.NotificationPrivacyState
import ai.alphacompute.os.overlay.model.InlineApprovalRequest
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.model.OwnerComposerVisit
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import ai.alphacompute.os.overlay.model.ScreenshotAttachment
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import ai.alphacompute.os.overlay.model.StepReadbackStatus
import ai.alphacompute.os.overlay.model.TakeoverTrigger
import ai.alphacompute.os.overlay.storage.InMemoryOverlayStore
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.voice.VoiceCapturePhase
import ai.alphacompute.os.overlay.voice.VoiceCaptureReducer
import ai.alphacompute.os.overlay.voice.VoiceCaptureState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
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
 * Unit tests for Alpha OS native overlay state machines, live Binder protocol framing,
 * notification privacy filtering, and anti-slop invariants.
 */
class OverlayStateTest {

    @Test
    fun successWithACodeIsStillAReply() {
        val parsed = AlphaOverlayBrokerProtocol.parseChatResponse(
            """{"code":"OK","success":true,"error":null,"reply":{"code":"calendar","text":"Calendar checked."}}""",
        )
        assertEquals("Calendar checked.", parsed?.text)
    }

    // spec/app/assistant/reply.md, "The settled reply is the whole final answer, shown and spoken, never the acknowledgment"
    @Test
    fun aReplyThatIsOnlyAnAcknowledgementIsShownAndKept() {
        val outcome = AlphaOverlayBrokerProtocol.decodeChatOutcome("""{"fullText":"Got it."}""", 200, 1)
            as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success
        val waiting = AssistSheetState(turns = listOf(AssistTurn(id = 1, userPrompt = "Ana is my sister", receipts = emptyList(), answer = "", isPending = true)))
        val settled = AssistSheetReducer.completeSubmission(waiting, 1, outcome.reply)
        val store = OverlayReceiptStore(InMemoryOverlayStore())
        store.saveTurns(settled.turns)
        assertEquals(listOf("Got it."), store.loadTurns()?.map { it.answer })
    }

    @Test
    fun nestedCutOffProofOutranksAnOuterDiagnosticAndUntrustedEffectsNeverClaimCompletion() {
        val body = """{"error":"private diagnostic","reply":{"failureKind":"timeout","cutOffEffect":"applied"}}"""
        val failed = AlphaOverlayBrokerProtocol.decodeChatOutcome(body, 200, 1)
            as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed
        assertEquals("Done · reply cut off", failed.message)
        assertTrue(failed.receipts.isEmpty())
        assertFalse(failed.canRetry)
        val uncertain = """{"failureKind":"timeout","effectReceipts":[{"outcome":"applied"}],
            "actionResults":[{"action":"CLOCK_TIMER","data":{"text":"private diagnostic"}}]}"""
        val other = AlphaOverlayBrokerProtocol.decodeChatOutcome(uncertain, 200, 1)
            as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed
        assertEquals(AlphaOverlayBrokerProtocol.UNCONFIRMED_CHAT_MESSAGE, other.message)
        assertFalse(other.canRetry)
        assertNull(AlphaOverlayBrokerProtocol.parseChatResponse("""{"message":{"error":"private diagnostic"}}"""))
    }

    @Test
    fun interruptedReplyRetainsOnlyVerifiedReceiptsAndNeverOffersReplay() {
        val body = """{"failureKind":"timeout","cutOffEffect":"applied","reply":"private diagnostic","receipts":[
            {"id":"calendar-7","title":"Calendar","detail":"Moved","verified":true,"readbackSnapId":7},
            {"title":"private diagnostic","detail":"bad","verified":true,"readbackSnapId":"9"},
            {"title":"private diagnostic","detail":"bad","verified":true,"readbackSnapId":10.5},
            {"title":"private diagnostic","verified":"true","readbackSnapId":8},
            {"title":"private diagnostic","verified":true}
        ]}"""
        assertNull(AlphaOverlayBrokerProtocol.parseChatResponse(body))
        val failed = AlphaOverlayBrokerProtocol.decodeChatOutcome(body, 200, 1)
            as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed
        assertFalse(failed.toString().contains("private diagnostic"))
        val started = AssistSheetReducer.beginSubmission(AssistSheetState.defaultState(), "Check calendar")
            as AssistSheetReducer.Submission.Broker
        val settled = AssistSheetReducer.failSubmission(
            started.state, started.turnId, failed.message, failed.action, failed.canRetry, failed.receipts,
        )
        val turn = settled.turns.single()
        assertTrue(turn.isError)
        assertEquals("Done · reply cut off", turn.answer)
        assertEquals("calendar-7", turn.receipts.single().id)
        assertEquals(8, settled.nextSnapId)
        assertNull(AssistSheetReducer.prepareRetryTurn(settled, started.turnId))
    }

    @Test
    fun canceledMailDoesNotLeaveAQuestionOrAReplayAction() {
        val initial = AssistSheetState.defaultState()
        val started = requireNotNull(AssistSheetReducer.beginSubmission(
            initial, "Summarize this email", AssistSheetReducer.SubmissionOrigin.ReviewedEmail,
        )) as AssistSheetReducer.Submission.Broker
        val canceled = AssistSheetReducer.stopSubmission(started.state, started.state.turns.single())
        assertEquals(canceled, AssistSheetReducer.failSubmission(started.state, started.turnId, "Canceled"))
        assertEquals("Email delivery unconfirmed. Check this chat before trying again from Inbox.", canceled.composerNotice)
        assertTrue(canceled.turns.isEmpty())
        assertFalse(canceled.isSending)
        assertTrue(canceled.composerText.isEmpty())
        assertNull(AssistSheetReducer.beginSubmission(
            initial.copy(composerText = "Private question"), "Summarize", AssistSheetReducer.SubmissionOrigin.ReviewedEmail,
        ))
    }

    // spec/app/assistant/index.md, "A stopped message that may have arrived is always checked, or the owner is told to look later"
    @Test
    fun stopLeavesOneNoticeWithoutAReplyOrAnAttachmentReplayAndIgnoresLateResults() {
        val image = ScreenshotAttachment("id", "image.png", "image/png", "YQ==", "data:image/png;base64,YQ==", 1, 1, 1)
        val initial = AssistSheetState(composerText = "Share the image", attachedScreenshots = listOf(image))
        val started = AssistSheetReducer.beginSubmission(initial) as AssistSheetReducer.Submission.Broker
        val pending = started.state.turns.single()
        val stopped = AssistSheetReducer.stopSubmission(started.state, pending)
        assertEquals("Couldn’t confirm the reply stopped. Check this chat later.", stopped.composerNotice)
        assertFalse(stopped.isSending)
        assertEquals(OverlayVoiceUiPhase.IDLE, stopped.voicePhase)
        assertTrue(stopped.attachedScreenshots.isEmpty())
        assertTrue(stopped.composerText.isEmpty())
        assertEquals(pending.copy(isPending = false, isError = true), stopped.turns.single())
        assertNull(AssistSheetReducer.prepareRetryTurn(stopped, started.turnId))
        val late = AlphaOverlayBrokerProtocol.BrokerChatReply("Already finished", emptyList())
        assertEquals(stopped, AssistSheetReducer.completeSubmission(stopped, started.turnId, late))
        assertEquals(stopped, AssistSheetReducer.failSubmission(stopped, started.turnId, "Unavailable"))
        val next = AssistSheetReducer.beginSubmission(stopped, "Next") as AssistSheetReducer.Submission.Broker
        assertNull(next.state.composerNotice)
        assertEquals(next.state, AssistSheetReducer.stopSubmission(next.state, pending))
        assertEquals(next.state, AssistSheetReducer.stopSubmission(next.state, next.state.turns.last().copy()))
        assertEquals(next.state, AssistSheetReducer.completeSubmission(next.state, started.turnId, late))
        val unclear = AssistSheetReducer.failSubmission(
            next.state, next.turnId, "Check this chat later.", canRetry = false,
        )
        assertNull(AssistSheetReducer.prepareRetryTurn(unclear, next.turnId))
        assertFalse(unclear.turns.last().showErrorRecovery)
        val login = AssistSheetReducer.failSubmission(
            next.state, next.turnId, "Sign in", AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT, false,
        )
        assertTrue(login.turns.last().showErrorRecovery)
        assertNull(AssistSheetReducer.prepareRetryTurn(login, next.turnId))
        val failed = AssistSheetReducer.failSubmission(next.state, next.turnId, "Connection lost")
        assertNull(failed.composerNotice)
        assertNotNull(AssistSheetReducer.prepareRetryTurn(failed, next.turnId))
    }

    private val pauseId = "0123456789abcdef0123456789abcdef"

    private fun runningVirtualDisplayFixture(
        targetAppName: String = "Browser",
        targetPackage: String = "org.example.browser",
        maxOps: Int = 6,
        initialSnapId: Int = 10,
        virtualDisplayId: Int = PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID,
    ): PhoneUseHudState = PhoneUseHudState.idleState(brokerConnected = true).copy(
        sessionId = 1,
        targetAppName = targetAppName,
        targetPackage = targetPackage,
        surface = ExecutionSurface.VIRTUAL_DISPLAY,
        displayId = virtualDisplayId,
        activeTier = ControlLadderTier.CONTROL_BRIDGE_V2,
        lifecycle = HudLifecycleState.RUNNING,
        usedOps = 0,
        maxOps = maxOps,
        latestSnapId = initialSnapId,
    )

    @Test
    fun phoneUseHud_idleDefaultHasNoFakeSessionOrSampleDigestAndNeverSimulatesTakeover() {
        val idle = PhoneUseHudState.idleState()
        assertEquals(HudLifecycleState.IDLE, idle.lifecycle)
        assertFalse(idle.brokerConnected)
        assertFalse(idle.canStop)
        assertFalse(idle.digestLoaded)
        assertEquals("", idle.targetAppName)
        assertEquals("", idle.targetPackage)
        assertTrue(idle.steps.isEmpty())
        assertTrue(idle.digestEntries.isEmpty())
        assertEquals("Phone Use - Disconnected", idle.statusPillTitle)
        assertEquals("Alpha Core is not connected", idle.statusPillSubtitle)

        val connectedIdle = PhoneUseHudReducer.setBrokerConnected(idle, true)
        assertEquals("Phone Use - Idle", connectedIdle.statusPillTitle)
        assertEquals("No active Phone Use lease", connectedIdle.statusPillSubtitle)

        val toggleOnIdle = PhoneUseHudReducer.toggleTakeoverCard(connectedIdle)
        assertEquals(HudLifecycleState.IDLE, toggleOnIdle.lifecycle)
        assertFalse(toggleOnIdle.takeoverCardExpanded)

        val running = runningVirtualDisplayFixture()
        val toggleOnRunning = PhoneUseHudReducer.toggleTakeoverCard(running)
        assertEquals(HudLifecycleState.RUNNING, toggleOnRunning.lifecycle)
        assertEquals(TakeoverTrigger.NONE, toggleOnRunning.takeoverTrigger)
        assertFalse(toggleOnRunning.takeoverCardExpanded)

        val digestTab = PhoneUseHudReducer.selectTab(connectedIdle, HudSheetTab.NOTIFICATION_DIGEST)
        assertEquals(HudSheetTab.NOTIFICATION_DIGEST, digestTab.activeTab)
        assertTrue(digestTab.digestEntries.isEmpty())
    }

    @Test
    fun phoneUseHud_confirmsTheDrawnSheetAndSelectedTabInTheSameVisit() = runBlocking {
        var state = PhoneUseHudReducer.toggleSheetExpanded(PhoneUseHudState.idleState(brokerConnected = true))
        var supportedWindow = true
        val navigation = HudScreenNavigation(
            requestedPane = { state.navigationPane().takeIf { supportedWindow } },
            resize = { state = PhoneUseHudReducer.toggleSheetExpanded(state) },
            select = { state = PhoneUseHudReducer.selectTab(state, it) },
            onRendered = {},
        )
        val actions = ScreenActions<Any, HudScreenFrame>(navigation::describe)
        val core = Any()

        assertNull(actions.offer(core, navigation.current()))
        navigation.rendered(state.navigationPane())
        val collapsed = requireNotNull(navigation.current())
        val header = requireNotNull(actions.offer(core, collapsed))
        assertEquals("phone-use-hud-collapsed", header.layer)
        val expand = header.targets.single()
        assertEquals("Expand HUD sheet" to "button", expand.label to expand.role)
        val expanding = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(core, collapsed, expand.id, ScreenInput.Press)
        }
        assertTrue(state.sheetExpanded)
        assertFalse(expanding.isCompleted)
        assertNull(actions.offer(core, navigation.current()))
        navigation.rendered(state.navigationPane())
        assertEquals(true, expanding.await())

        val phone = requireNotNull(navigation.current())
        val offer = requireNotNull(actions.offer(core, phone))
        assertEquals("phone-use-hud", offer.view)
        assertEquals("phone-use-hud-phone", offer.layer)
        assertEquals(listOf("Digest", "Collapse HUD sheet"), offer.targets.map { it.label })
        val digest = offer.targets.first()
        assertEquals("Digest" to "button", digest.label to digest.role)
        assertEquals(false, actions.perform(Any(), phone, digest.id, ScreenInput.Press))
        assertEquals(false, actions.perform(core, phone, digest.id, ScreenInput.Fill("anything")))

        val before = state
        val press = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(core, phone, digest.id, ScreenInput.Press)
        }
        assertEquals(before.copy(activeTab = HudSheetTab.NOTIFICATION_DIGEST), state)
        assertFalse(press.isCompleted)
        assertNull(navigation.current())
        navigation.rendered(state.navigationPane())
        assertEquals(true, press.await())

        val onDigest = requireNotNull(navigation.current())
        state = state.copy(digestLoaded = true)
        navigation.rendered(state.navigationPane())
        assertEquals(onDigest, navigation.current())
        val reverse = requireNotNull(actions.offer(core, onDigest))
        assertEquals("phone-use-hud-digest", reverse.layer)
        assertEquals(listOf("Phone Use", "Collapse HUD sheet"), reverse.targets.map { it.label })
        val collapse = reverse.targets.last()
        supportedWindow = false
        assertEquals(false, actions.perform(core, navigation.current(), collapse.id, ScreenInput.Press))
        supportedWindow = true
        val expandedDigest = requireNotNull(navigation.current())
        val digestControls = requireNotNull(actions.offer(core, expandedDigest)).targets
        val collapsing = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(core, expandedDigest, digestControls.last().id, ScreenInput.Press)
        }
        assertEquals(HudSheetTab.NOTIFICATION_DIGEST, state.activeTab)
        assertFalse(state.sheetExpanded)
        assertFalse(collapsing.isCompleted)
        assertNull(navigation.current())
        navigation.rendered(state.navigationPane())
        assertEquals(true, collapsing.await())

        val stillDigest = requireNotNull(navigation.current())
        val expandDigest = requireNotNull(actions.offer(core, stillDigest)).targets.single()
        val interruptedExpand = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(core, stillDigest, expandDigest.id, ScreenInput.Press)
        }
        state = PhoneUseHudReducer.toggleSheetExpanded(state)
        navigation.current()
        state = PhoneUseHudReducer.toggleSheetExpanded(state)
        navigation.current()
        navigation.rendered(state.navigationPane())
        assertNull(interruptedExpand.await())

        state = state.copy(lifecycle = HudLifecycleState.RUNNING)
        val mounted = requireNotNull(navigation.current())
        val currentOffer = requireNotNull(actions.offer(core, mounted))
        assertEquals("phone-use-hud-digest", currentOffer.layer)
        assertEquals(false, actions.perform(core, mounted, collapse.id, ScreenInput.Press))
        val leaving = currentOffer.targets.first()
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(core, mounted, leaving.id, ScreenInput.Press)
        }
        state = PhoneUseHudReducer.triggerTakeover(state, TakeoverTrigger.PROTECTED_SCREEN)
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, state.lifecycle)
        navigation.hide()
        assertNull(interrupted.await())
        navigation.rendered(state.navigationPane())
        assertNull(actions.offer(core, navigation.current()))
        assertEquals(false, actions.perform(core, navigation.current(), leaving.id, ScreenInput.Press))
    }

    @Test
    fun phoneUseHud_executesLiveStopResumeAndDigestOverHudTransportWithoutFakeLocalResume() = runBlocking {
        var current = PhoneUseHudReducer.ownerTakeOver(
            PhoneUseHudReducer.triggerTakeover(runningVirtualDisplayFixture(initialSnapId = 10), TakeoverTrigger.SIGN_IN),
        )
        val offlineTransport = object : OverlayHudTransport {
            override suspend fun fetchControlState(timeoutMs: Long): AlphaOverlayBrokerProtocol.BrokerControlSnapshot? = null
            override suspend fun sendControlStop(reason: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable("Alpha Core is not connected.")
            override suspend fun sendControlResume(takeoverId: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable("Alpha Core is not connected. Cannot resume session.")
            override suspend fun fetchNotificationsFeed(limit: Int, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable("Alpha Core is not connected.")
        }

        PhoneUseHudReducer.executeControlStop(offlineTransport) { reduce -> current = reduce(current) }
        assertTrue(current.canStop)
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, current.lifecycle)
        assertEquals("Alpha Core is not connected.", current.actionError)

        PhoneUseHudReducer.executeControlResume(offlineTransport, pauseId) { reduce -> current = reduce(current) }
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, current.lifecycle)
        assertFalse(current.ownerInControl)
        assertEquals("Alpha Core is not connected. Cannot resume session.", current.actionError)

        val resumedSnapshot = AlphaOverlayBrokerProtocol.BrokerControlSnapshot(
            leaseActive = true,
            leaseId = 7,
            packageName = "org.example.browser",
            usedOps = 2,
            maxOps = 6,
            latestSnapId = 15,
            surface = ExecutionSurface.VIRTUAL_DISPLAY,
            displayId = 2,
            tier = ControlLadderTier.CONTROL_BRIDGE_V2,
            takeoverPaused = false,
            takeoverTrigger = TakeoverTrigger.NONE,
            needsReconcile = false,
        )
        val stoppedSnapshot = resumedSnapshot.copy(
            leaseActive = false,
            leaseRevoked = true,
            killed = true,
            surface = ExecutionSurface.FOREGROUND,
            displayId = 0,
        )
        val liveEntry = NotificationDigestEntry.redactedOtp("otp-live", "Messages", "Verification alert", "Just now")
        val liveTransport = object : OverlayHudTransport {
            override suspend fun fetchControlState(timeoutMs: Long) = resumedSnapshot
            override suspend fun sendControlStop(reason: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted(stoppedSnapshot)
            override suspend fun sendControlResume(takeoverId: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted(resumedSnapshot)
            override suspend fun fetchNotificationsFeed(limit: Int, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Loaded(listOf(liveEntry))
        }

        PhoneUseHudReducer.executeControlResume(liveTransport, pauseId, { "Browser" }) { reduce -> current = reduce(current) }
        assertEquals(HudLifecycleState.RUNNING, current.lifecycle)
        assertFalse(current.ownerInControl)
        assertNull(current.actionError)
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, current.surface)

        current = PhoneUseHudReducer.selectTab(current, HudSheetTab.NOTIFICATION_DIGEST)
        PhoneUseHudReducer.refreshNotificationsDigest(liveTransport) { reduce -> current = reduce(current) }
        assertTrue(current.digestLoaded)
        assertNull(current.digestError)
        assertEquals(1, current.digestEntries.size)
        assertTrue(current.digestEntries.single().isPrivacyRedacted)

        PhoneUseHudReducer.executeControlStop(liveTransport, resolveAppLabel = { "Browser" }) { reduce -> current = reduce(current) }
        assertEquals(HudLifecycleState.STOPPED, current.lifecycle)
        assertFalse(current.canStop)
        assertNull(current.actionError)

        var rejectedState = PhoneUseHudReducer.ownerTakeOver(
            PhoneUseHudReducer.triggerTakeover(runningVirtualDisplayFixture(initialSnapId = 10), TakeoverTrigger.SIGN_IN),
        )
        val rejectedTransport = object : OverlayHudTransport {
            override suspend fun fetchControlState(timeoutMs: Long) = resumedSnapshot.copy(
                takeoverPaused = true,
                takeoverTrigger = TakeoverTrigger.SIGN_IN,
                surface = ExecutionSurface.FOREGROUND,
                displayId = 0,
            )
            override suspend fun sendControlStop(reason: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected(500, "Stop rejected")
            override suspend fun sendControlResume(takeoverId: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected(409, "Reconcile required")
            override suspend fun fetchNotificationsFeed(limit: Int, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(503, "Inbox starting")
        }
        PhoneUseHudReducer.executeControlResume(rejectedTransport, pauseId, { "Browser" }) { reduce -> rejectedState = reduce(rejectedState) }
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, rejectedState.lifecycle)
        assertEquals("Reconcile required", rejectedState.actionError)

        // spec/app/control/overlay.md, "The agent's answer ends the stop as it says, or unknown, and the overlay asks the agent again at once"
        var shown = resumedSnapshot
        val silentStop = object : OverlayHudTransport by liveTransport {
            override suspend fun fetchControlState(timeoutMs: Long) = shown
            override suspend fun sendControlStop(reason: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable("No answer to Stop")
        }
        var unconfirmed = PhoneUseHudState.idleState(brokerConnected = true)
        val poll = suspend { PhoneUseHudReducer.refreshControlState(silentStop) { reduce -> unconfirmed = reduce(unconfirmed) } }
        poll()
        PhoneUseHudReducer.executeControlStop(silentStop) { reduce -> unconfirmed = reduce(unconfirmed) }
        poll()
        assertTrue(unconfirmed.canStop)
        assertEquals("No answer to Stop", unconfirmed.actionError)
        shown = stoppedSnapshot
        poll()
        assertNull(unconfirmed.actionError)
        PhoneUseHudReducer.refreshControlState(offlineTransport) { reduce -> unconfirmed = reduce(unconfirmed) }
        assertNotNull(unconfirmed.actionError)
        poll()
        assertNull(unconfirmed.actionError)

        var concurrentState = PhoneUseHudReducer.triggerTakeover(
            runningVirtualDisplayFixture(initialSnapId = 10),
            TakeoverTrigger.SIGN_IN,
        )
        val controlGate = CompletableDeferred<AlphaOverlayBrokerProtocol.BrokerControlSnapshot?>()
        val digestGate = CompletableDeferred<AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome>()
        val suspendedTransport = object : OverlayHudTransport {
            override suspend fun fetchControlState(timeoutMs: Long) = controlGate.await()
            override suspend fun sendControlStop(reason: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable("unused")
            override suspend fun sendControlResume(takeoverId: String, timeoutMs: Long) =
                AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable("unused")
            override suspend fun fetchNotificationsFeed(limit: Int, timeoutMs: Long) = digestGate.await()
        }

        val controlPoll = async {
            PhoneUseHudReducer.refreshControlState(suspendedTransport, { "Browser" }) { reduce ->
                concurrentState = reduce(concurrentState)
            }
        }
        val digestPoll = async {
            PhoneUseHudReducer.refreshNotificationsDigest(suspendedTransport) { reduce ->
                concurrentState = reduce(concurrentState)
            }
        }

        concurrentState = PhoneUseHudReducer.selectTab(concurrentState, HudSheetTab.NOTIFICATION_DIGEST)
        concurrentState = PhoneUseHudReducer.ownerTakeOver(concurrentState)
        concurrentState = PhoneUseHudReducer.toggleSheetExpanded(concurrentState)

        controlGate.complete(
            resumedSnapshot.copy(
                takeoverPaused = true,
                takeoverTrigger = TakeoverTrigger.SIGN_IN,
                surface = ExecutionSurface.FOREGROUND,
                displayId = 0,
                usedOps = 4,
            ),
        )
        digestGate.complete(AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Loaded(listOf(liveEntry)))
        controlPoll.await()
        digestPoll.await()

        assertEquals(HudSheetTab.NOTIFICATION_DIGEST, concurrentState.activeTab)
        assertFalse(concurrentState.ownerInControl)
        assertFalse(concurrentState.sheetExpanded)
        assertEquals(4, concurrentState.usedOps)
        assertTrue(concurrentState.digestEntries.isEmpty())
        assertFalse(concurrentState.digestLoaded)
    }

    @Test
    fun phoneUseHud_runningToReadbackVerified_enforcesStrictlyNewerReadbackSnapshot() {
        val initial = runningVirtualDisplayFixture(initialSnapId = 10, maxOps = 6)
        assertEquals(HudLifecycleState.RUNNING, initial.lifecycle)
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, initial.surface)
        assertEquals("Phone Use - VirtualDisplay", initial.statusPillTitle)
        assertEquals(PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID, initial.displayId)

        val pending = PhoneUseHudReducer.startStep(
            state = initial,
            tier = ControlLadderTier.CONTROL_BRIDGE_V2,
            summary = "Tap Check-in button",
            requiresSnapshot = true,
        )
        assertEquals(1, pending.steps.size)
        val step1 = pending.steps.single()
        assertEquals(10, step1.boundSnapId)
        assertEquals(StepReadbackStatus.PENDING, step1.status)
        assertFalse(step1.isReadbackVerified)

        val staleAttempt = PhoneUseHudReducer.verifyStepReadback(
            state = pending,
            stepId = step1.id,
            observedReadbackSnapId = 10,
        )
        assertEquals(StepReadbackStatus.BLOCKED_STALE_READBACK, staleAttempt.steps.single().status)
        assertFalse(staleAttempt.steps.single().isReadbackVerified)
        assertEquals(0, staleAttempt.usedOps)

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
        val running = runningVirtualDisplayFixture(initialSnapId = 20)
        val withPendingStep = PhoneUseHudReducer.startStep(
            state = running,
            tier = ControlLadderTier.ACCESSIBILITY,
            summary = "Tap Sign in with Passkey",
        )

        val paused = PhoneUseHudReducer.triggerTakeover(withPendingStep, TakeoverTrigger.SIGN_IN)
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, paused.lifecycle)
        assertEquals(ExecutionSurface.FOREGROUND, paused.surface)
        assertEquals(PhoneUseHudState.FOREGROUND_DISPLAY_ID, paused.displayId)
        assertTrue(paused.reconciliationRequired)
        assertTrue(paused.takeoverCardExpanded)
        assertEquals(TakeoverTrigger.SIGN_IN, paused.takeoverTrigger)
        assertEquals(StepReadbackStatus.PAUSED_FOR_TAKEOVER, paused.steps.single().status)

        val blockedSwitch = PhoneUseHudReducer.switchSurface(paused, ExecutionSurface.VIRTUAL_DISPLAY)
        assertEquals(ExecutionSurface.FOREGROUND, blockedSwitch.surface)
        val blockedStep = PhoneUseHudReducer.startStep(paused, ControlLadderTier.APP_FUNCTIONS, "Retry tap")
        assertEquals(paused.steps.size, blockedStep.steps.size)

        val ownerControlled = PhoneUseHudReducer.ownerTakeOver(paused)
        assertTrue(ownerControlled.ownerInControl)
        assertTrue(ownerControlled.reconciliationRequired)
        assertEquals(ExecutionSurface.FOREGROUND, ownerControlled.surface)

        val failedResume = PhoneUseHudReducer.reconcileAndResume(
            state = ownerControlled,
            freshSnapId = 20,
            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
        )
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, failedResume.lifecycle)
        assertTrue(failedResume.reconciliationRequired)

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
        val virtualRunning = runningVirtualDisplayFixture(initialSnapId = 5)
        assertEquals("Phone Use - VirtualDisplay", virtualRunning.statusPillTitle)

        val foregroundRunning = PhoneUseHudReducer.switchSurface(
            state = virtualRunning,
            targetSurface = ExecutionSurface.FOREGROUND,
        )
        assertEquals(ExecutionSurface.FOREGROUND, foregroundRunning.surface)
        assertEquals(PhoneUseHudState.FOREGROUND_DISPLAY_ID, foregroundRunning.displayId)
        assertEquals("Phone Use - Foreground", foregroundRunning.statusPillTitle)

        val backToVirtual = PhoneUseHudReducer.switchSurface(
            state = foregroundRunning,
            targetSurface = ExecutionSurface.VIRTUAL_DISPLAY,
            virtualDisplayId = 4,
        )
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, backToVirtual.surface)
        assertEquals(4, backToVirtual.displayId)
        assertEquals("Phone Use - VirtualDisplay", backToVirtual.statusPillTitle)

        val stopped = PhoneUseHudReducer.instantStop(backToVirtual)
        assertEquals(HudLifecycleState.STOPPED, stopped.lifecycle)
        assertEquals(ExecutionSurface.FOREGROUND, stopped.surface)
        assertEquals(PhoneUseHudState.FOREGROUND_DISPLAY_ID, stopped.displayId)
        assertFalse(stopped.canStop)
        assertFalse(stopped.takeoverCardExpanded)
        assertEquals("Phone Use - Stopped", stopped.statusPillTitle)

        val afterStopAttempt = PhoneUseHudReducer.startStep(
            state = stopped,
            tier = ControlLadderTier.CONTROL_BRIDGE_V2,
            summary = "Should not execute",
        )
        assertTrue(afterStopAttempt.steps.isEmpty())
    }

    @Test
    fun phoneUseHud_boundedLeaseStopsAcceptingOpsAtLimit() {
        var state = runningVirtualDisplayFixture(maxOps = 1, initialSnapId = 1)
        state = PhoneUseHudReducer.startStep(state, ControlLadderTier.APP_FUNCTIONS, "Open alarm")
        state = PhoneUseHudReducer.verifyStepReadback(state, stepId = 1, observedReadbackSnapId = 2)
        assertEquals(1, state.usedOps)

        val exhausted = PhoneUseHudReducer.startStep(state, ControlLadderTier.APP_FUNCTIONS, "Extra step")
        assertEquals(1, exhausted.steps.size)
    }

    @Test
    fun antiSlopInvariants_zeroSuggestionChipsAndZeroCannedAcks() {
        assertFalse(AntiSlopPolicy.SUGGESTION_CHIPS_ALLOWED)
        assertFalse(AntiSlopPolicy.COMPOSER_STATUS_CLUTTER_ALLOWED)

        assertTrue(AntiSlopPolicy.containsCannedAck("On it."))
        assertTrue(AntiSlopPolicy.containsCannedAck("One sec. Checking your Wi-Fi now."))
        assertTrue(AntiSlopPolicy.containsCannedAck("Working on it!"))
        assertFalse(AntiSlopPolicy.containsCannedAck("Wi-Fi disabled and verified."))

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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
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

        val rem = ActiveAppContext("Reminders", "ai.alphacompute.reminders", "Reminders", 0, false)
        val previous = AssistSheetReducer.withForegroundContext(settled, rem)
        val request = previous.copy(composerText = "  Please describe the screen!  ")
        val typed = AssistSheetReducer.executeChatTurn(request, liveTransport)
        assertEquals("", typed.composerText)
        assertEquals(rem, typed.activeContext)
        val restarted = AssistSheetReducer.incomingContext(
            typed,
            null,
            AlphaAssistSheetActivity.isNewAssistLaunch(AlphaAssistSheetActivity.ACTION_TEXT_ASK),
        )
        assertNull(restarted.activeContext)
        val spoken = AssistSheetReducer.executeChatTurn(restarted, liveTransport, "What do you see?")
        assertEquals(listOf("Please describe the screen!", "What do you see?"), spoken.turns.filter { it.isLocal }.map { it.userPrompt })
        assertTrue(spoken.turns.filter { it.isLocal }.all { !it.isPending && it.receipts.isEmpty() && it.answer.contains("couldn’t see") })
        val followUp = AssistSheetReducer.executeChatTurn(spoken, liveTransport, "Scroll down — what else is on this screen?")
        assertTrue(followUp.turns.last().let { it.isLocal && !it.isPending && it.receipts.isEmpty() && it.answer.contains("couldn’t see") })
        assertTrue(followUp.turns.last().answer.startsWith("I haven’t scrolled. "))
        assertEquals(1, sentPrompts.size)

        val stagedRead = AssistSheetReducer.beginSubmission(prepared, "Look at my screen", AssistSheetReducer.SubmissionOrigin.Launch)
            as AssistSheetReducer.Submission.Local
        assertEquals(prepared.composerText, stagedRead.state.composerText)
        assertEquals(prepared.sharedAttachments, stagedRead.state.sharedAttachments)
        assertEquals(prepared.activeContext, AssistSheetReducer.incomingContext(prepared, null, newLaunch = false).activeContext)
        AssistSheetReducer.executeChatTurn(prepared, liveTransport, "Describe the screen")
        assertEquals(prepared.sharedAttachments, sentAttachments.last())

        val ordinary = AssistSheetReducer.executeChatTurn(spoken, liveTransport, "Describe the screen door in the story")
        assertEquals(listOf("Describe the screen", "Describe the screen door in the story"), sentPrompts.takeLast(2))
        val localStore = OverlayReceiptStore(InMemoryOverlayStore())
        localStore.saveTurns(ordinary.turns)
        assertEquals("Next", AssistSheetReducer.formatPromptWithHistory(ordinary.turns.filter { it.isLocal }, "Next"))
        assertEquals(listOf(turn.userPrompt, "Describe the screen door in the story"), localStore.loadTurns()?.map { it.userPrompt })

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

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun assistSheet_ownsLocalDraftFillForOneForegroundEdit() {
        val base = AssistSheetState.defaultState().copy(sharedAttachments = listOf("content://fixture/owner-share"))
        val visit = OwnerComposerVisit()
        val literal = "  The \"exact\" draft.  "
        val command = "Fill Message Alpha with $literal"
        val imported = AssistSheetReducer.updateComposer(base, command)
        val retained = OwnerComposerVisit.Submission.KeepDraft(imported)
        assertEquals(retained, visit.submit(imported) { true })
        assertEquals(retained, visit.submit(visit.edit(base, command)) { false })
        assertEquals(retained, visit.submit(imported) { true })

        val edited = visit.edit(base, command)
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(base.copy(composerText = literal)), visit.submit(edited) { true })
        assertEquals(retained, visit.submit(edited) { true })

        val polite = visit.edit(base, "  Please fill Message Alpha with $literal")
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(base.copy(composerText = literal)), visit.submit(polite) { true })
        val scoped = "Fill Message Alpha on the Ask Alpha sheet with private draft"
        val local = visit.edit(base, scoped)
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(base.copy(composerText = "private draft")), visit.submit(local) { true })
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(local), visit.submit(local) { true })
        for (blocked in listOf(
            base.copy(seeScreenEnabled = false),
            base.copy(isSending = true),
            base.copy(voicePhase = OverlayVoiceUiPhase.PAUSED),
            base.copy(pendingApproval = InlineApprovalRequest("request", "Review", "Waiting for the owner")),
            base.copy(attachSheetOpen = true),
        )) {
            val held = visit.edit(blocked, scoped)
            assertEquals(OwnerComposerVisit.Submission.KeepDraft(held), visit.submit(held) { true })
        }
        val unrelated = visit.edit(base, "Please fill Message Alpha without sending anything")
        assertEquals(OwnerComposerVisit.Submission.Send, visit.submit(unrelated) { error("No fill delimiter") })

        for (invalid in listOf(
            "Fill Message Alpha with", "Fill Message Alpha with missing\nline", "Fill Message Alpha with\twrong separator",
            "Please fill Message Alpha with: private draft", "Fill Message Alpha with—private", "Fill Message Alpha with\u00A0private",
            "Fill Message Alpha on the Ask Alpha sheet with", "Please fill Message Alpha on the Ask Alpha sheet with: private draft",
            "Fill Message Alpha on the Ask Alpha sheet with private\nwords",
        )) {
            val invalidEdit = visit.edit(base, invalid)
            assertEquals(OwnerComposerVisit.Submission.KeepDraft(invalidEdit), visit.submit(invalidEdit) { true })
        }
        val retired = visit.edit(base, command)
        visit.retire()
        assertEquals(retained, visit.submit(retired) { true })
        val ordinary = visit.edit(base, "Summarize this attachment")
        assertEquals(OwnerComposerVisit.Submission.Send, visit.submit(ordinary) { error("Ordinary sends use the existing path") })
    }

    private val choiceTurn = AssistTurn(
        id = 17, userPrompt = "Find a park", receipts = emptyList(),
        answer = "Use GPS?\n[CHOICE:maps-share id=g1]\nYes share=Yes\nNo=Cancel\n[/CHOICE]",
    )

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun aScreenCommandInAChoiceCannotSpendTheQuestionOrConsumeALocalTurn() {
        val questions = SheetQuestions()
        val session = draftSession()
        val window = Any()
        for (command in listOf(
            "Describe the screen", "What do you see?", "Please click Next", "Fill Message Alpha with text",
            "Fill Message Alpha with  private draft", "Please fill Message Alpha on the Ask Alpha sheet with  private draft",
            "Fill Message Alpha on the Ask Alpha sheet with: private draft", "Fill Message Alpha with\tprivate draft",
        )) {
            val turn = choiceTurn.copy(answer = choiceTurn.answer.replace("Yes share=Yes", "$command=Skip"))
            val state = AssistSheetState(turns = listOf(turn), brokerConnected = true)
            val offer = requireNotNull(questions.offer(session, "room", window, state))
            assertNull(offer.take(session, "room", window, state, turn, "maps-share/g1", 0))
            assertTrue(offer.available("maps-share/g1"))
        }
        val state = AssistSheetState(turns = listOf(choiceTurn), brokerConnected = true)
        val offer = requireNotNull(questions.offer(session, "room", window, state))
        assertEquals("Yes share", offer.take(session, "room", window, state, choiceTurn, "maps-share/g1", 0)?.value)
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun choicesCannotConsumeDraftsAttachmentsReviewsOrVoiceEvenAfterTheButtonWasDrawn() {
        val questions = SheetQuestions()
        val session = draftSession()
        val window = Any()
        val state = AssistSheetState(turns = listOf(choiceTurn), brokerConnected = true)
        val offer = requireNotNull(questions.offer(session, "room", window, state))
        val image = ScreenshotAttachment("id", "image.png", "image/png", "YQ==", "data:image/png;base64,YQ==", 1, 1, 1)
        val busy = listOf(
            state.copy(composerText = "Private draft"),
            state.copy(composerText = " "),
            state.copy(attachedScreenshots = listOf(image)),
            state.copy(sharedAttachments = listOf("attachment")),
            state.copy(replyQuoteText = "quote"),
            state.copy(editingTurnId = choiceTurn.id),
            state.copy(attachSheetOpen = true),
            state.copy(pendingApproval = InlineApprovalRequest("a", "Ask", "Review")),
            state.copy(isVoiceListening = true),
            state.copy(readingAloudTurnId = choiceTurn.id),
            state.copy(voicePartialTranscript = "partial"),
            state.copy(selectedActionMessageKey = "a:17"),
            state.copy(isSending = true),
            state.copy(brokerConnected = false),
            state.copy(turns = listOf(choiceTurn.copy(id = 13, isPending = true), choiceTurn)),
        ) + OverlayVoiceUiPhase.entries.filter { it != OverlayVoiceUiPhase.IDLE }.map { state.copy(voicePhase = it) }
        for (changed in busy) {
            assertNull(questions.offer(session, "room", window, changed))
            assertNull(offer.take(session, "room", window, changed, choiceTurn, "maps-share/g1", 1))
        }
        assertEquals("No", offer.take(session, "room", window, state, choiceTurn, "maps-share/g1", 1)?.value)
    }

    @Test
    fun choicesBelongToTheLatestExactMessageInTheCurrentForegroundConversationOnly() {
        val questions = SheetQuestions()
        val session = draftSession()
        val window = Any()
        val state = AssistSheetState(turns = listOf(choiceTurn), brokerConnected = true)
        val offer = requireNotNull(questions.offer(session, "room", window, state))
        assertNull(questions.offer(null, "room", window, state))
        assertNull(questions.offer(session, null, window, state))
        assertNull(questions.offer(session, "room", null, state))
        for (other in listOf(draftSession(), draftSession(epoch = 2), draftSession(scope = "c"))) {
            assertNull(offer.take(other, "room", window, state, choiceTurn, "maps-share/g1", 0))
        }
        assertNull(offer.take(session, "another", window, state, choiceTurn, "maps-share/g1", 0))
        assertNull(offer.take(session, "room", Any(), state, choiceTurn, "maps-share/g1", 0))
        assertNull(offer.take(session, "room", null, state, choiceTurn, "maps-share/g1", 0))
        assertNull(offer.take(session, "room", window, state.copy(conversationVisit = 1), choiceTurn, "maps-share/g1", 0))
        assertNull(offer.take(session, "room", window, state, choiceTurn.copy(), "maps-share/g1", 0))
        assertNull(offer.take(session, "room", window, state, choiceTurn, "other", 0))
        assertNull(offer.take(session, "room", window, state, choiceTurn, "maps-share/g1", 2))
        val newer = state.copy(turns = listOf(choiceTurn, choiceTurn.copy(id = 18)))
        assertNull(offer.take(session, "room", window, newer, choiceTurn, "maps-share/g1", 0))
        for (turn in listOf(choiceTurn.copy(isError = true), choiceTurn.copy(isLocal = true), choiceTurn.copy(isPending = true))) {
            assertNull(questions.offer(session, "room", window, state.copy(turns = listOf(turn))))
        }
        for (text in listOf(choiceTurn.answer + choiceTurn.answer, choiceTurn.answer.replace("Cancel", "Yes"))) {
            val ambiguous = choiceTurn.copy(answer = text)
            val changed = state.copy(turns = listOf(ambiguous))
            assertNull(questions.offer(session, "room", window, changed)?.take(session, "room", window, changed, ambiguous, "maps-share/g1", 0))
        }
        assertTrue(offer.available("maps-share/g1"))
    }

    @Test
    fun onlyDefiniteRefusalReturnsAQuestionAndEvenAReopenedSheetCannotReplayIt() {
        val questions = SheetQuestions()
        val session = draftSession()
        val state = AssistSheetState(turns = listOf(choiceTurn), brokerConnected = true)
        fun take(owner: ResidentSession, index: Int): SheetQuestions.Answer? {
            val window = Any()
            return questions.offer(owner, "room", window, state)?.take(owner, "room", window, state, choiceTurn, "maps-share/g1", index)
        }
        val refused = requireNotNull(take(session, 1))
        assertNull(take(session, 0))
        val unavailable = AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable("Disconnected")
        assertTrue(refused.returnIfUnsent(unavailable))
        val uncertain = requireNotNull(take(session, 0))
        assertFalse(refused.returnIfUnsent(unavailable))
        assertFalse(uncertain.returnIfUnsent(AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(0, "Unknown", canRetry = false)))
        assertFalse(uncertain.returnIfUnsent(unavailable))
        assertNull(take(draftSession(), 0))
        val other = draftSession(scope = "c")
        val accepted = requireNotNull(take(other, 0))
        assertFalse(accepted.returnIfUnsent(AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(
            AlphaOverlayBrokerProtocol.BrokerChatReply("OK", emptyList()),
        )))
        assertNull(take(other, 1))
    }

    private fun draftSession(scope: String = "a", visit: String? = "b", epoch: Int = 1) =
        requireNotNull(ResidentSession.read(JSONObject().put("state", "running").put("epoch", epoch)
            .put("ownerScope", scope.repeat(64)).put("assistantDraftVisit", visit?.repeat(64)).toString()))

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun rebindRecoversOnlyTypedTextWithoutRestoringFillAuthority() {
        val visit = OwnerComposerVisit()
        val empty = AssistSheetState()
        val first = draftSession()
        val command = "Fill Message Alpha with private words  "
        val edited = visit.edit(visit.edit(empty, "F", first, "room"), command, first, "room")
        visit.disconnect(edited, idle = true)
        val restored = visit.reconnect(empty, draftSession(epoch = 2), "room")
        assertEquals(empty.copy(composerText = command), restored)
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(restored), visit.submit(restored) { true })
        visit.disconnect(restored, idle = true)
        assertEquals(restored, visit.reconnect(empty, draftSession(epoch = 3), "room"))
    }

    @Test
    fun restoredAndHistoricalLaunchesCannotReplaySharesOrPrompts() {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        assertTrue(AlphaAssistSheetActivity.shouldConsumeLaunch(flags))
        assertFalse(AlphaAssistSheetActivity.shouldConsumeLaunch(flags, restored = true))
        val history = flags or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertFalse(AlphaAssistSheetActivity.shouldConsumeLaunch(history))
        assertFalse(AlphaAssistSheetActivity.shouldConsumeLaunch(history, restored = true))
    }

    @Test
    fun selfSharesCannotReplaceAnOwnerDraftWaitingForReconnection() {
        val empty = AssistSheetState()
        val visit = OwnerComposerVisit()
        val edited = visit.edit(empty, "Private draft", draftSession(), "room")
        visit.disconnect(edited, idle = true)
        val other = "com.android.settings"
        val aliases = listOf(
            Triple("ai.alphacompute.native.assistant", other, other),
            Triple(other, " ai.alphacompute.os.overlay ", other),
            Triple(other, other, "ai.alphacompute.native.assistant"),
        )
        val actions = listOf(
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT,
            Intent.ACTION_ASSIST, AlphaAssistSheetActivity.ACTION_ASK_ALPHA, AlphaAssistSheetActivity.ACTION_TEXT_ASK,
        )
        val streams = listOf("content://media/external/images/media/99")
        for (action in actions) {
            for ((source, alternate, assist) in aliases) {
                val blocked = requireNotNull(ScreenshotAttachmentCodec.parseIncomingIntent(
                    action, "image/png", "Private title", "Private caption", streams,
                    sourcePackage = source, alternateSourcePackage = alternate, assistPackage = assist,
                    trustedPrompt = "Private prompt",
                ))
                assertTrue(blocked.blockedSelfCapture)
                assertTrue(blocked.allAttachmentUris.isEmpty())
                assertEquals("", blocked.draftText)
                assertNull(blocked.suggestedDisplayName)
                assertFalse(OwnerComposerVisit().beginShare(blocked, hasStreams = true))
                assertFalse(visit.beginShare(blocked, hasStreams = true))
            }
        }
        val textOnly = requireNotNull(ScreenshotAttachmentCodec.parseIncomingIntent(
            Intent.ACTION_SEND, "text/plain", null, "Caption", emptyList(), assistPackage = "ai.alphacompute.os.overlay",
        ))
        val fresh = OwnerComposerVisit()
        assertFalse(fresh.beginShare(textOnly, hasStreams = false))
        assertFalse(fresh.beginShare(null, hasStreams = true))
        val invalid = ScreenshotAttachmentCodec.parseIncomingIntent(
            Intent.ACTION_SEND, "image/png", null, "Caption", listOf("file:///missing.png"),
        )
        assertFalse(fresh.beginShare(invalid, hasStreams = true))
        val allowed = requireNotNull(ScreenshotAttachmentCodec.parseIncomingIntent(
            Intent.ACTION_SEND, "text/plain", null, "Review", emptyList(), assistPackage = other,
        ))
        assertTrue(fresh.beginShare(allowed, hasStreams = false))
        val image = ScreenshotAttachmentCodec.parseIncomingIntent(
            Intent.ACTION_SEND, "image/png", null, "Review", streams, sourcePackage = other,
        )
        assertTrue(fresh.beginShare(image, hasStreams = true))
        assertFalse(visit.beginShare(allowed, hasStreams = false))
        assertEquals(edited, visit.reconnect(empty, draftSession(epoch = 2), "room"))
    }

    @Test
    fun aDepartureOrAnyUnverifiedEditRetiresTheWaitingText() {
        val visit = OwnerComposerVisit()
        val empty = AssistSheetState()
        val first = draftSession()
        val next = draftSession(epoch = 2)
        fun disconnect() = visit.disconnect(visit.edit(empty, "private", first, "room"), idle = true)
        disconnect()
        visit.leaveForeground(connected = false)
        assertEquals(empty, visit.reconnect(empty, next, "room"))
        disconnect()
        val unverified = visit.edit(empty, "unknown")
        assertEquals(empty, visit.reconnect(unverified, next, "room"))
        disconnect()
        val erased = visit.edit(visit.edit(empty, "other"), "")
        assertEquals(empty, visit.reconnect(erased, next, "room"))
        disconnect()
        val locked = visit.edit(empty, "offline")
        visit.leaveForeground(connected = false)
        assertEquals(empty, visit.reconnect(locked, next, "room"))
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun mismatchRetiresDraftEvenIfTheOriginalOwnerAndChatReturn() {
        val empty = AssistSheetState()
        val first = draftSession()
        for ((session, room) in listOf(
            draftSession(scope = "c") to "room", draftSession(visit = "d") to "room",
            draftSession(visit = null) to "room", draftSession() to null, draftSession() to "Room",
        )) {
            val visit = OwnerComposerVisit()
            visit.disconnect(visit.edit(empty, "private", first, "room"), idle = true)
            assertEquals(empty, visit.reconnect(empty, session, room))
            assertEquals(empty, visit.reconnect(empty, first, "room"))
        }
    }

    @Test
    fun rebindNeverAdoptsAnUnverifiedOrBusyEditor() {
        val empty = AssistSheetState()
        val session = draftSession()
        val visit = OwnerComposerVisit()
        fun refused(state: AssistSheetState, idle: Boolean = true) {
            visit.disconnect(state, idle)
            assertEquals(empty, visit.reconnect(empty, session, "room"))
        }
        fun edit() = visit.edit(empty, "private", session, "room")
        assertEquals(empty, visit.reconnect(visit.edit(empty, "unknown"), session, "room"))
        refused(visit.edit(empty, "unbound", session, null))
        refused(visit.edit(empty, "unsigned", draftSession(visit = null), "room"))
        refused(visit.edit(empty.copy(composerText = "shared"), "shared edit", session, "room"))
        refused(edit(), idle = false)
        refused(edit().copy(isSending = true))
        refused(visit.edit(edit(), "", session, "room"))
        refused(edit().copy(turns = listOf(AssistTurn(1, "sent", emptyList(), "", isPending = true))))
        refused(edit().copy(replyQuoteText = "quoted"))
        refused(edit().copy(editingTurnId = 1))
        refused(edit().copy(sharedAttachments = listOf("content://private")))
        refused(edit().copy(isVoiceListening = true))
        refused(edit().copy(composerText = "replaced"))
        val sent = edit()
        visit.discardDraft()
        refused(sent)
        visit.disconnect(edit(), idle = true)
        val incoming = empty.copy(composerText = "incoming")
        assertEquals(incoming, visit.reconnect(incoming, session, "room"))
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
        val chatFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            conversationId = "selected",
            callId = "call-chat-1",
            prompt = "Summarize this page",
            activeContext = ctx,
            sharedAttachments = listOf("content://docs/report.pdf"),
        )
        assertEquals("POST", chatFrame.method)
        assertEquals("/api/conversations/selected/messages", chatFrame.path)
        val body = JSONObject(chatFrame.bodyUtf8)
        assertEquals("Summarize this page", body.getString("text"))
        val metadata = body.getJSONObject("metadata")
        assertEquals("os-overlay", metadata.getString("source"))
        assertEquals("org.mozilla.firefox", metadata.getString("contextPackage"))
        assertEquals("content://docs/report.pdf", metadata.getJSONArray("attachments").getString(0))

        val parsed = AlphaOverlayBrokerProtocol.parseChatResponse(
            """{"reply":"One sec - Ready.","toolTitle":"Direct OS - Audio","toolSummary":"Muted media","executionTier":"Direct OS","readbackSnapId":9}""",
            nextSnapId = 3,
        )
        assertNotNull(parsed)
        assertEquals("Ready.", parsed!!.text)
        assertEquals(1, parsed.receipts.size)
        assertEquals(9, parsed.receipts.single().readbackSnapId)
        assertFalse(parsed.receipts.single().verified)
        val mixed = requireNotNull(AlphaOverlayBrokerProtocol.parseChatResponse(
            """{"reply":"Receipts","receipts":[{"title":"Unknown","verified":"true","readbackSnapId":1},
                {"title":"Missing readback","verified":true},{"title":"Confirmed","verified":true,"readbackSnapId":2}]}""",
        ))
        assertEquals(listOf(false, false, true), mixed.receipts.map { it.verified })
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
    fun notificationDigest_preservesPrivacyRedactionMarkerAndScreensLiveFeedThroughPrivacyFilter() {
        val redacted = NotificationDigestEntry.redactedOtp(
            id = "otp-test",
            appName = "Messages",
            senderTitle = "Verification alert",
            timestampLabel = "Now",
        )
        assertTrue(redacted.isPrivacyRedacted)
        assertFalse(redacted.sentToCloud)
        assertEquals(DigestBundle.SECURITY_REDACTED, redacted.bundle)
        assertEquals(NotificationPrivacyState.REDACTED_OTP_LOCAL_ONLY, redacted.privacyState)
        assertEquals(AntiSlopPolicy.REDACTED_OTP_BADGE, redacted.privacyState.badgeLabel)
        assertFalse(AntiSlopPolicy.containsPotentialOtpCode(redacted.summaryText))

        val nowMs = 1_765_000_000_000L
        val feedJson = """
            {
              "serviceStatus": "ready",
              "nativeEpoch": "550e8400-e29b-41d4-a716-446655440000",
              "throughSequence": 9,
              "nextSequence": 9,
              "complete": true,
              "notifications": [
                {
                  "id": "n-otp-1",
                  "title": "Code 482910",
                  "body": "Your\u200bverification\u200bcode\u200bis\u200b482910. Do not share this code.",
                  "category": "message",
                  "priority": "high",
                  "packageName": "com.example.sms",
                  "appName": "Messages",
                  "createdAt": ${nowMs - 30_000L},
                  "readAt": null
                },
                {
                  "id": "n-cred-1",
                  "title": "Vault unlock",
                  "body": "Autofill ready",
                  "category": "general",
                  "priority": "normal",
                  "packageName": "com.onepassword.android",
                  "appName": "1Password",
                  "createdAt": ${nowMs - 60_000L},
                  "readAt": null
                },
                {
                  "id": "n-cred-appname",
                  "title": "Action required",
                  "body": "Tap to continue",
                  "category": "general",
                  "priority": "normal",
                  "appName": "Pass\u200bword reset",
                  "createdAt": ${nowMs - 90_000L},
                  "readAt": null
                },
                {
                  "id": "n-fin-1",
                  "title": "Card alert",
                  "body": "Suspicious charge of ${'$'}149.00 on credit card ending in 4242",
                  "category": "general",
                  "priority": "high",
                  "packageName": "com.chase.sig.android",
                  "appName": "Chase",
                  "createdAt": ${nowMs - 120_000L},
                  "readAt": null
                },
                {
                  "id": "n-chat-1",
                  "title": "Standup",
                  "body": "Moving standup to 10:30 AM.",
                  "category": "message",
                  "priority": "normal",
                  "groupKey": "team-standup",
                  "appName": "Slack",
                  "createdAt": ${nowMs - 300_000L},
                  "readAt": null
                },
                {
                  "id": "n-chat-2",
                  "title": "Standup",
                  "body": "On it. Agenda doc is posted.",
                  "category": "message",
                  "priority": "normal",
                  "groupKey": "team-standup",
                  "appName": "Slack",
                  "createdAt": ${nowMs - 240_000L},
                  "readAt": null
                },
                {
                  "id": "n-read",
                  "title": "Already read",
                  "body": "Should be skipped",
                  "category": "reminder",
                  "priority": "normal",
                  "createdAt": ${nowMs - 180_000L},
                  "readAt": ${nowMs - 10_000L}
                },
                {
                  "id": "n-expired",
                  "title": "Expired alert",
                  "body": "Should be skipped",
                  "category": "reminder",
                  "priority": "normal",
                  "createdAt": ${nowMs - 600_000L},
                  "expiresAt": ${nowMs - 1_000L},
                  "readAt": null
                },
                {
                  "id": "n-opted-out",
                  "title": "Muted app",
                  "body": "Should be skipped",
                  "category": "message",
                  "priority": "normal",
                  "packageName": "com.example.muted",
                  "appName": "Muted",
                  "createdAt": ${nowMs - 150_000L},
                  "readAt": null
                }
              ]
            }
        """.trimIndent()

        val entries = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = feedJson,
            nowMs = nowMs,
            deviceLocked = false,
            userUnlocked = true,
            optedOutPackages = setOf("com.example.muted"),
        )
        assertNotNull(entries)
        assertEquals(5, entries!!.size)

        val otpEntry = entries.first { it.id == "n-otp-1" }
        assertTrue(otpEntry.isPrivacyRedacted)
        assertEquals(NotificationPrivacyState.REDACTED_OTP_LOCAL_ONLY, otpEntry.privacyState)
        assertEquals(DigestBundle.SECURITY_REDACTED, otpEntry.bundle)
        assertFalse(AntiSlopPolicy.containsPotentialOtpCode(otpEntry.threadTitle))
        assertFalse(AntiSlopPolicy.containsPotentialOtpCode(otpEntry.summaryText))
        assertFalse(otpEntry.sentToCloud)

        val credPkgEntry = entries.first { it.id == "n-cred-1" }
        assertEquals(NotificationPrivacyState.REDACTED_CREDENTIAL_LOCAL_ONLY, credPkgEntry.privacyState)
        assertEquals(NotificationDigestEntry.REDACTED_CREDENTIAL_SUMMARY, credPkgEntry.summaryText)

        val credAppNameEntry = entries.first { it.id == "n-cred-appname" }
        assertEquals(NotificationPrivacyState.REDACTED_CREDENTIAL_LOCAL_ONLY, credAppNameEntry.privacyState)
        assertEquals("Protected app", credAppNameEntry.appName)

        val finEntry = entries.first { it.id == "n-fin-1" }
        assertEquals(NotificationPrivacyState.REDACTED_FINANCIAL_LOCAL_ONLY, finEntry.privacyState)
        assertEquals(NotificationDigestEntry.REDACTED_FINANCIAL_SUMMARY, finEntry.summaryText)
        assertFalse(finEntry.summaryText.contains("4242"))

        val groupedChat = entries.first { it.appName == "Slack" }
        assertFalse(groupedChat.isPrivacyRedacted)
        assertEquals(DigestBundle.CONVERSATIONS, groupedChat.bundle)
        assertEquals(2, groupedChat.messageCount)
        assertEquals("Agenda doc is posted.", groupedChat.summaryText)
        assertEquals("4m", groupedChat.timestampLabel)
        assertFalse(groupedChat.sentToCloud)

        entries.forEach { entry ->
            assertFalse(entry.sentToCloud)
            assertNotEquals("", entry.summaryText.trim())
        }

        val lockedJson = """
            {
              "serviceStatus": "ready",
              "notifications": [
                {
                  "id": "n-priv-1",
                  "title": "Private sender",
                  "body": "Meet me at the front door",
                  "category": "message",
                  "visibility": ${NotificationPrivacyFilter.VISIBILITY_PRIVATE},
                  "appName": "Messages",
                  "createdAt": ${nowMs - 10_000L},
                  "readAt": null
                }
              ]
            }
        """.trimIndent()
        val lockedEntries = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = lockedJson,
            nowMs = nowMs,
            deviceLocked = true,
            userUnlocked = true,
        )
        assertNotNull(lockedEntries)
        assertEquals(1, lockedEntries!!.size)
        assertEquals(NotificationPrivacyState.REDACTED_LOCKSCREEN_PRIVATE, lockedEntries.single().privacyState)
        assertFalse(lockedEntries.single().threadTitle.contains("Private sender"))
        assertFalse(lockedEntries.single().summaryText.contains("front door"))

        val omittedVisibilityJson = """
            {
              "serviceStatus": "ready",
              "notifications": [
                {
                  "id": "n-default-vis",
                  "title": "Team sync",
                  "body": "Notes posted in channel",
                  "category": "message",
                  "appName": "Messages",
                  "createdAt": ${nowMs - 10_000L},
                  "readAt": null
                }
              ]
            }
        """.trimIndent()
        val omittedLocked = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = omittedVisibilityJson,
            nowMs = nowMs,
            deviceLocked = true,
            userUnlocked = true,
        )
        assertNotNull(omittedLocked)
        assertEquals(1, omittedLocked!!.size)
        assertEquals(NotificationPrivacyState.REDACTED_LOCKSCREEN_PRIVATE, omittedLocked.single().privacyState)
        assertFalse(omittedLocked.single().threadTitle.contains("Team sync"))
        assertFalse(omittedLocked.single().summaryText.contains("channel"))

        val omittedUnlocked = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = omittedVisibilityJson,
            nowMs = nowMs,
            deviceLocked = false,
            userUnlocked = true,
        )
        assertNotNull(omittedUnlocked)
        assertEquals(1, omittedUnlocked!!.size)
        assertEquals(NotificationPrivacyState.ON_DEVICE_SUMMARY, omittedUnlocked.single().privacyState)
        assertEquals("Team sync", omittedUnlocked.single().threadTitle)
        assertEquals("Notes posted in channel", omittedUnlocked.single().summaryText)

        val publicLockedJson = """
            {
              "serviceStatus": "ready",
              "notifications": [
                {
                  "id": "n-public-vis",
                  "title": "Weather",
                  "body": "Clear skies tonight",
                  "category": "general",
                  "visibility": ${NotificationPrivacyFilter.VISIBILITY_PUBLIC},
                  "appName": "Weather",
                  "createdAt": ${nowMs - 10_000L},
                  "readAt": null
                }
              ]
            }
        """.trimIndent()
        val publicLocked = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = publicLockedJson,
            nowMs = nowMs,
            deviceLocked = true,
            userUnlocked = true,
        )
        assertNotNull(publicLocked)
        assertEquals(1, publicLocked!!.size)
        assertEquals(NotificationPrivacyState.ON_DEVICE_SUMMARY, publicLocked.single().privacyState)
        assertEquals("Clear skies tonight", publicLocked.single().summaryText)

        assertNull(
            AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
                """{"serviceStatus":"starting","notifications":[]}""",
                nowMs = nowMs,
            ),
        )
        val emptyReady = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            """{"serviceStatus":"ready","notifications":[]}""",
            nowMs = nowMs,
        )
        assertNotNull(emptyReady)
        assertTrue(emptyReady!!.isEmpty())

        val loadedHud = PhoneUseHudReducer.applyNotificationsFeedOutcome(
            PhoneUseHudState.idleState(brokerConnected = true),
            AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Loaded(entries),
        )
        assertTrue(loadedHud.digestLoaded)
        assertNull(loadedHud.digestError)
        assertEquals(5, loadedHud.digestEntries.size)

        val failedHud = PhoneUseHudReducer.applyNotificationsFeedOutcome(
            loadedHud,
            AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(503, "Notification inbox is starting up."),
        )
        assertFalse(failedHud.digestLoaded)
        assertTrue(failedHud.digestEntries.isEmpty())
        assertEquals("Notification inbox is starting up.", failedHud.digestError)

        val disconnectedHud = PhoneUseHudReducer.setBrokerConnected(loadedHud, false)
        assertFalse(disconnectedHud.brokerConnected)
        assertFalse(disconnectedHud.digestLoaded)
        assertTrue(disconnectedHud.digestEntries.isEmpty())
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
    fun quickSettingsTile_opensTheStandaloneSheetOnlyWhenCoreCannotOpen() = runBlocking {
        val opened = mutableListOf<String>()
        val openStandalone: () -> Unit = { opened += "standalone" }

        openQuickSettingsAssist(openCore = {
            opened += "core"
            true
        }, openStandalone)
        openQuickSettingsAssist(openCore = { throw RemoteException() }, openStandalone)
        openQuickSettingsAssist(openCore = { false }, openStandalone)
        openQuickSettingsAssist(openCore = { throw SecurityException() }, openStandalone)
        async(start = CoroutineStart.UNDISPATCHED) {
            openQuickSettingsAssist(openCore = { awaitCancellation() }, openStandalone)
        }.cancelAndJoin()

        assertEquals(listOf("core", "standalone", "standalone"), opened)
    }

    @Test
    fun binderProtocol_controlStateResumeStopAndNotificationsFeedFraming() {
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

        val resumeFrame = AlphaOverlayBrokerProtocol.buildControlResumeRequest("call-resume-1", pauseId)
        assertEquals("POST", resumeFrame.method)
        assertEquals("/api/alpha/control/lease", resumeFrame.path)
        assertEquals("{\"resumeTakeover\":true,\"takeoverId\":\"$pauseId\"}", resumeFrame.bodyUtf8)

        val notifFrame = AlphaOverlayBrokerProtocol.buildNotificationsFeedRequest("call-notif-1")
        assertEquals("GET", notifFrame.method)
        assertEquals(
            "/api/notifications?nativeTransport=true&afterSequence=0&limit=32",
            notifFrame.path,
        )
        assertNull(notifFrame.inlineBody)

        val inactivePayload = """
            {
              "tier": "TierNone",
              "killed": false,
              "needsReconcile": false,
              "takeover": "TakeoverNone",
              "lastReadbackSnapId": 0,
              "lease": {
                "leaseId": 0,
                "status": "LeaseInactive",
                "packageName": "",
                "usedOps": 0,
                "maxOps": 0,
                "mode": "ModeForeground",
                "displayId": 0
              },
              "pending": null,
              "recentReceipts": []
            }
        """.trimIndent()
        val inactiveSnapshot = AlphaOverlayBrokerProtocol.parseControlStateResponse(inactivePayload)
        assertNotNull(inactiveSnapshot)
        val idleHud = AlphaOverlayBrokerProtocol.applyControlSnapshot(
            current = PhoneUseHudState.idleState(),
            snapshot = inactiveSnapshot!!,
        )
        assertEquals(HudLifecycleState.IDLE, idleHud.lifecycle)
        assertTrue(idleHud.brokerConnected)
        assertEquals("", idleHud.targetAppName)
        assertTrue(idleHud.steps.isEmpty())

        val controlPayload = """
            {
              "tier": "TierPrivileged",
              "lastReadbackSnapId": 14,
              "lease": {
                "leaseId": 7,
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
              },
              "recentReceipts": [
                {
                  "opId": 1,
                  "leaseId": 7,
                  "snapshotId": 12,
                  "postSnapshotId": 14,
                  "outcome": "done",
                  "result": {"summary": "Opened checkout summary"}
                }
              ],
              "pending": {
                "opId": 2,
                "leaseId": 7,
                "boundSnapId": 14,
                "op": {"type": "ui_click"}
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
        assertTrue(parsed.takeoverPaused)
        assertEquals(TakeoverTrigger.PAYMENT, parsed.takeoverTrigger)
        assertEquals(ExecutionSurface.FOREGROUND, parsed.surface)
        assertEquals(0, parsed.displayId)
        assertEquals(2, parsed.steps.size)
        assertTrue(parsed.steps[0].isReadbackVerified)
        assertEquals(StepReadbackStatus.PAUSED_FOR_TAKEOVER, parsed.steps[1].status)

        val updatedHud = AlphaOverlayBrokerProtocol.applyControlSnapshot(
            current = PhoneUseHudReducer.ownerTakeOver(
                PhoneUseHudReducer.triggerTakeover(runningVirtualDisplayFixture(), TakeoverTrigger.SIGN_IN),
            ),
            snapshot = parsed,
            resolvedAppLabel = "Firefox",
        )
        assertEquals(HudLifecycleState.PAUSED_FOR_TAKEOVER, updatedHud.lifecycle)
        assertEquals(TakeoverTrigger.PAYMENT, updatedHud.takeoverTrigger)
        assertEquals("Firefox", updatedHud.targetAppName)
        assertEquals(3, updatedHud.usedOps)
        assertEquals(14, updatedHud.latestSnapId)
        assertFalse(updatedHud.ownerInControl)

        val resumedPayload = """
            {
              "tier": "TierPrivileged",
              "needsReconcile": false,
              "takeover": "TakeoverNone",
              "lastReadbackSnapId": 15,
              "lease": {
                "leaseId": 7,
                "status": "LeaseActive",
                "packageName": "org.mozilla.firefox",
                "usedOps": 3,
                "maxOps": 6,
                "mode": "ModeVirtualDisplay",
                "displayId": 5
              }
            }
        """.trimIndent()
        val resumedSnapshot = AlphaOverlayBrokerProtocol.parseControlStateResponse(resumedPayload)
        assertNotNull(resumedSnapshot)
        val resumedHud = AlphaOverlayBrokerProtocol.applyControlSnapshot(
            current = updatedHud,
            snapshot = resumedSnapshot!!,
            resolvedAppLabel = "Firefox",
        )
        assertEquals(HudLifecycleState.RUNNING, resumedHud.lifecycle)
        assertFalse(resumedHud.ownerInControl)
        assertFalse(resumedHud.takeoverCardExpanded)
        assertEquals(ExecutionSurface.VIRTUAL_DISPLAY, resumedHud.surface)
        assertEquals(5, resumedHud.displayId)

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

        val killedPayload = """
            {
              "tier": "TierPrivileged",
              "killed": true,
              "needsReconcile": false,
              "takeover": "TakeoverNone",
              "lease": {
                "status": "LeaseRevoked",
                "packageName": "org.mozilla.firefox",
                "usedOps": 3,
                "maxOps": 6,
                "mode": "ModeForeground",
                "displayId": 0
              }
            }
        """.trimIndent()
        val killedSnapshot = AlphaOverlayBrokerProtocol.parseControlStateResponse(killedPayload)
        assertNotNull(killedSnapshot)
        val stoppedHud = AlphaOverlayBrokerProtocol.applyControlSnapshot(
            current = resumedHud,
            snapshot = killedSnapshot!!,
            resolvedAppLabel = "Firefox",
        )
        assertEquals(HudLifecycleState.STOPPED, stoppedHud.lifecycle)
        assertFalse(stoppedHud.canStop)
    }

    // spec/app/assistant/chats.md, "The conversation showing, and the one a fork came from, are remembered through a restart and read again"
    @Test
    fun editingFirstTurnKeepsFreshDestinationAndOriginalAcrossFailureAndReopen() {
        val backing = InMemoryOverlayStore()
        val store = OverlayReceiptStore(backing)
        val turns = listOf(AssistTurn(1, "Question", emptyList(), "Answer"))
        val original = OverlayReceiptStore.SavedConversation("original", turns)
        store.saveTurns(turns, "fork", original)
        val editing = AssistSheetReducer.startEditingTurn(AssistSheetState(turns = turns), 1)
        val pending = AssistSheetReducer.beginSubmission(editing, "Private replacement")
            as AssistSheetReducer.Submission.Broker
        val fresh = OverlayReceiptStore.SavedConversation(null, emptyList(), original)
        store.saveFresh(pending.state.turns, original)
        assertEquals(fresh, OverlayReceiptStore(backing).loadConversation())
        val failed = AssistSheetReducer.failSubmission(pending.state, pending.turnId, "Delivery unknown", canRetry = false)
        store.saveTurns(failed.turns)
        assertEquals(fresh, OverlayReceiptStore(backing).loadConversation())
        assertFalse(requireNotNull(backing.getString(OverlayReceiptStore.KEY_RECENT_TURNS_JSON)).contains("Private replacement"))
        store.saveTurns(original.turns, original.id)
        assertEquals(original, OverlayReceiptStore(backing).loadConversation())
        store.clear()
        assertNull(OverlayReceiptStore(backing).loadConversation())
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
                        toolLabel = "Direct OS - Bluetooth",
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
                        toolLabel = "Direct OS - Notification Digest",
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
                        toolLabel = "AppFunction - Calendar",
                        detail = "Opened itinerary entry",
                        readbackSnapId = 22,
                        verified = true,
                    ),
                ),
                answer = "Opened your flight itinerary.",
            ),
        )

        store.saveTurns(turns, "selected-thread")
        assertEquals("selected-thread", store.loadConversation()?.id)
        val original = requireNotNull(store.loadConversation())
        store.saveTurns(turns.take(1), "fork", original)
        val fork = requireNotNull(store.loadConversation())
        assertEquals("fork", fork.id)
        assertEquals(original, fork.original)
        assertFalse(AssistSheetState(composerText = "private draft").canSwitchChat)
        assertFalse(AssistSheetState(isSending = true).canSwitchChat)
        store.saveTurns(turns)
        assertNull(store.loadConversation()?.original)
        assertNull(store.loadConversation()?.id)
        val reloaded = store.loadTurns()
        assertNotNull(reloaded)
        assertEquals(2, reloaded!!.size)
        assertEquals(2, reloaded[0].id)
        assertEquals(3, reloaded[1].id)
        assertFalse(AntiSlopPolicy.containsCannedAck(reloaded[0].answer))
        assertEquals("3 threads grouped locally; 1 OTP redacted.", reloaded[0].answer)
        assertEquals(ControlLadderTier.APP_FUNCTIONS, reloaded[1].receipts.single().tier)
        assertEquals(22, reloaded[1].receipts.single().readbackSnapId)

        val hydrated = AssistSheetReducer.withLoadedTurns(AssistSheetState.defaultState(), reloaded)
        assertEquals(2, hydrated.turns.size)
        assertEquals(23, hydrated.nextSnapId)
    }

    @Test
    fun interimWordsAreSeparateAndFinalDictationCannotSubmitPendingOwnerContent() {
        val visit = OwnerComposerVisit()
        val spoken = "Let me check my calendar"
        val draft = "  keep  my text\nexactly\t"
        val initial = AssistSheetState(composerText = draft)
        val active = AssistSheetReducer.setVoicePhase(initial, OverlayVoiceUiPhase.LISTENING, "Let me")
        assertEquals(draft, active.composerText)
        val cancelled = AssistSheetReducer.setVoicePhase(active, OverlayVoiceUiPhase.IDLE)
        assertEquals(draft, cancelled.composerText)
        assertEquals("", cancelled.voicePartialTranscript)
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(initial.copy(composerText = draft + spoken)),
            visit.submitVoice(initial, spoken) { true })
        val empty = AssistSheetState()
        assertEquals(OwnerComposerVisit.Submission.Send, visit.submitVoice(empty, spoken) { true })
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(empty.copy(composerText = spoken)),
            visit.submitVoice(empty, spoken) { false })
        val recording = AssistSheetReducer.setVoicePhase(empty, OverlayVoiceUiPhase.LISTENING)
        assertEquals("alpha-overlay", AlphaAssistSheetActivity.voiceHandoffSource(recording, false))
        assertEquals("alpha-overlay-draft", AlphaAssistSheetActivity.voiceHandoffSource(recording, true))
        assertEquals("alpha-overlay-draft", AlphaAssistSheetActivity.voiceHandoffSource(active, false))
        for (busy in listOf(
            empty.copy(sharedAttachments = listOf("private")),
            empty.copy(replyQuoteText = "private"),
            empty.copy(editingTurnId = 12),
            empty.copy(attachSheetOpen = true),
            empty.copy(isSending = true),
        )) {
            assertEquals(OwnerComposerVisit.Submission.KeepDraft(busy.copy(composerText = spoken)),
                visit.submitVoice(busy, spoken) { true })
            val leaving = AssistSheetReducer.setVoicePhase(busy, OverlayVoiceUiPhase.TRANSCRIBING, "Let me")
            assertEquals("alpha-overlay-draft", AlphaAssistSheetActivity.voiceHandoffSource(leaving, false))
            assertEquals(OwnerComposerVisit.Submission.KeepDraft(busy.copy(composerText = spoken)),
                visit.submitVoice(AssistSheetReducer.stopVoice(leaving), spoken) { false })
        }
    }

    @Test
    fun voiceControllerStateMachine_preservesDictationAndSettlesWithoutErrorClutter() {
        val idle = VoiceCaptureState()
        assertEquals(VoiceCapturePhase.IDLE, idle.phase)
        assertFalse(idle.isActive)

        val listening = VoiceCaptureReducer.onMicToggle(
            state = idle,
            speechAvailable = true,
            hasAudioPermission = true,
        )
        assertEquals(VoiceCapturePhase.LISTENING_SYSTEM, listening.phase)
        assertTrue(listening.isActive)
        assertTrue(listening.usesSystemRecognizer)

        val partial = VoiceCaptureReducer.onPartialTranscript(listening, "  dim display to ")
        assertEquals("dim display to", partial.partialTranscript)

        val processing = VoiceCaptureReducer.onEndOfSpeech(partial)
        assertEquals(VoiceCapturePhase.PROCESSING, processing.phase)
        assertTrue(processing.isActive)

        val completed = VoiceCaptureReducer.onFinalTranscript(processing, "On it. Dim display to 20%")
        assertEquals(VoiceCapturePhase.IDLE, completed.phase)
        assertFalse(completed.isActive)
        assertEquals("On it. Dim display to 20%", completed.lastCompletedTranscript)
        for (spoken in listOf("Let me check my calendar", "Hold on to this receipt", "Of course I disagree")) {
            val dictated = VoiceCaptureReducer.onFinalTranscript(processing, "  $spoken  ")
            assertEquals(spoken, dictated.lastCompletedTranscript)
            assertNull(dictated.handoffTranscript)
        }

        val fallback = VoiceCaptureReducer.onMicToggle(
            state = idle,
            speechAvailable = false,
            hasAudioPermission = false,
        )
        assertEquals(VoiceCapturePhase.UNAVAILABLE, fallback.phase)
        assertFalse(fallback.isActive)
        assertFalse(fallback.usesSystemRecognizer)
        assertNull(fallback.handoffTranscript)
        assertEquals("dim display to", processing.handoffTranscript)
        val muted = VoiceCaptureReducer.onPause(partial)
        assertNull(muted.handoffTranscript)
        assertEquals("", muted.partialTranscript)
        assertEquals("", VoiceCaptureReducer.onResume(muted, true, true).partialTranscript)
        assertNull(completed.handoffTranscript)
        val denied = VoiceCaptureReducer.onMicToggle(idle, speechAvailable = true, hasAudioPermission = false)
        assertNull(denied.handoffTranscript)
        assertFalse(denied.isActive)
        assertEquals(idle, VoiceCaptureReducer.onFinalTranscript(idle, "after stop"))
        assertEquals(completed, VoiceCaptureReducer.onFinalTranscript(completed, "duplicate"))

        val settled = VoiceCaptureReducer.onStopOrError(fallback)
        assertEquals(VoiceCapturePhase.IDLE, settled.phase)
        assertFalse(settled.isActive)
        assertEquals("", settled.partialTranscript)
    }

    @Test
    fun incomingSharesClearPriorContextAndDoNotOverwriteDraftsOrVoice() {
        val previous = AlphaOverlayBrokerProtocol.extractAssistContext("https://old.example/", "browser")!!
        val state = AssistSheetReducer.withForegroundContext(AssistSheetState(), previous)
        val share = AlphaOverlayBrokerProtocol.extractSharedPrompt(
            action = "android.intent.action.SEND",
            mimeType = "text/plain",
            subject = null,
            text = "new content",
            streamUris = emptyList(),
        )!!
        val result = AssistSheetReducer.applySharedPayload(state, share)
        assertEquals(listOf(share.context), result.contexts)
        assertEquals(result, AssistSheetReducer.leaveForeground(result))
        assertTrue(result.composerText.contains("new content"))
        for (busy in listOf(
            state.copy(composerText = "draft"),
            state.copy(isVoiceListening = true),
            state.copy(isSending = true),
            state.copy(replyQuoteText = "quote"),
            state.copy(editingTurnId = 1),
            state.copy(sharedAttachments = listOf("content://prior/file")),
        )) assertEquals(busy, AssistSheetReducer.applySharedPayload(busy, share))
        for (url in listOf("file://disk/sample", "content://media/1", "https://name:password@site.example/")) {
            assertNull(AlphaOverlayBrokerProtocol.extractAssistContext(url, null))
        }
    }

    @Test
    fun launchAndForegroundLossRetirePreviousPagesWithoutDroppingTheTypedDraft() {
        val prior = AlphaOverlayBrokerProtocol.extractAssistContext("https://old.example/", "browser")!!
        val next = AlphaOverlayBrokerProtocol.extractAssistContext("https://new.example/", "browser")!!
        val before = AssistSheetReducer.withForegroundContext(AssistSheetState(composerText = "owner draft"), prior)
        val launched = AssistSheetReducer.incomingContext(before, next, newLaunch = true)
        assertEquals(listOf(next), launched.contexts)
        assertEquals(next, AssistSheetReducer.cycleContext(launched).effectiveActiveContext)
        assertNull(AssistSheetReducer.clearActiveWebContext(launched).effectiveActiveContext)
        val left = AssistSheetReducer.leaveForeground(launched)
        assertEquals("owner draft", left.composerText)
        assertTrue(left.contexts.isEmpty())
        assertNull(AssistSheetReducer.incomingContext(left, null, newLaunch = false).effectiveActiveContext)
        val denied = AssistSheetReducer.setSeeScreenEnabled(before, false)
        assertNull(AssistSheetReducer.incomingContext(denied, next, newLaunch = true).effectiveActiveContext)
    }

    @Test
    fun assistContext_extractsForegroundWebUriAndPackageCleanly() {
        val webContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = "https://www.developer.android.com/guide/appfunctions",
            packageName = "org.mozilla.firefox",
        )
        assertNotNull(webContext)
        assertEquals("Reading page - developer.android.com", webContext!!.pillLabel)

        val appContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = null,
            packageName = "com.android.settings",
            appLabel = "Settings",
            availableAppFunctions = 4,
        )
        assertNotNull(appContext)
        assertEquals("AppFunctions - Settings (4)", appContext!!.pillLabel)
        assertTrue(appContext.usesAppFunctions)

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
        val deduplicated = AssistSheetReducer.withForegroundContext(withContext, webContext)
        assertEquals(withContext.contexts.size, deduplicated.contexts.size)
    }

    @Test
    fun brokerErrorFormatting_replacesRawCodesWithCleanUserCopy() {
        val fallback = "Could not load notifications from Alpha Core."
        assertEquals(
            "Alpha is starting up.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("NotReady", "NOT_READY", fallback),
        )
        assertEquals(
            "Alpha is starting up.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(null, "NOT_READY", fallback),
        )
        assertEquals(
            "Alpha is busy. Try again shortly.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("Busy", "BUSY", fallback),
        )
        assertEquals(
            "Alpha restarted. Try again shortly.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("Restarted", "RESTARTED", fallback),
        )
        assertEquals(
            "This action is not permitted by Alpha Core.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("RouteRefused", "ROUTE_REFUSED", fallback),
        )
        assertEquals(
            "Alpha overlay is not authorized to reach Alpha Core.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("Unauthorized", "UNAUTHORIZED", fallback),
        )
        assertEquals(
            "Request payload was too large.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("TooLarge", "TOO_LARGE", fallback),
        )
        assertEquals(
            "Connection to Alpha Core was interrupted.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage("Broken", "BROKEN", fallback),
        )
        assertEquals(
            fallback,
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(null, "INTERNAL_SOCKET_ERR", fallback),
        )
        assertEquals(
            "Notification inbox is starting up.",
            AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(null, "Notification inbox is starting up.", fallback),
        )
    }

    @Test
    fun chatFailureFormatting_mapsFailureKindsAndStatusesToTheirMessages() {
        assertEquals(
            AlphaOverlayBrokerProtocol.PROVIDER_ISSUE_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                200,
                """{"text":"","failureKind":"provider_issue","planAction":"retry"}""",
            ),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.NO_AI_ENGINE_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                200,
                """{"text":"","failureKind":"credential_invalid","planAction":"sign-in"}""",
            ),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.EMPTY_RESPONSE_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(200, """{"text":""}"""),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.NO_AI_ENGINE_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(401, """{"error":"Unauthorized"}"""),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.NO_AI_ENGINE_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                503,
                """{"error":"Native libelizainference text stream is unavailable"}""",
            ),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.INSUFFICIENT_CREDITS_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                200,
                """{"text":"","failureKind":"insufficient_credits","planAction":"funding"}""",
            ),
        )
        assertEquals(
            "AI provider is rate limited right now. Try again shortly.",
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(429, """{}"""),
        )
        assertEquals(
            "Alpha Core is starting up. Try again in a moment.",
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(503, """{}"""),
        )
    }

    @Test
    fun assistSheetLaunchRequest_parsesPromptAliasesAndStartVoiceFlags() {
        val primaryPrompt = AlphaAssistSheetActivity.parseLaunchRequest(
            promptExtra = "  Check my meetings  ",
            shortPromptExtra = "ignored prompt",
            overlayQueryExtra = "ignored query",
            startVoiceExtra = true,
            overlayStartVoiceExtra = true,
        )
        assertEquals("Check my meetings", primaryPrompt.initialPrompt)
        assertFalse(primaryPrompt.startVoice)

        val shortPrompt = AlphaAssistSheetActivity.parseLaunchRequest(
            promptExtra = "   ",
            shortPromptExtra = "Draft reply to Maya",
            overlayQueryExtra = "fallback query",
            startVoiceExtra = true,
            overlayStartVoiceExtra = false,
        )
        assertEquals("Draft reply to Maya", shortPrompt.initialPrompt)
        assertFalse(shortPrompt.startVoice)

        val overlayQuery = AlphaAssistSheetActivity.parseLaunchRequest(
            promptExtra = null,
            shortPromptExtra = "",
            overlayQueryExtra = "Set alarm for 7am",
            startVoiceExtra = false,
            overlayStartVoiceExtra = true,
        )
        assertEquals("Set alarm for 7am", overlayQuery.initialPrompt)
        assertFalse(overlayQuery.startVoice)

        val voiceDirect = AlphaAssistSheetActivity.parseLaunchRequest(
            promptExtra = null,
            shortPromptExtra = null,
            overlayQueryExtra = null,
            startVoiceExtra = true,
            overlayStartVoiceExtra = false,
        )
        assertNull(voiceDirect.initialPrompt)
        assertTrue(voiceDirect.startVoice)

        val voiceOverlay = AlphaAssistSheetActivity.parseLaunchRequest(
            promptExtra = null,
            shortPromptExtra = null,
            overlayQueryExtra = null,
            startVoiceExtra = false,
            overlayStartVoiceExtra = true,
        )
        assertNull(voiceOverlay.initialPrompt)
        assertTrue(voiceOverlay.startVoice)

        val emptyLaunch = AlphaAssistSheetActivity.parseLaunchRequest(
            promptExtra = null,
            shortPromptExtra = null,
            overlayQueryExtra = null,
            startVoiceExtra = false,
            overlayStartVoiceExtra = false,
        )
        assertNull(emptyLaunch.initialPrompt)
        assertFalse(emptyLaunch.startVoice)
    }

    @Test
    fun notificationDigestHardening_redactsSensitiveTitlesBoundsFeedAndFailsClosedOnKeyguard() {
        for (path in listOf("/api/chat", "/api/alpha/control/resume", "/api/alpha/notifications/feed")) {
            assertFalse(AlphaOverlayAgentClient.allowsDispatch(path, false))
            assertTrue(AlphaOverlayAgentClient.allowsDispatch(path, true))
        }
        assertTrue(AlphaOverlayAgentClient.allowsDispatch(AlphaOverlayBrokerProtocol.PATH_CONTROL_STOP, false))

        val nowMs = 1_765_000_000_000L
        val leakJson = """
            {
              "serviceStatus": "ready",
              "notifications": [
                {
                  "id": "fin-title-leak",
                  "title": "Zelle from Alice ${'$'}450.00",
                  "body": "Available now",
                  "category": "general",
                  "packageName": "com.chase.sig.android",
                  "appName": "Chase",
                  "createdAt": ${nowMs - 5_000L},
                  "readAt": null
                },
                {
                  "id": "cred-title-leak",
                  "title": "GitHub - alice@company.com",
                  "body": "Autofill ready",
                  "category": "general",
                  "packageName": "com.onepassword.android",
                  "appName": "1Password",
                  "createdAt": ${nowMs - 10_000L},
                  "readAt": null
                },
                {
                  "id": "otp-title-leak",
                  "title": "G-482910",
                  "body": "G-482910 is your Google code",
                  "category": "message",
                  "packageName": "com.example.sms",
                  "appName": "Messages",
                  "createdAt": ${nowMs - 15_000L},
                  "readAt": null
                }
              ]
            }
        """.trimIndent()
        val parsed = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = leakJson,
            nowMs = nowMs,
            deviceLocked = false,
            userUnlocked = true,
        )
        assertNotNull(parsed)
        assertEquals(3, parsed!!.size)
        val fin = parsed.first { it.id == "fin-title-leak" }
        assertEquals("Financial alert", fin.threadTitle)
        assertFalse(fin.threadTitle.contains("450"))
        assertFalse(fin.threadTitle.contains("Alice"))
        val cred = parsed.first { it.id == "cred-title-leak" }
        assertEquals("Credential alert", cred.threadTitle)
        assertFalse(cred.threadTitle.contains("alice@company.com"))
        val otp = parsed.first { it.id == "otp-title-leak" }
        assertEquals("Verification alert", otp.threadTitle)
        assertFalse(otp.threadTitle.contains("482910"))

        val oversizedItems = (1..120).joinToString(",") { idx ->
            """{"id":"n-$idx","title":"Thread $idx","body":"Update $idx","category":"general","appName":"App$idx","createdAt":${nowMs - idx * 1000L},"readAt":null}"""
        }
        val bounded = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = """{"serviceStatus":"ready","notifications":[$oversizedItems]}""",
            nowMs = nowMs,
            deviceLocked = false,
            userUnlocked = true,
        )
        assertNotNull(bounded)
        assertEquals(AlphaOverlayBrokerProtocol.MAX_DIGEST_ENTRIES, bounded!!.size)
        assertEquals("n-1", bounded.first().id)
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    fun unclaimedSheetVoiceCanOnlyAppendToTheUnchangedEditorOnce() {
        val owner = draftSession()
        val original = AssistSheetState(composerText = "unfinished", replyQuoteText = "private")
        fun pending() = SheetVoiceFallback(owner, "chat", "partial").also { it.editor = original }
        val fallback = pending()
        val text = requireNotNull(fallback.take(original, owner, "chat", true, "final"))
        assertEquals(OwnerComposerVisit.Submission.KeepDraft(original.copy(composerText = "unfinished final")),
            OwnerComposerVisit().submitVoice(original, text) { false })
        assertNull(fallback.take(original, owner, "chat", true, "late"))
        assertEquals("partial", pending().take(original, owner, "chat", true, null))
        assertNull(pending().take(original.copy(composerText = "new"), owner, "chat", true, "old"))
        assertNull(pending().take(original.copy(), owner, "chat", true, "old"))
        assertNull(pending().take(original.copy(sharedAttachments = listOf("file")), owner, "chat", true, "old"))
        assertNull(pending().take(original, draftSession(), "chat", true, "old"))
        assertNull(pending().take(original, owner, "other", true, "old"))
        assertNull(pending().take(original, owner, "chat", false, "old"))
    }

    // spec/app/voice/index.md, "On-device Talk audio stays in the current owner's native capture and resident recognizer"
    @Test
    fun resumeRequiresTheSamePausedOwnerAndLiveVoiceAccess() {
        val owner = draftSession()
        val paused = AssistSheetState(voicePhase = OverlayVoiceUiPhase.PAUSED)
        assertTrue(AlphaAssistSheetActivity.canResumeVoice(paused, owner, owner, true))
        assertFalse(AlphaAssistSheetActivity.canResumeVoice(paused, owner, draftSession(), true))
        assertFalse(AlphaAssistSheetActivity.canResumeVoice(paused, owner, owner, false))
        assertFalse(AlphaAssistSheetActivity.canResumeVoice(AssistSheetState(), owner, owner, true))
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    fun minimizeAndVoiceActionsBelongToTheDisplayedRecordingAndResident() {
        val owner = draftSession()
        val initial = AssistSheetState(voicePhase = OverlayVoiceUiPhase.LISTENING, composerText = "keep private")
        val capture = Any()
        val action = SheetVoiceVisit(owner, initial, capture)
        val ending = initial.copy(voicePhase = OverlayVoiceUiPhase.TRANSCRIBING, voicePartialTranscript = "new words")
        assertTrue(action.current(owner, ending, capture))
        assertEquals("alpha-overlay-draft", AlphaAssistSheetActivity.voiceHandoffSource(ending, false))
        assertFalse(action.current(null, ending, capture))
        assertFalse(action.current(draftSession(), ending, capture))
        assertFalse(action.current(draftSession(epoch = 2), ending, capture))
        assertFalse(action.current(owner, ending.copy(conversationVisit = 1), capture))
        assertFalse(action.current(owner, ending, Any()))
        assertFalse(action.current(owner, ending, null))
        val idle = AssistSheetState()
        assertFalse(SheetVoiceVisit(owner, idle, null).current(owner, initial, capture))
        val playback = ReadAloudPlayback()
        val reading = idle.copy(voicePhase = OverlayVoiceUiPhase.SPEAKING, readingAloudTurnId = 1)
        val interrupt = SheetVoiceVisit(owner, reading, playback.begin(1, "reply"))
        playback.retire()
        assertFalse(interrupt.current(owner, reading, playback.begin(1, "reply")))
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    fun assistSheetHandsOffOnlyOnceAcrossAQuickReturnAndSecondDeparture() {
        fun exit(
            heard: String? = null, handedOff: Boolean = false, allowed: Boolean = true,
            finishing: Boolean = false, rotating: Boolean = false,
        ) = AlphaAssistSheetActivity.voiceExit(heard, handedOff, allowed, finishing, rotating)
        assertEquals(SheetVoiceExit.STOP, exit())
        assertEquals(SheetVoiceExit.HANDOFF, exit(""))
        assertEquals(SheetVoiceExit.HANDOFF, exit("partial"))
        assertEquals(SheetVoiceExit.STOP, exit("partial", rotating = true))
        assertEquals(SheetVoiceExit.RELEASE, exit("partial", finishing = true))
        assertEquals(SheetVoiceExit.STOP, exit("partial", allowed = false))
        assertEquals(SheetVoiceExit.KEEP, exit(handedOff = true))
        assertEquals(SheetVoiceExit.KEEP, exit(handedOff = true, rotating = true))
        assertEquals(SheetVoiceExit.RELEASE, exit(handedOff = true, finishing = true))
        assertEquals(SheetVoiceExit.STOP, exit(handedOff = true, allowed = false))
    }

    @Test
    fun assistSheet_errorRecoveryTracksActionClearsOnNextMessageAndRetriesCleanly() = runBlocking {
        val base = AssistSheetState.defaultState().copy(
            brokerConnected = true,
            replyQuoteText = "Earlier note",
        )
        val authFailTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ) = AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(
                status = 401,
                message = AlphaOverlayBrokerProtocol.NO_AI_ENGINE_MESSAGE,
                action = AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            )
        }
        val failedAuth = AssistSheetReducer.executeChatTurn(base, authFailTransport, "Set alarm for 7am")
        val failedTurn = failedAuth.turns.single()
        assertTrue(failedTurn.isError)
        assertTrue(failedTurn.showErrorRecovery)
        assertEquals(AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT, failedTurn.errorAction)

        val prepared = AssistSheetReducer.prepareRetryTurn(failedAuth, failedTurn.id)
        assertNotNull(prepared)
        val restoredState = requireNotNull(prepared)
        assertFalse(restoredState.isSending)
        assertEquals("Set alarm for 7am", restoredState.composerText)
        assertNull(AssistSheetReducer.prepareRetryTurn(failedAuth.copy(composerText = "Newer draft"), failedTurn.id))
        assertNull(AssistSheetReducer.prepareRetryTurn(failedAuth.copy(replyQuoteText = "Other quote"), failedTurn.id))
        assertNull(AssistSheetReducer.prepareRetryTurn(failedAuth.copy(sharedAttachments = listOf("other")), failedTurn.id))
        assertEquals("Earlier note", restoredState.replyQuoteText)
        assertTrue(restoredState.turns.isEmpty())

        val successTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ) = AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(
                AlphaOverlayBrokerProtocol.BrokerChatReply("Alarm set for 7:00 AM.", emptyList()),
            )
        }
        val retried = AssistSheetReducer.executeChatTurn(restoredState, successTransport)
        assertEquals(1, retried.turns.size)
        assertFalse(retried.turns.single().isError)
        assertEquals("Alarm set for 7:00 AM.", retried.turns.single().answer)

        val transientFailTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ) = AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(
                status = 502,
                message = AlphaOverlayBrokerProtocol.PROVIDER_ISSUE_MESSAGE,
                action = AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            )
        }
        val withFailure = AssistSheetReducer.executeChatTurn(retried, transientFailTransport, "Second question")
        assertEquals(2, withFailure.turns.size)
        assertTrue(withFailure.turns.last().showErrorRecovery)
        assertEquals(AlphaOverlayBrokerProtocol.ChatFailureAction.NONE, withFailure.turns.last().errorAction)

        val afterNextSend = AssistSheetReducer.executeChatTurn(withFailure, successTransport, "Third question")
        assertEquals(3, afterNextSend.turns.size)
        assertFalse(afterNextSend.turns[1].showErrorRecovery)
        assertEquals(AlphaOverlayBrokerProtocol.PROVIDER_ISSUE_MESSAGE, afterNextSend.turns[1].answer)
        assertFalse(afterNextSend.turns[2].isError)

        assertEquals(
            "account",
            AlphaAssistSheetActivity.resolveSettingsRoute(AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT),
        )
        assertEquals(
            "provider-keys",
            AlphaAssistSheetActivity.resolveSettingsRoute(AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_AI),
        )
        assertNotNull(
            AlphaAssistSheetActivity.buildSettingsIntent(
                null,
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
        )
    }
}
