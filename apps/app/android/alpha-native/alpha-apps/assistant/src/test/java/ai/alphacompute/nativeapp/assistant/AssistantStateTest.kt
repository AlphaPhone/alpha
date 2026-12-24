package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.SpeechOutput
import ai.alphacompute.ipc.HostedInference
import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AssistantSendFailure
import ai.alphacompute.nativeapp.common.ipc.AssistantSendProblem
import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.AssistantAgentReply
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.ConversationRoute
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.ipc.VoiceFinalizer
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStateTest {
    // spec/app/assistant/context.md, "Story: Know when my words leave the phone"
    @Test
    fun providerFollowsOnlyTheCurrentSessionWithoutChangingConversationIdentity() {
        val original = session('a', 5)
        fun report(provider: String, epoch: Int = 5, state: String = "running") = ResidentSession.read(
            """{"state":"$state","ownerScope":"${original.ownerScope}","epoch":$epoch,"inferenceProvider":"$provider"}""",
            original,
        )
        assertTrue(report("cloud") === original)
        assertEquals("Alpha Cloud", original.inferenceProvider.value?.label)
        assertTrue(ResidentSession.read("""{"state":"running","ownerScope":"${original.ownerScope}","epoch":5}""", original) === original)
        assertNull(original.inferenceProvider.value)
        assertTrue(report("openai") === original)
        assertEquals(HostedInference.OPENAI, original.inferenceProvider.value)
        val nextOwner = ResidentSession.read(
            """{"state":"running","ownerScope":"${"b".repeat(64)}","epoch":5}""",
            original,
        )
        assertTrue(nextOwner != null && nextOwner !== original)
        assertNull(nextOwner?.inferenceProvider?.value)
        assertNull(report("private-model-or-key")?.inferenceProvider?.value)
        assertNull(report("cloud", state = "stopped"))
        assertTrue(report("cloud", epoch = 6) !== original)
        assertNull(original.inferenceProvider.value)
    }


    private class FakeVoiceBridge : AssistantVoiceBridge {
        private val captureHistory = VoiceCaptureHistory()
        var recognitionAvailable = true
        var partialCallback: ((String) -> Unit)? = null
        var finalCallback: ((String) -> Unit)? = null
        var endedCallback: (() -> Unit)? = null
        var unclaimed: ((String?) -> Unit)? = null
        var endCalls = 0

        override fun hasMicPermission(): Boolean = recognitionAvailable
        override fun isRecognizerAvailable(): Boolean = recognitionAvailable

        override fun beginCapture(
            onPartial: (String) -> Unit,
            onFinal: (String) -> Unit,
            onEnded: () -> Unit,
        ): VoiceCaptureMode {
            if (!recognitionAvailable) return captureHistory.preflightRefusal()
            captureHistory.recordAttempt()
            partialCallback = onPartial
            finalCallback = onFinal
            endedCallback = onEnded
            return VoiceCaptureMode.LISTENING_SPEECH_API
        }

        override fun finishForHandoff(onUnclaimed: (String?) -> Unit): VoiceFinalizer.Ticket? {
            unclaimed = onUnclaimed
            endCapture()
            return null
        }

        override fun endCapture() {
            endCalls += 1
        }

        override fun release() = Unit
    }

    private class CalendarBroker : BinderBrokerProbe {
        val retired = mutableListOf<Pair<String, Boolean>>()
        override fun retireChatTurn(callId: String, leavePage: Boolean) {
            retired += callId to leavePage
        }

        val capturedPaths = mutableListOf<String>()
        var creates = 0
        var refuseMessages = false
        val frames = mutableListOf<BrokerRequestFrame>()
        override val isConnected: Boolean = true
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            capturedPaths += "${frame.method} ${frame.path}"
            frames.add(frame)
            if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS && frame.method == "GET") {
                return BrokerResponseFrame(frame.callId, 200, """{"conversations":[]}""")
            }
            if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS && frame.method == "POST") {
                creates++
                return BrokerResponseFrame(frame.callId, 200, """{"conversation":{"id":"conversation-$creates"}}""")
            }
            if (refuseMessages) return BrokerResponseFrame(frame.callId, 400, """{"error":"invalid_message"}""")
            return BrokerResponseFrame(
                callId = frame.callId,
                status = 200,
                bodyJson = """{"reply":"Calendar clear after 5 PM.","toolTitle":"Calendar · Read","toolSummary":"0 evening events","executionTier":"AppFunctions"}""",
            )
        }
    }

    private fun createStore(
        persistence: AssistantPersistence = InMemoryAssistantPersistence(),
        voiceBridge: AssistantVoiceBridge = NoOpVoiceBridge(),
        probe: BinderBrokerProbe = object : BinderBrokerProbe {
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() = Unit
        },
    ): AssistantStore {
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        return AssistantStore(transport, persistence, voiceBridge)
    }

    private fun session(scope: Char, epoch: Int): ResidentSession = requireNotNull(
        ResidentSession.read("""{"state":"running","ownerScope":"${scope.toString().repeat(64)}","epoch":$epoch}"""),
    )

    @Test
    fun publicationRequiresBothCallbacksAndRejectsALateSnapshotAfterRapidPaneSwitches() {
        for (topFirst in listOf(true, false)) {
            var clears = 0
            var dock = false
            val screen = AssistantScreenVisit({ dock = it }) { clears++ }
            if (topFirst) screen.foreground(true) else screen.resume()
            assertNull(screen.token)
            assertFalse(dock)
            if (topFirst) screen.resume() else screen.foreground(true)
            assertTrue(dock)
            val first = requireNotNull(screen.token)
            screen.foreground(true)
            assertTrue(screen.current(first))
            screen.foreground(false)
            assertFalse(dock)
            assertTrue(screen.resumed)
            assertFalse(screen.current(first))
            assertFalse(screen.current(null))
            screen.foreground(false)
            assertEquals(1, clears)
            screen.foreground(true)
            val second = requireNotNull(screen.token)
            assertFalse(screen.current(first))
            assertTrue(screen.current(second))
            assertTrue(dock)
            screen.pause()
            assertFalse(dock)
            screen.pause()
            screen.resume()
            assertNull(screen.token)
            assertFalse(screen.current(second))
            assertEquals(2, clears)
        }
    }

    @Test
    fun returningToTheSameComposerAfterPaneLossRequiresFreshControlsAndKeepsTheDraft() = runTest {
        val store = createStore()
        store.updateComposer("Keep these words")
        lateinit var navigation: AssistantScreenNavigation
        val screen = AssistantScreenVisit { navigation.retire() }
        navigation = AssistantScreenNavigation(
            { if (screen.token != null) store.currentScreenState() else null },
            store::updateComposer, { _, _ -> false }, { true }, store::startNewThread,
        ) {}
        screen.resume()
        screen.foreground(true)
        navigation.placed(AssistantComposerControl) { true }
        navigation.committed(store.uiState.value, { AssistantPanel.CHAT }) { true }
        val first = requireNotNull(navigation.current())
        val caller = Any()
        val actions = ScreenActions<Any, AssistantNavigationFrame>(navigation::describe)
        val offer = requireNotNull(actions.offer(caller, first))
        screen.foreground(false)
        assertNull(navigation.current())
        screen.foreground(true)
        val returned = requireNotNull(navigation.current())
        assertTrue(first.visit !== returned.visit)
        assertEquals(false, actions.perform(caller, returned, offer.targets.single().id, ScreenInput.Fill("Late edit")))
        assertEquals("Keep these words", store.uiState.value.composerText)
        assertTrue(actions.offer(caller, returned) != null)
    }

    @Test
    fun localControlsRejectReplacementBeforeTheOwnerCollectorRuns() = runTest {
        val first = session('a', 1)
        for (replacement in listOf(session('b', 2), session('a', 2), session('a', 1), null)) {
            val probe = object : BinderBrokerProbe by CalendarBroker() {
                override val ownerSession = MutableStateFlow<ResidentSession?>(first)
            }
            val persistence = InMemoryAssistantPersistence()
            val store = createStore(persistence, probe = probe)
            val navigation = AssistantScreenNavigation(
                store::currentScreenState, store::updateComposer, { _, _ -> false }, { true }, store::startNewThread,
            ) {}
            navigation.placed(AssistantNewThreadControl) { true }
            navigation.committed(store.uiState.value, { AssistantPanel.THREADS }) { true }
            val caller = Any()
            val actions = ScreenActions<Any, AssistantNavigationFrame>(navigation::describe)
            val drawn = requireNotNull(navigation.current())
            val target = requireNotNull(actions.offer(caller, drawn)).targets.single()
            assertEquals("New", target.label)
            probe.ownerSession.value = replacement
            assertEquals(false, actions.perform(caller, drawn, target.id, ScreenInput.Press))
            assertNull(store.startNewThread(drawn.state))
            assertNull(navigation.current())
            assertTrue(persistence.loadThreads().isEmpty())
            navigation.retire()
            store.replaceOwner(InMemoryAssistantPersistence(), replacement)
            assertNull(navigation.current())
            navigation.committed(store.uiState.value, { AssistantPanel.THREADS }) { true }
            val fresh = requireNotNull(actions.offer(caller, navigation.current()))
            assertTrue(fresh.targets.single().id != target.id)
        }
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun rotationRequiresTheSameLiveSessionAndExactLocalAndResidentConversation() {
        val original = session('a', 1)
        val broker = CalendarBroker()
        val probe = object : BinderBrokerProbe by broker {
            override val ownerSession = MutableStateFlow<ResidentSession?>(original)
        }
        val chat = AssistantThread("saved", "Private", "Now", emptyList(), "resident")
        fun opened(thread: AssistantThread? = chat) = createStore(
            persistence = InMemoryAssistantPersistence().apply { if (thread != null) saveThreadHeader(thread, 1) },
            probe = probe,
        )
        val old = opened()
        val literal = "  Orchid café\n"
        old.updateComposer(literal)
        val shown = old.uiState.value
        val draft = requireNotNull(old.rotationDraft())
        old.release()
        assertNull(old.currentScreenState())
        assertFalse(old.currentEditor(shown))
        val restored = opened()
        restored.restoreRotationDraft(draft)
        assertEquals(literal, restored.uiState.value.composerText)
        assertEquals(ConversationRoute.Existing("resident"), restored.uiState.value.conversationRoute)
        assertFalse(restored.currentEditor(shown))
        assertFalse(restored.uiState.value.isSending)
        for (thread in listOf(chat.copy(id = "other"), chat.copy(conversationId = "other"), null)) {
            val changed = opened(thread)
            changed.restoreRotationDraft(draft)
            assertEquals("", changed.uiState.value.composerText)
        }
        val edited = opened()
        edited.updateComposer("New words")
        edited.restoreRotationDraft(draft)
        assertEquals("New words", edited.uiState.value.composerText)
        for (replacement in listOf(null, session('a', 1), session('a', 2), session('b', 1))) {
            probe.ownerSession.value = original
            val late = opened()
            probe.ownerSession.value = replacement
            assertNull(restored.rotationDraft())
            for (store in listOf(late, opened())) {
                store.restoreRotationDraft(draft)
                assertEquals("", store.uiState.value.composerText)
            }
        }
        assertTrue(broker.frames.isEmpty())
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun rotationKeepsAnUnverifiedDraftLocalAndNeverReopensAnAttachmentOrVoiceSession() {
        val probe = object : BinderBrokerProbe by CalendarBroker() {
            override val ownerSession = MutableStateFlow<ResidentSession?>(null)
        }
        val local = createStore(probe = probe)
        local.updateComposer("Orchid")
        val draft = requireNotNull(local.rotationDraft())
        assertTrue(local.beginAttachmentRead() != null)
        assertNull(local.rotationDraft())
        local.cancelAttachmentRead()
        local.openVoiceSheet()
        assertTrue(local.uiState.value.isVoiceSheetOpen)
        assertNull(local.rotationDraft())
        val rotated = createStore(probe = probe)
        rotated.restoreRotationDraft(draft)
        assertEquals("Orchid", rotated.uiState.value.composerText)
        assertEquals(ConversationRoute.New(), rotated.uiState.value.conversationRoute)
        assertTrue(rotated.uiState.value.threads.isEmpty())
        assertNull(rotated.pendingSend)
        probe.ownerSession.value = session('a', 1)
        rotated.replaceOwner(InMemoryAssistantPersistence())
        assertEquals("", rotated.uiState.value.composerText)
        rotated.restoreRotationDraft(draft)
        assertEquals("", rotated.uiState.value.composerText)
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun recoveringCoreReopensOnlyTheSameVerifiedPlainDraft() {
        fun running(owner: Char = 'a', epoch: Int = 1, stamp: String = "b".repeat(64)): ResidentSession =
            requireNotNull(ResidentSession.read(
                """{"state":"running","ownerScope":"${owner.toString().repeat(64)}","epoch":$epoch,"assistantDraftVisit":"$stamp"}""",
            ))
        fun restored(
            before: ResidentSession = running(),
            after: ResidentSession = running(epoch = 2),
            prior: AssistantThread? = null,
            next: AssistantThread? = prior,
            change: (AssistantStore) -> Unit = {},
            disconnected: (AssistantStore) -> Unit = {},
        ): String {
            fun slot(thread: AssistantThread?) = InMemoryAssistantPersistence().apply {
                if (thread != null) saveThreadHeader(thread, 1)
            }
            val probe = object : BinderBrokerProbe by CalendarBroker() {
                override val ownerSession = MutableStateFlow<ResidentSession?>(before)
            }
            val store = createStore(persistence = slot(prior), probe = probe)
            val old = store.uiState.value
            store.updateComposer("Unsent text")
            assertTrue(store.currentEditor(old))
            change(store)
            probe.ownerSession.value = null
            store.replaceOwner(InMemoryAssistantPersistence())
            assertEquals("", store.uiState.value.composerText)
            val offline = store.uiState.value
            assertFalse(store.currentEditor(old))
            assertTrue(store.currentEditor(offline))
            disconnected(store)
            probe.ownerSession.value = after
            store.replaceOwner(slot(next))
            assertFalse(store.currentEditor(old))
            assertFalse(store.currentEditor(offline))
            val current = store.uiState.value
            assertTrue(store.currentEditor(current))
            if (current.composerText.isNotEmpty() && prior == null) assertEquals(ConversationRoute.New(), current.conversationRoute)
            assertFalse(store.uiState.value.isSending)
            assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
            return store.uiState.value.composerText
        }
        val chat = AssistantThread("saved", "Private", "Now", emptyList(), "resident")
        assertEquals("Unsent text", restored())
        assertEquals("Unsent text", restored(prior = chat))
        assertEquals("", restored(after = running(owner = 'c')))
        assertEquals("", restored(after = running(stamp = "d".repeat(64))))
        assertEquals("", restored(before = session('a', 1)))
        assertEquals("", restored(after = session('a', 2)))
        assertEquals("", restored(after = running(stamp = "bad")))
        assertEquals("", restored(prior = chat, next = chat.copy(id = "other")))
        assertEquals("", restored(prior = chat, next = chat.copy(conversationId = "other")))
        assertEquals("", restored(prior = chat, next = null))
        assertEquals("", restored(next = chat))
        assertEquals("", restored(change = { it.beginAttachmentRead() }))
        assertEquals("", restored(disconnected = { it.updateComposer("Unverified") }))
        assertEquals("", restored(disconnected = { it.retireWaitingDraft() }))
        assertEquals("", restored(disconnected = { it.updateComposer("Other"); it.updateComposer("") }))
    }

    @Test
    fun disconnectedDraftRemainsLocalAndAnIdenticalReplacementCannotConfirmItsFill() = runTest {
        val probe = object : BinderBrokerProbe by CalendarBroker() {
            override val ownerSession = MutableStateFlow<ResidentSession?>(null)
        }
        val store = createStore(probe = probe)
        val navigation = AssistantScreenNavigation(
            store::currentScreenState, store::updateComposer, { _, _ -> false }, { true }, store::startNewThread,
        ) {}
        navigation.placed(AssistantComposerControl) { true }
        fun commit() = navigation.committed(store.uiState.value, { AssistantPanel.CHAT }) { true }
        commit()
        val caller = Any()
        val actions = ScreenActions<Any, AssistantNavigationFrame>(navigation::describe)
        val target = requireNotNull(actions.offer(caller, navigation.current())).targets.single()
        val receipt = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(caller, navigation.current(), target.id, ScreenInput.Fill("Unsent local draft"))
        }
        assertEquals("Unsent local draft", store.uiState.value.composerText)
        assertFalse(receipt.isCompleted)
        probe.ownerSession.value = session('b', 2)
        assertNull(navigation.current())
        navigation.retire()
        store.replaceOwner(InMemoryAssistantPersistence())
        assertEquals("", store.uiState.value.composerText)
        store.updateComposer("Unsent local draft")
        commit()
        assertNull(receipt.await())
        assertEquals("Unsent local draft", store.uiState.value.composerText)
        assertTrue(store.uiState.value.threads.isEmpty())
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun localNavigationWaitsForTheActualDestinationAndKeepsTheSameDraft() = runTest {
        val voice = FakeVoiceBridge().apply { recognitionAvailable = false }
        val store = createStore(voiceBridge = voice)
        store.startNewThread()
        store.updateComposer("Private unsent fixture")
        val threadId = store.uiState.value.activeThreadId
        var panel = AssistantPanel.CHAT
        var search: AssistantSearch? = null
        lateinit var actions: ScreenActions<Any, AssistantNavigationFrame>
        lateinit var navigation: AssistantScreenNavigation
        var rendered: AssistantNavigationFrame? = null
        navigation = AssistantScreenNavigation(
            { store.uiState.value },
            store::updateComposer,
            { state, value -> store.updateVoiceTranscript(state.voiceVisit, value, state) },
            { true },
            store::startNewThread,
        ) { frame ->
            if (rendered !== frame) actions.invalidate()
            rendered = frame
        }
        actions = ScreenActions(navigation::describe)
        val owner = Any()
        fun offer() = actions.offer(owner, navigation.current())
        suspend fun press(id: String) = actions.perform(owner, navigation.current(), id, ScreenInput.Press)
        var drawerClosed = CompletableDeferred<Boolean>()
        val navigate: suspend (AssistantNavigationControl) -> Boolean = navigate@{ control ->
            if (control == AssistantNavigationControl.OPEN_RUNTIME_FROM_THREADS) {
                val opened = navigation.openRuntimeFromThreads(
                    store.uiState.value,
                    closeDrawer = { drawerClosed.await() },
                    openRuntime = { store.setRuntimeSheetOpen(true) },
                )
                if (!opened) return@navigate false
            }
            if (control == AssistantNavigationControl.OPEN_RUNTIME || control == AssistantNavigationControl.CLOSE_RUNTIME) {
                store.setRuntimeSheetOpen(control == AssistantNavigationControl.OPEN_RUNTIME)
            }
            if (control == AssistantNavigationControl.OPEN_ATTACH) store.setAttachSheetOpen(true)
            if (control == AssistantNavigationControl.OPEN_SEARCH) {
                store.setAttachSheetOpen(false)
                search = AssistantSearch("")
            }
            if (control == AssistantNavigationControl.CLOSE_SEARCH) search = null
            val accepted = if (control == AssistantNavigationControl.CLOSE_VOICE_INPUT) {
                val current = store.uiState.value
                store.closeVoiceSheet(current.voiceVisit, current)
            } else true
            if (accepted) {
                panel = control.to
                navigation.current()
            }
            accepted
        }
        fun commit() {
            val drawn = search
            val state = store.uiState.value
            val matches = assistantSearchMatches(state.visibleTurns, drawn?.query.orEmpty())
            navigation.committed(state, { panel.takeIf { search === drawn } }, drawn, { search = it }, matches, navigate)
        }
        navigation.placed(AssistantNavigationControl.OPEN_THREADS) { true }
        navigation.placed(AssistantNavigationControl.OPEN_RUNTIME) { true }
        navigation.placed(AssistantComposerControl) { true }
        commit()

        val chat = requireNotNull(offer())
        assertEquals(listOf("Threads", "Runtime status", "Message Alpha"), chat.targets.map { it.label })
        val drawerReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(chat.targets[0].id) }
        assertFalse(drawerReceipt.isCompleted)
        assertNull(offer())
        navigation.placed(AssistantNavigationControl.CLOSE_THREADS) { true }
        assertTrue(drawerReceipt.await() == true)
        val drawer = requireNotNull(offer())
        assertEquals("assistant-threads" to "Close threads", drawer.layer to drawer.targets.single().label)
        assertFalse(press(chat.targets[1].id) == true)
        assertTrue(press(drawer.targets.single().id) == true)

        val reopenedChat = requireNotNull(offer())
        val runtimeReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(reopenedChat.targets[1].id) }
        commit()
        assertFalse(runtimeReceipt.isCompleted)
        navigation.placed(AssistantNavigationControl.CLOSE_RUNTIME) { true }
        assertTrue(runtimeReceipt.await() == true)
        val runtime = requireNotNull(offer())
        assertEquals("assistant-runtime" to "Close runtime status", runtime.layer to runtime.targets.single().label)
        val returnReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(runtime.targets.single().id) }
        commit()
        assertFalse(returnReceipt.isCompleted)
        navigation.removed(AssistantNavigationControl.CLOSE_RUNTIME)
        assertTrue(returnReceipt.await() == true)
        assertEquals(threadId to "Private unsent fixture", store.uiState.value.let { it.activeThreadId to it.composerText })

        var footerVisible = false
        navigation.placed(AssistantNavigationControl.OPEN_RUNTIME_FROM_THREADS) { footerVisible }
        assertEquals(true, press(requireNotNull(offer()).targets.single { it.label == "Threads" }.id))
        assertEquals("Close threads", requireNotNull(offer()).targets.single().label)
        fun footerId() = requireNotNull(offer()).targets.single { it.label == "Runtime status" }.id
        footerVisible = true
        val clipped = footerId()
        footerVisible = false
        assertEquals(false, press(clipped))
        footerVisible = true
        val retiredDrawer = async(start = CoroutineStart.UNDISPATCHED) { press(footerId()) }
        navigation.retire()
        commit()
        drawerClosed.complete(true)
        assertEquals(false, retiredDrawer.await())
        assertFalse(store.uiState.value.isRuntimeSheetOpen)

        drawerClosed = CompletableDeferred()
        val editedDrawer = async(start = CoroutineStart.UNDISPATCHED) { press(footerId()) }
        store.updateComposer("Edited while closing")
        drawerClosed.complete(true)
        assertEquals(false, editedDrawer.await())
        assertEquals(false to "Edited while closing", store.uiState.value.let { it.isRuntimeSheetOpen to it.composerText })
        store.updateComposer("Private unsent fixture")
        commit()

        drawerClosed = CompletableDeferred()
        val fromThreads = async(start = CoroutineStart.UNDISPATCHED) { press(footerId()) }
        assertFalse(fromThreads.isCompleted)
        assertFalse(store.uiState.value.isRuntimeSheetOpen)
        drawerClosed.complete(true)
        runCurrent()
        assertTrue(store.uiState.value.isRuntimeSheetOpen)
        commit()
        assertNull(offer())
        assertFalse(fromThreads.isCompleted)
        navigation.placed(AssistantNavigationControl.CLOSE_RUNTIME) { true }
        assertEquals(true, fromThreads.await())
        val fromDrawer = requireNotNull(offer())
        assertEquals("assistant-runtime" to "Close runtime status", fromDrawer.layer to fromDrawer.targets.single().label)
        val closeStatus = async(start = CoroutineStart.UNDISPATCHED) { press(fromDrawer.targets.single().id) }
        commit()
        navigation.removed(AssistantNavigationControl.CLOSE_RUNTIME)
        assertEquals(true, closeStatus.await())
        assertEquals(threadId to "Private unsent fixture", store.uiState.value.let { it.activeThreadId to it.composerText })

        navigation.placed(AssistantNavigationControl.OPEN_ATTACH) { true }
        val attach = requireNotNull(offer()).targets.single { it.label == "Attach" }
        val attachReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(attach.id) }
        panel = AssistantPanel.CHAT
        commit()
        assertNull(offer())
        panel = AssistantPanel.ATTACH
        navigation.placed(AssistantNavigationControl.OPEN_SEARCH) { true }
        assertTrue(attachReceipt.await() == true)
        val openSearch = requireNotNull(offer()).targets.single()
        assertEquals("Search chat", openSearch.label)
        val searchReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(openSearch.id) }
        navigation.placed(AssistantSearchControl) { true }
        navigation.placed(AssistantNavigationControl.CLOSE_SEARCH) { true }
        commit()
        assertNull(offer())
        navigation.removed(AssistantNavigationControl.OPEN_SEARCH)
        assertTrue(searchReceipt.await() == true)
        val inline = requireNotNull(offer())
        assertEquals(listOf("Search messages", "Close search"), inline.targets.map { it.label })
        val query = inline.targets.first().id
        assertFalse(actions.perform(owner, navigation.current(), query, ScreenInput.Fill("line\nbreak")) == true)
        val queryReceipt = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(owner, navigation.current(), query, ScreenInput.Fill("  Orchid"))
        }
        assertFalse(queryReceipt.isCompleted)
        assertNull(offer())
        commit()
        assertTrue(queryReceipt.await() == true)
        assertEquals("  Orchid", search?.query)
        val edited = requireNotNull(offer()).targets.first().id
        search = AssistantSearch("owner edit")
        assertNull(offer())
        commit()
        assertFalse(actions.perform(owner, navigation.current(), edited, ScreenInput.Fill("stale")) == true)
        val closeSearch = requireNotNull(offer()).targets.single { it.label == "Close search" }
        val closeReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(closeSearch.id) }
        commit()
        assertFalse(closeReceipt.isCompleted)
        navigation.removed(AssistantNavigationControl.CLOSE_SEARCH)
        navigation.removed(AssistantSearchControl)
        assertTrue(closeReceipt.await() == true)
        assertNull(search)
        assertEquals(threadId to "Private unsent fixture", store.uiState.value.let { it.activeThreadId to it.composerText })

        val literal = "  New unsent café draft\n"
        val draft = requireNotNull(offer()).targets.single { it.label == "Message Alpha" }
        val fillReceipt = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(owner, navigation.current(), draft.id, ScreenInput.Fill(literal))
        }
        assertFalse(fillReceipt.isCompleted)
        assertNull(offer())
        assertEquals(literal, store.uiState.value.composerText)
        commit()
        assertTrue(fillReceipt.await() == true)
        assertEquals(threadId, store.uiState.value.activeThreadId)
        assertFalse(actions.perform(owner, navigation.current(), draft.id, ScreenInput.Fill("stale")) == true)
        navigation.removed(AssistantComposerControl)
        assertTrue(requireNotNull(offer()).targets.none { it.role == "field" })
        assertEquals(literal, store.uiState.value.composerText)
        assertTrue(store.uiState.value.activeThread?.turns.orEmpty().isEmpty())

        val closeInput = AssistantNavigationControl.CLOSE_VOICE_INPUT
        store.openVoiceSheet()
        panel = AssistantPanel.VOICE_FALLBACK
        commit()
        assertNull(offer())
        navigation.placed(closeInput) { true }
        assertEquals("Close voice input", requireNotNull(offer()).targets.single().label)
        navigation.placed(AssistantVoicePromptControl) { true }
        val fallback = requireNotNull(offer())
        assertEquals("assistant-voice-fallback", fallback.layer)
        assertEquals(listOf("Close voice input" to "button", "Voice prompt" to "field"), fallback.targets.map { it.label to it.role })
        val emptyInput = fallback.targets.first().id
        val prompt = fallback.targets.last().id
        val voiceLiteral = "  Retain unsent voice input\n"
        assertFalse(actions.perform(Any(), navigation.current(), prompt, ScreenInput.Fill("other caller")) == true)
        assertFalse(press(prompt) == true)
        val voiceReceipt = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(owner, navigation.current(), prompt, ScreenInput.Fill(voiceLiteral))
        }
        assertFalse(voiceReceipt.isCompleted)
        assertNull(offer())
        assertEquals(voiceLiteral, store.uiState.value.voiceInput?.transcript)
        commit()
        assertTrue(voiceReceipt.await() == true)
        assertEquals("Voice prompt" to "field", requireNotNull(offer()).targets.single().let { it.label to it.role })
        assertFalse(press(emptyInput) == true)
        val typed = store.uiState.value
        assertFalse(store.closeVoiceSheet(typed.voiceVisit, typed))
        assertEquals(voiceLiteral, store.uiState.value.voiceInput?.transcript)
        store.closeVoiceSheet()
        panel = AssistantPanel.CHAT
        commit()
        navigation.removed(closeInput)
        navigation.removed(AssistantVoicePromptControl)

        store.openVoiceSheet()
        panel = AssistantPanel.VOICE_FALLBACK
        commit()
        navigation.placed(closeInput) { true }
        val captured = store.uiState.value
        store.updateComposer("Owner's updated chat draft")
        assertFalse(store.closeVoiceSheet(captured.voiceVisit, captured))
        assertEquals("Owner's updated chat draft", store.uiState.value.composerText)
        store.updateComposer(literal)
        commit()
        val currentClose = requireNotNull(offer()).targets.single().id
        assertFalse(press(emptyInput) == true)
        assertFalse(actions.perform(owner, navigation.current(), prompt, ScreenInput.Fill("stale prompt")) == true)
        val fallbackReceipt = async(start = CoroutineStart.UNDISPATCHED) { press(currentClose) }
        commit()
        assertFalse(fallbackReceipt.isCompleted)
        assertNull(offer())
        navigation.removed(closeInput)
        assertTrue(fallbackReceipt.await() == true)
        assertEquals(threadId to literal, store.uiState.value.let { it.activeThreadId to it.composerText })

        voice.recognitionAvailable = true
        store.openVoiceSheet()
        panel = AssistantPanel.VOICE_FALLBACK
        navigation.placed(AssistantVoicePromptControl) { true }
        commit()
        assertNull(offer())
        voice.partialCallback?.invoke("Retain actual recognition")
        voice.endedCallback?.invoke()
        commit()
        assertNull(offer())
        val recognized = store.uiState.value
        assertFalse(store.updateVoiceTranscript(recognized.voiceVisit, "unavailable edit", recognized))
        assertEquals("Retain actual recognition", store.uiState.value.voiceInput?.transcript)
        assertTrue(store.uiState.value.activeThread?.turns.orEmpty().isEmpty())

        val history = InMemoryAssistantPersistence().apply {
            saveThreadHeader(AssistantThread("local", "Private", "Earlier", emptyList()), 1)
            appendTurn("local", AssistantTurn("a", TurnAuthor.USER, "First ORCHID", "Earlier"), 1)
            appendTurn("local", AssistantTurn("b", TurnAuthor.ASSISTANT, "Other answer", "Earlier"), 2)
            appendTurn("local", AssistantTurn("c", TurnAuthor.USER, "Second orchid", "Earlier"), 3)
        }
        store.replaceOwner(history)
        store.updateComposer(literal)
        val unchanged = store.uiState.value
        navigation.removed(AssistantVoicePromptControl)
        panel = AssistantPanel.SEARCH
        search = AssistantSearch("absent")
        navigation.placed(AssistantSearchControl) { true }
        navigation.placed(AssistantNavigationControl.CLOSE_SEARCH) { true }
        navigation.placed(AssistantSearchStep.PREVIOUS) { true }
        var nextVisible = true
        navigation.placed(AssistantSearchStep.NEXT) { nextVisible }
        commit()
        val empty = requireNotNull(offer())
        assertEquals(2, empty.targets.size)
        nextVisible = false
        val fillSearch = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(owner, navigation.current(), empty.targets.first().id, ScreenInput.Fill("  Orchid"))
        }
        commit()
        assertTrue(fillSearch.await() == true)
        assertEquals(2, requireNotNull(offer()).targets.size)
        nextVisible = true
        fun stepId(label: String) = requireNotNull(offer()).targets.single { it.label == label }.id
        val stale = stepId("Next match")
        navigation.removed(AssistantSearchControl)
        assertEquals(listOf("Close search"), requireNotNull(offer()).targets.map { it.label })
        navigation.placed(AssistantSearchControl) { true }
        navigation.removed(AssistantNavigationControl.CLOSE_SEARCH)
        assertEquals(listOf("Search messages"), requireNotNull(offer()).targets.map { it.label })
        navigation.placed(AssistantNavigationControl.CLOSE_SEARCH) { true }
        assertFalse(press(stale) == true)
        assertEquals(setOf("Previous match", "Next match", "Search messages", "Close search"),
            requireNotNull(offer()).targets.map { it.label }.toSet())
        for ((label, turn) in listOf("Next match" to 2, "Next match" to 0, "Previous match" to 2)) {
            val before = requireNotNull(search)
            val receipt = async(start = CoroutineStart.UNDISPATCHED) { press(stepId(label)) }
            commit()
            val moved = requireNotNull(search)
            assertTrue(moved !== before)
            assertEquals("  Orchid", moved.query)
            navigation.matchDrawn(before, turn)
            navigation.matchDrawn(moved, 1)
            runCurrent()
            assertFalse(receipt.isCompleted)
            navigation.matchDrawn(moved, turn)
            assertTrue(receipt.await() == true)
        }
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) { press(stepId("Previous match")) }
        val retired = requireNotNull(search)
        search = AssistantSearch("Other")
        commit()
        navigation.matchDrawn(retired, 0)
        assertNull(interrupted.await())
        val previous = requireNotNull(search)
        val single = async(start = CoroutineStart.UNDISPATCHED) { press(stepId("Next match")) }
        commit()
        assertTrue(search !== previous)
        navigation.matchDrawn(requireNotNull(search), 1)
        assertTrue(single.await() == true)
        val departed = async(start = CoroutineStart.UNDISPATCHED) { press(stepId("Next match")) }
        navigation.retire()
        assertNull(departed.await())
        assertTrue(store.uiState.value === unchanged)
        assertEquals(unchanged.visibleTurns, history.loadThreads().single().turns)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun threadsNewKeepsOwnerDraftsAndWaitsForTheNewEmptyChatToBeDrawn() = runTest {
        val persistence = InMemoryAssistantPersistence()
        val prior = AssistantThread("prior", "Private conversation title", "Earlier", emptyList())
        val priorTurn = AssistantTurn("prior-turn", TurnAuthor.USER, "Private conversation message", "Earlier")
        persistence.saveThreadHeader(prior, 1)
        persistence.appendTurn(prior.id, priorTurn, 1)
        val store = createStore(persistence)
        val before = persistence.loadThreads()
        var panel: AssistantPanel? = AssistantPanel.THREADS
        var importing = false
        lateinit var actions: ScreenActions<Any, AssistantNavigationFrame>
        var rendered: AssistantNavigationFrame? = null
        val navigation = AssistantScreenNavigation(
            { store.uiState.value },
            store::updateComposer,
            { state, value -> store.updateVoiceTranscript(state.voiceVisit, value, state) },
            { !importing },
            { state -> if (importing) null else store.startNewThread(state) },
        ) { frame ->
            if (rendered !== frame) actions.invalidate()
            rendered = frame
        }
        actions = ScreenActions(navigation::describe)
        val owner = Any()
        val close = AssistantNavigationControl.CLOSE_THREADS
        val new = AssistantNewThreadControl
        fun commit() = navigation.committed(store.uiState.value, { panel }) { control ->
            if (control != close) false else {
                panel = null
                true
            }
        }
        fun offer() = requireNotNull(actions.offer(owner, navigation.current()))
        fun newId() = offer().targets.single { it.label == new.label }.id
        suspend fun press(id: String) = actions.perform(owner, navigation.current(), id, ScreenInput.Press)
        fun closeOnly() = assertEquals(listOf(close.label), offer().targets.map { it.label })

        navigation.placed(close) { true }
        navigation.placed(new) { true }
        commit()
        val beforeEdit = newId()
        store.updateComposer(" ")
        commit()
        closeOnly()
        assertEquals(false, press(beforeEdit))
        assertEquals(" ", store.uiState.value.composerText)
        store.updateComposer("")
        commit()
        val beforeImport = newId()
        importing = true
        closeOnly()
        assertEquals(false, press(beforeImport))
        assertEquals(before, persistence.loadThreads())
        importing = false
        val oldVisit = newId()
        panel = null
        commit()
        assertNull(actions.offer(owner, navigation.current()))
        panel = AssistantPanel.THREADS
        commit()
        assertEquals(false, press(oldVisit))
        val id = newId()
        val receipt = async(start = CoroutineStart.UNDISPATCHED) { press(id) }
        assertFalse(receipt.isCompleted)
        val written = requireNotNull(store.uiState.value.activeThread)
        assertFalse(written.id == prior.id)
        assertEquals(listOf(written) + before, persistence.loadThreads())
        assertTrue(written.turns.isEmpty())

        panel = AssistantPanel.CHAT
        navigation.placed(AssistantNavigationControl.OPEN_THREADS) { true }
        commit()
        runCurrent()
        assertFalse(receipt.isCompleted)
        navigation.placed(AssistantComposerControl) { true }
        runCurrent()
        assertTrue(receipt.isCompleted)
        assertEquals(true, receipt.await())
        assertEquals("assistant-chat", offer().layer)
        assertEquals("" to written.id, store.uiState.value.let { it.composerText to it.activeThreadId })
        assertEquals(false, press(id))
        assertEquals(listOf(written) + before, persistence.loadThreads())
    }

    @Test
    fun sqliteSchemaAndReceiptCodecRoundTripCleanly() {
        assertTrue(AssistantDbSchema.CREATE_THREADS_SQL.contains("CREATE TABLE IF NOT EXISTS threads"))
        assertTrue(AssistantDbSchema.CREATE_TURNS_SQL.contains("receipts_json TEXT NOT NULL"))

        val receipts = listOf(
            ToolCallReceipt(
                id = "r1",
                category = ToolReceiptCategory.PHONE_USE,
                title = "Phone Use · VirtualDisplay",
                summary = "Checked \"Keychron\" order #KC-4821",
                executionTier = "VirtualDisplay",
                verified = true,
            ),
            ToolCallReceipt(
                id = "r2",
                category = ToolReceiptCategory.MESSAGES,
                title = "Messages · Draft",
                summary = "Sent {draft} to Maya",
                executionTier = "Direct OS",
                verified = false,
            ),
        )
        val json = AssistantDbSchema.serializeReceipts(receipts)
        val parsed = AssistantDbSchema.deserializeReceipts(json)
        assertEquals(receipts, parsed)
        val partial = """[{"id":"r","category":"MESSAGES","title":"Draft","verified" : false},
            {"id":"s","category":"MESSAGES","title":"Draft","verified":"true"},
            {"id":"t","category":"MESSAGES","title":"Draft"}]"""
        assertEquals(listOf(false, false, false), AssistantDbSchema.deserializeReceipts(partial).map { it.verified })
    }

    // spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"
    @Test
    fun newForkEditAndRestoredSelectionUseSeparateResidentConversations() = runTest {
        val database = InMemoryAssistantPersistence()
        val broker = CalendarBroker()
        val first = createStore(persistence = database, probe = broker)
        assertEquals(ConversationRoute.Latest, first.uiState.value.conversationRoute)
        first.startNewThread()
        assertEquals(ConversationRoute.New(), first.uiState.value.conversationRoute)
        first.submitPrompt(explicitPrompt = "first only")
        val firstId = first.uiState.value.activeThreadId
        first.submitPrompt(explicitPrompt = "later content")
        assertEquals(1, broker.creates)
        first.startNewThread()
        assertEquals(ConversationRoute.New(), first.uiState.value.conversationRoute)
        first.submitPrompt(explicitPrompt = "second only")
        assertEquals(2, broker.creates)
        assertEquals("/api/conversations/conversation-2/messages", broker.frames.last().path)
        assertFalse(broker.frames.last().bodyJson.orEmpty().contains("first only"))
        val restored = createStore(persistence = database, probe = broker)
        restored.selectThread(firstId)
        assertEquals(ConversationRoute.Existing("conversation-1"), restored.uiState.value.conversationRoute)
        restored.submitPrompt(explicitPrompt = "first continued")
        assertEquals("/api/conversations/conversation-1/messages", broker.frames.last().path)

        val turns = restored.uiState.value.activeThread!!.turns
        val fork = restored.forkConversationFromTurn(turns[1].id)
        assertEquals(ConversationRoute.New(), restored.uiState.value.conversationRoute)
        restored.submitPrompt(explicitPrompt = "from fork")
        assertEquals("/api/conversations/conversation-3/messages", broker.frames.last().path)
        assertTrue(broker.frames.last().bodyJson.orEmpty().contains("first only"))
        assertFalse(broker.frames.last().bodyJson.orEmpty().contains("later content"))
        restored.selectThread(firstId)
        restored.startEditingTurn(turns[2].id)
        restored.updateComposer("replacement")
        restored.submitPrompt()
        assertEquals("/api/conversations/conversation-4/messages", broker.frames.last().path)
        assertTrue(broker.frames.last().bodyJson.orEmpty().contains("replacement"))
        assertFalse(broker.frames.last().bodyJson.orEmpty().contains("later content"))
        assertFalse(broker.frames.last().bodyJson.orEmpty().contains("first continued"))
        restored.selectThread(requireNotNull(fork))
        assertEquals(ConversationRoute.Existing("conversation-3"), restored.uiState.value.conversationRoute)
        val returned = createStore(persistence = database, probe = broker)
        assertEquals(fork, returned.uiState.value.activeThreadId)
        assertEquals(firstId, returned.uiState.value.originalThreadId)
        returned.selectThread(requireNotNull(returned.uiState.value.originalThreadId))
        assertEquals(ConversationRoute.Existing("conversation-4"), returned.uiState.value.conversationRoute)
        assertNull(returned.uiState.value.originalThreadId)

        returned.forkConversationFromTurn(returned.uiState.value.visibleTurns.first().id)
        broker.refuseMessages = true
        returned.submitPrompt(explicitPrompt = "refused once")
        assertEquals(ConversationRoute.New(), createStore(persistence = database, probe = broker).uiState.value.conversationRoute)
        broker.refuseMessages = false
        returned.retryLastPrompt()
        returned.submitPrompt()
        val resent = JSONObject(broker.frames.last().bodyJson.orEmpty()).getString("text")
        assertTrue(resent, resent.startsWith("Earlier in this chat:\nUser: first only") && resent.endsWith("refused once"))
        assertEquals(1, Regex("refused once").findAll(resent).count())
        assertEquals(ConversationRoute.Existing("conversation-6"), returned.uiState.value.conversationRoute)

        returned.startNewThread()
        val emoji = "\uD83D\uDE00"
        val long = "a".repeat(31) + emoji + "b".repeat(246) + emoji
        returned.submitPrompt(explicitPrompt = long)
        assertEquals("a".repeat(31), returned.uiState.value.activeThread!!.title)
        returned.startReplyToTurn(returned.uiState.value.visibleTurns.first().id)
        returned.updateComposer("Why?")
        returned.submitPrompt()
        assertEquals(
            "Quoting: \"${long.dropLast(2)}\"\n\nWhy?",
            JSONObject(broker.frames.last().bodyJson.orEmpty()).getString("text"),
        )
    }

    @Test
    fun notificationSelectsTheLocalThreadByResidentConversationAndProtectsUnsentDrafts() = runTest {
        val store = createStore(probe = CalendarBroker())
        store.startNewThread()
        store.submitPrompt(explicitPrompt = "first")
        val first = store.uiState.value.activeThreadId
        store.startNewThread()
        store.submitPrompt(explicitPrompt = "second")
        fun request(id: String) = VerifiedAgentOpen("alpha://assistant/thread/$id", null, 0, null, null)
        assertTrue(AssistantAgentOpenHandler.apply(store, request("conversation-1")))
        assertEquals(first, store.uiState.value.activeThreadId)
        assertFalse(AssistantAgentOpenHandler.apply(store, request("conversation-missing")))
        store.updateComposer("unfinished")
        assertFalse(AssistantAgentOpenHandler.apply(store, request("conversation-2")))
        assertEquals(first, store.uiState.value.activeThreadId)
    }

    private class NoticeBroker(session: ResidentSession) : BinderBrokerProbe by CalendarBroker() {
        override val ownerSession = MutableStateFlow<ResidentSession?>(session)
        val conversation = "11111111-1111-4111-8111-111111111111"
        val message = "22222222-2222-4222-8222-222222222222"
        val uri = "alpha://assistant/thread/$conversation?messageId=$message"
        val path = "/api/conversations/$conversation/messages"
        val pages = mutableMapOf<String, String>()
        val calls = java.util.Collections.synchronizedList(mutableListOf<BrokerRequestFrame>())

        fun page(indices: Iterable<Int>, flags: String = ""): String {
            val rows = indices.joinToString(",") { n ->
                val id = if (n == 201) message else "m-$n"
                """{"id":"$id","timestamp":$n,"role":"assistant","text":"Reply $n"}"""
            }
            return """{"messages":[$rows]$flags}"""
        }

        private val replies = CalendarBroker()
        var listing = """{"conversations":[{"id":"other"},{"id":"$conversation","title":"Scheduled"}]}"""
        var history = """{"messages":[{"id":"before","role":"user","text":"Daily check"},
            {"id":"$message","role":"assistant","text":"The result"},
            {"id":"after","role":"assistant","text":"Newer"}]}"""
        var beforePage: suspend () -> Unit = {}
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            calls.add(frame)
            if (frame.method == "POST") return replies.request(frame, timeoutMs)
            val body = if (frame.path == "/api/conversations") listing else {
                beforePage()
                if (pages.isEmpty()) history else pages.getValue(frame.path)
            }
            return BrokerResponseFrame(frame.callId, 200, body)
        }
        fun tap(link: String = uri) = VerifiedAgentOpen(link, null, 0, null, null)
    }

    // spec/app/assistant/chats.md, "A hit opens its conversation around its message, and another conversation only while the turn and the composer are free"
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun onlyTheLatestNoticeOpensAfterClearingAnotherChatsDraftAndQuote() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        val db = InMemoryAssistantPersistence()
        db.saveThreadHeader(AssistantThread("dinner", "Dinner", "Now", emptyList(), "other"), 1L)
        db.appendTurn("dinner", AssistantTurn("local", TurnAuthor.USER, "Dinner plans?", "Now"), 0)
        val store = createStore(persistence = db, probe = broker)
        store.startReplyToTurn("local")
        store.updateComposer("Keep")
        fun receive(tap: VerifiedAgentOpen) = async(start = CoroutineStart.UNDISPATCHED) {
            AssistantAgentOpenHandler.awaitNoticeComposer(store, tap)
            AssistantAgentOpenHandler.open(store, tap, broker, owner) { true }
        }
        val earlier = receive(broker.tap(broker.uri.substringBefore('?')))
        assertFalse(earlier.isCompleted)
        earlier.cancel()
        val latest = receive(broker.tap())
        assertFalse(latest.isCompleted)
        assertEquals("Keep", store.uiState.value.composerText)
        store.updateComposer("")
        runCurrent()
        assertFalse(latest.isCompleted)
        assertEquals("local", store.uiState.value.replyingToTurn?.id)
        assertEquals("dinner", store.uiState.value.activeThreadId)
        assertTrue(broker.calls.isEmpty())
        store.clearReplyQuote()
        assertTrue(latest.await())
        assertTrue(earlier.isCancelled)
        assertEquals(1, store.uiState.value.noticePage?.anchor)
        assertEquals(listOf("/api/conversations", "/api/conversations/${broker.conversation}/messages?around=${broker.message}"), broker.calls.map { it.path })
        assertTrue(broker.calls.all { it.method == "GET" })
    }

    // spec/app/assistant/chats.md, "A page of the conversation showing is taken only from the newest asking"
    @Test
    fun noticeStorageFailureLeavesTheCurrentChatAndRefusesTheOpen() = runTest {
        for (known in listOf(false, true)) for (failure in listOf("throw", "refused", "owner")) {
            val owner = session('a', 1)
            val broker = NoticeBroker(owner)
            val saved = InMemoryAssistantPersistence()
            if (known) saved.saveThreadHeader(AssistantThread("prior", "Prior", "", emptyList(), broker.conversation), 1L)
            var attempted = false
            val db = object : AssistantPersistence by saved {
                override fun selectNoticeThread(thread: AssistantThread, insertAt: Long?, current: () -> Boolean): Boolean {
                    attempted = true
                    assertEquals(known, insertAt == null)
                    assertTrue(current())
                    if (failure == "throw") error("Storage unavailable")
                    if (failure == "refused") return false
                    broker.ownerSession.value = session('b', 2)
                    assertFalse(current())
                    return saved.selectNoticeThread(thread, insertAt, current)
                }
            }
            val store = createStore(persistence = db, probe = broker)
            store.startNewThread()
            val before = store.uiState.value
            assertFalse(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
            assertTrue(attempted)
            assertTrue(store.uiState.value === before)
            assertEquals(before.activeThreadId, saved.selectedThreadId)
            assertEquals(before.threads.map { it.id }.toSet(), saved.loadThreads().map { it.id }.toSet())
            assertTrue(broker.calls.all { it.method == "GET" })
        }
    }

    @org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
    @org.robolectric.annotation.Config(sdk = [34])
    class NoticeSelectionDatabaseTest {
        @Test
        fun failedFinalWriteOrLostOwnerRollsBackTheWholeNoticeImport() {
            val context = org.robolectric.RuntimeEnvironment.getApplication()
            val scope = "a".repeat(64)
            val session = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"$scope","epoch":1}"""))
            AlphaAssistantDatabase(context, session).use { helper ->
                val db = SqliteAssistantPersistence(helper)
                val before = AssistantThread("prior", "Prior", "", emptyList(), "original", updatedEpochSec = 1L)
                db.saveThreadHeader(before, 1L)
                db.selectedThreadId = before.id
                val row = AssistantTurn("reply", TurnAuthor.ASSISTANT, "Scheduled", "")
                val page = AssistantThread("next", "Next", "", listOf(row), "incoming", updatedEpochSec = 2L)
                val sql = helper.writableDatabase
                fun unchanged() {
                    assertEquals(before.id, db.selectedThreadId)
                    assertEquals(listOf(before), db.loadThreads())
                    sql.rawQuery("SELECT COUNT(*) FROM turns", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(0, it.getInt(0))
                    }
                }
                sql.execSQL("CREATE TRIGGER refuse BEFORE INSERT ON meta BEGIN SELECT RAISE(IGNORE); END")
                assertFalse(db.selectNoticeThread(page, 2L) { true })
                unchanged()
                sql.execSQL("DROP TRIGGER refuse")
                var checks = 0
                assertFalse(db.selectNoticeThread(page, 2L) { ++checks == 1 })
                unchanged()
                assertTrue(db.selectNoticeThread(page, 2L) { true })
                assertEquals(page.id, db.selectedThreadId)
                assertEquals(listOf(page, before), db.loadThreads())
            }
        }
    }

    // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
    @Test
    fun aCenteredNoticeProbesBothFullSidesAndCachesTheLatestPageSeparately() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        val db = InMemoryAssistantPersistence()
        val store = createStore(persistence = db, probe = broker)
        val path = broker.path
        val center = "$path?around=${broker.message}"
        val before = "$path?before=101&beforeId=m-101&limit=1"
        val after = "$path?around=m-301"
        broker.pages[center] = broker.page(101..301)
        broker.pages[before] = broker.page(listOf(100))
        broker.pages[after] = broker.page(201..302)
        broker.pages[path] = broker.page(103..302, ""","hasMore":true""")

        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
        val state = store.uiState.value
        val centered = requireNotNull(state.noticePage)
        assertEquals(100, centered.anchor)
        assertEquals("Reply 201", state.visibleTurns[centered.anchor].text)
        assertEquals("m-101", centered.earlier)
        assertEquals("m-301", centered.later)
        val cached = db.loadThreads().single { it.id == state.activeThreadId }.turns
        assertEquals("Reply 103", cached.first().text)
        assertEquals("Reply 302", cached.last().text)
        assertEquals(listOf("/api/conversations", center), broker.calls.take(2).map { it.path })
        assertEquals(listOf(before, after, path).sorted(), broker.calls.drop(2).map { it.path }.sorted())

        broker.pages[after] = broker.page(201..302, ""","hasEarlier":true,"hasLater":false""")
        assertTrue(AssistantAgentOpenHandler.page(store, requireNotNull(centered.later), broker, owner) { true })
        val newer = store.uiState.value
        val page = requireNotNull(newer.noticePage)
        assertEquals("Reply 301", newer.visibleTurns[page.anchor].text)
        assertEquals(broker.message, page.earlier)
        assertNull(page.later)
        assertEquals(listOf("/api/conversations", after), broker.calls.drop(5).map { it.path })
        store.updateComposer("Draft on the same chat")
        assertTrue(AssistantAgentOpenHandler.page(store, requireNotNull(page.earlier), broker, owner) { true })
        assertEquals("Draft on the same chat", store.uiState.value.composerText)
        assertEquals("Reply 201", store.uiState.value.visibleTurns[100].text)
        assertEquals(cached, db.loadThreads().single { it.id == state.activeThreadId }.turns)
        assertTrue(broker.calls.all { it.method == "GET" && it.bodyJson == null && it.headersJson.contains(owner.ownerScope) })
    }

    // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
    @Test
    fun aRepeatedNeighborDoesNotProveMoreHistoryOrReplaceTheLatestPage() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        val store = createStore(probe = broker)
        val path = broker.path
        broker.pages["$path?around=${broker.message}"] = broker.page(101..301)
        broker.pages["$path?before=101&beforeId=m-101&limit=1"] = broker.page(listOf(102))
        broker.pages["$path?around=m-301"] = broker.page(listOf(301, 300))
        broker.pages[path] = broker.page(302..303)
        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
        val page = requireNotNull(store.uiState.value.noticePage)
        assertNull(page.earlier)
        assertNull(page.later)
        assertEquals("Reply 303", store.uiState.value.activeThread?.turns?.last()?.text)
    }

    // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
    @Test
    fun aFullSideAloneDoesNotProveThereAreEarlierOrLaterMessages() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        val store = createStore(probe = broker)
        val path = broker.path
        broker.pages["$path?around=${broker.message}"] = broker.page(101..301)
        broker.pages["$path?before=101&beforeId=m-101&limit=1"] = broker.page(emptyList())
        broker.pages["$path?around=m-301"] = broker.page(201..301)
        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
        val page = requireNotNull(store.uiState.value.noticePage)
        assertNull(page.earlier)
        assertNull(page.later)
        assertEquals(broker.pages.keys.sorted(), broker.calls.drop(1).map { it.path }.sorted())
        assertTrue(broker.calls.all { it.method == "GET" })
    }

    // spec/app/assistant/chats.md, "A page of the conversation showing is taken only from the newest asking"
    @Test
    fun earlierAcceptsOnlyTheShownEdgeAndRejectsMissingDuplicateOrStaleReplies() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        val store = createStore(probe = broker)
        val path = broker.path
        val around = "$path?around=m-211"
        broker.pages[path] = broker.page(211..215, ""","hasMore":true""")
        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(broker.uri.substringBefore('?')), broker, owner) { true })
        val current = store.uiState.value
        val edge = requireNotNull(current.noticePage?.earlier)
        assertEquals("m-211", edge)
        assertNull(current.noticePage?.later)
        for (invalid in listOf("m-212", "$edge&limit=1")) {
            assertFalse(AssistantAgentOpenHandler.page(store, invalid, broker, owner) { true })
        }
        assertEquals(2, broker.calls.size)
        for (rows in listOf(listOf(209, 210, 212), listOf(210, 211, 211, 212))) {
            broker.pages[around] = broker.page(rows)
            assertFalse(AssistantAgentOpenHandler.page(store, edge, broker, owner) { true })
            assertEquals(listOf("/api/conversations", around), broker.calls.takeLast(2).map { it.path })
            assertEquals(current.visibleTurns, store.uiState.value.visibleTurns)
            assertTrue(current.noticePage === store.uiState.value.noticePage)
        }
        val held = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        broker.beforePage = { held.complete(Unit); resume.await() }
        broker.pages[around] = broker.page(209..215)
        val request = async { AssistantAgentOpenHandler.page(store, edge, broker, owner) { true } }
        held.await()
        store.startNewThread()
        val selected = store.uiState.value.activeThreadId
        assertTrue(selected != current.activeThreadId)
        resume.complete(Unit)
        assertFalse(request.await())
        assertEquals(selected, store.uiState.value.activeThreadId)
        assertNull(store.uiState.value.noticePage)
        assertTrue(broker.calls.all { it.method == "GET" && it.bodyJson == null })
    }

    // spec/app/assistant/chats.md, "A hit opens its conversation around its message, and another conversation only while the turn and the composer are free"
    @Test
    fun scheduledChatOpensAtTheNamedMessageWithoutSendingOrOverwritingLocalHistory() = runTest {
        val session = session('a', 1)
        for (known in listOf(false, true)) {
            val broker = NoticeBroker(session)
            val db = InMemoryAssistantPersistence()
            val local = AssistantTurn("local", TurnAuthor.USER, "Only on phone", "Now")
            if (known) {
                db.saveThreadHeader(AssistantThread("saved", "Local", "Now", emptyList(), broker.conversation), 1L)
                db.appendTurn("saved", local, 0)
            }
            val store = createStore(persistence = db, probe = broker)
            store.startNewThread()
            assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, session) { true })
            val state = store.uiState.value
            assertEquals(ConversationRoute.Existing(broker.conversation), state.conversationRoute)
            assertEquals(1, state.noticePage?.anchor)
            assertEquals(listOf("Daily check", "The result", "Newer"), state.visibleTurns.map { it.text })
            assertEquals("", state.composerText)
            assertFalse(state.isSending)
            assertEquals(listOf("/api/conversations", "/api/conversations/${broker.conversation}/messages?around=${broker.message}"), broker.calls.map { it.path })
            assertTrue(broker.calls.all { it.method == "GET" && it.bodyJson == null && it.headersJson.contains(session.ownerScope) })
            if (known) {
                assertEquals("saved", state.activeThreadId)
                assertEquals(listOf(local), db.loadThreads().single { it.id == "saved" }.turns)
            }
            store.updateComposer("Preserve on the same chat")
            val bare = broker.tap(broker.uri.substringBefore('?'))
            assertTrue(AssistantAgentOpenHandler.open(store, bare, broker, session) { true })
            assertEquals("Preserve on the same chat", store.uiState.value.composerText)
            assertEquals(2, store.uiState.value.noticePage?.anchor)
            assertEquals("/api/conversations/${broker.conversation}/messages", broker.calls.last().path)
            assertEquals(1, store.uiState.value.threads.count { it.conversationId == broker.conversation })
        }
    }

    // spec/app/assistant/composer.md, "Edit and resend puts a message the owner sent in an empty composer, to be sent as a new message"
    @Test
    fun editsAfterANoticeUseOnlyTheDisplayedConversationAndKeepTheOriginal() = runTest {
        val session = session('a', 1)
        val broker = NoticeBroker(session)
        val db = InMemoryAssistantPersistence()
        val local = AssistantTurn("local", TurnAuthor.USER, "Only on phone", "Now")
        db.saveThreadHeader(AssistantThread("saved", "Local", "Now", emptyList(), broker.conversation), 1L)
        db.appendTurn("saved", local, 0)
        val store = createStore(persistence = db, probe = broker)
        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, session) { true })
        store.submitPrompt(explicitPrompt = "Added on phone")
        val shown = store.uiState.value.visibleTurns
        val added = shown.single { it.text == "Added on phone" }
        store.startEditingTurn(added.id)
        assertEquals(added.id, store.uiState.value.editingTurn?.id)
        store.updateComposer("Correction")
        store.submitPrompt()
        val sent = broker.calls.last().bodyJson.orEmpty()
        assertFalse(sent.contains("Only on phone"))
        assertTrue(sent.contains("The result"))
        assertTrue(sent.contains("Correction"))
        assertFalse(sent.contains("Added on phone"))
        val state = store.uiState.value
        assertEquals("saved", state.originalThreadId)
        assertNull(state.noticePage)
        assertTrue(state.visibleTurns.any { it.text == "Correction" })
        assertEquals(local, db.loadThreads().single { it.id == "saved" }.turns.first())
        store.startEditingTurn(state.visibleTurns.first().id)
        store.cancelEditing()
        assertEquals("Daily check", store.uiState.value.composerText)
        store.startEditingTurn(state.visibleTurns.single { it.text == "Correction" }.id)
        assertNull(store.uiState.value.editingTurn)
        assertEquals("Daily check", store.uiState.value.composerText)
    }

    // spec/app/assistant/reply.md, "Read again from history, a reply the owner stopped here before any text settled keeps no bubble, any other stopped or dropped one only says it did not finish, and text that settled before a Stop stays"
    @Test
    fun anUnseenStoppedReplyNeverReachesTheNoticeCacheOrAFork() = runTest {
        for (cause in listOf("stop", "client_left", "runtime", "restart")) {
            val owner = session('a', 1)
            val broker = NoticeBroker(owner)
            broker.history = """{"messages":[{"id":"${broker.message}","role":"assistant",
                "failureKind":"aborted","abortCause":"$cause","text":"Partial response"}]}"""
            val db = InMemoryAssistantPersistence()
            val store = createStore(persistence = db, probe = broker)
            assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
            val state = store.uiState.value
            val turn = state.visibleTurns.single()
            val keep = cause == "runtime" || cause == "restart"
            assertEquals(keep, turn.text.contains("Partial response"))
            assertTrue(turn.text.isNotBlank())
            assertFalse(turn.text == "Partial response")
            assertEquals(0, state.noticePage?.anchor)
            assertEquals(turn, db.loadThreads().single { it.id == state.activeThreadId }.turns.single())
            if (!keep) {
                assertTrue(store.forkConversationFromTurn(turn.id) != null)
                store.submitPrompt(explicitPrompt = "Continue")
                assertTrue(broker.calls.any { it.method == "POST" })
                assertFalse(broker.calls.any { it.bodyJson.orEmpty().contains("Partial response") })
            }
        }
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    fun historyCloudCodeAloneHidesTheProviderDiagnostic() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        broker.history = """{"messages":[{"id":"${broker.message}","role":"assistant",
            "cloudCode":"allowance_exhausted","text":"private diagnostic"}]}"""
        val store = createStore(probe = broker)
        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
        assertEquals(AssistantSendProblem.ACCOUNT.explanation, store.uiState.value.visibleTurns.single().text)
    }

    @Test
    fun failedHistoryRowsKeepTheirMessageTargetWithoutExposingRawProviderDetails() = runTest {
        val owner = session('a', 1)
        val broker = NoticeBroker(owner)
        broker.history = """{"messages":[{"id":"${broker.message}","role":"assistant",
            "failureKind":"rate_limited","text":"raw provider error"}]}"""
        val store = createStore(probe = broker)
        assertTrue(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
        val shown = store.uiState.value
        assertEquals(0, shown.noticePage?.anchor)
        assertTrue(shown.visibleTurns.single().text.isNotBlank())
        assertFalse(shown.visibleTurns.single().text.contains("raw provider error"))
        broker.history = broker.history.replace("\"rate_limited\"", "false")
        assertFalse(AssistantAgentOpenHandler.open(store, broker.tap(), broker, owner) { true })
        assertTrue(shown === store.uiState.value)
    }

    @Test
    fun noticeRequiresTheSameOwnerAndScreenAnUnchangedDraftAndTheExactMessage() = runTest {
        for (case in listOf("draft", "extras", "unlisted", "missing", "duplicate", "owner", "screen", "typing")) {
            val original = session('a', 1)
            val broker = NoticeBroker(original)
            val store = createStore(probe = broker)
            store.startNewThread()
            val prior = store.uiState.value.activeThreadId
            if (case == "draft") store.updateComposer("Keep")
            if (case == "unlisted") broker.listing = """{"conversations":[]}"""
            if (case == "missing") broker.history = broker.history.replace(broker.message, "wrong")
            if (case == "duplicate") broker.history = broker.history.replace("after", broker.message)
            val held = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var showing = true
            if (case in listOf("owner", "screen", "typing")) broker.beforePage = { held.complete(Unit); resume.await() }
            val tap = if (case == "extras") broker.tap(broker.uri + "&prompt=unexpected") else broker.tap()
            val opening = async { AssistantAgentOpenHandler.open(store, tap, broker, original) { showing } }
            if (case in listOf("owner", "screen", "typing")) {
                held.await()
                if (case == "owner") broker.ownerSession.value = session('a', 2)
                if (case == "screen") showing = false
                if (case == "typing") store.updateComposer("Keep")
                resume.complete(Unit)
            }
            assertFalse(case, opening.await())
            assertEquals(prior, store.uiState.value.activeThreadId)
            assertNull(store.uiState.value.noticePage)
            assertEquals(if (case == "typing" || case == "draft") "Keep" else "", store.uiState.value.composerText)
            if (case == "draft" || case == "extras") assertTrue(broker.calls.isEmpty())
            if (case == "unlisted") assertEquals(1, broker.calls.size)
            assertTrue(broker.calls.all { it.method == "GET" })
        }
    }

    @Test
    fun confirmedEffectSurvivesAConversationReloadWithoutAnInventedReceipt() = runTest {
        val probe = object : BinderBrokerProbe by CalendarBroker() {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val body = if (frame.method == "GET") {
                    """{"conversations":[{"id":"one"}]}"""
                } else {
                    """{"failureKind":"timeout","cutOffEffect":"applied","actionResults":[],"fullText":"private diagnostic"}"""
                }
                return BrokerResponseFrame(frame.callId, 200, body)
            }
        }
        val persistence = InMemoryAssistantPersistence()
        val store = createStore(persistence = persistence, probe = probe)
        store.submitPrompt(explicitPrompt = "Reschedule")
        assertNull(store.uiState.value.retryablePrompt)
        val restored = createStore(persistence = persistence, probe = probe).uiState.value.visibleTurns.last()
        assertEquals("Done · reply cut off", restored.text)
        assertTrue(restored.receipts.isEmpty())
    }

    @Test
    fun typedFailuresNeverSpeakDiagnosticsOrReplayAnUnconfirmedTurn() = runTest {
        val cases = listOf(
            """{"failureKind":"credential_invalid","fullText":"private diagnostic"}""" to AssistantSendProblem.SIGN_IN,
            """{"reply":{"type":"error","text":"private diagnostic"},"message":"private diagnostic"}""" to AssistantSendProblem.UNKNOWN,
            """{"planAction":"funding","reply":"private diagnostic"}""" to AssistantSendProblem.ACCOUNT,
            """{"error":"insufficient_credits","text":"private diagnostic"}""" to AssistantSendProblem.ACCOUNT,
            """{"error":"private diagnostic","reply":{"cloudCode":"allowance_exhausted"}}""" to AssistantSendProblem.ACCOUNT,
            """{"failureKind":"provider_issue","error":{"code":"out_of_funds"}}""" to AssistantSendProblem.ACCOUNT,
            """{"code":"auth_required","message":"private diagnostic"}""" to AssistantSendProblem.SIGN_IN,
            """{"error":"private diagnostic","reply":{"failureKind":"no_provider"}}""" to AssistantSendProblem.NO_PROVIDER,
            """{"failureKind":"aborted","effectReceipts":[{"outcome":"applied"}]}""" to AssistantSendProblem.UNKNOWN,
            """{"failureKind":"timeout","cutOffEffect":"applied","text":"private diagnostic","receipts":[
                {"id":"calendar-7","title":"Calendar","detail":"Moved","verified":true,"readbackSnapId":7},
                {"title":"private diagnostic","detail":"bad","verified":true,"readbackSnapId":"8"},
                {"title":"private diagnostic","detail":"bad","verified":true},
                {"title":"private diagnostic","detail":"bad","verified":"true","readbackSnapId":8}
            ]}""" to AssistantSendProblem.APPLIED,
        )
        for ((body, problem) in cases) {
            val posted = mutableListOf<BrokerRequestFrame>()
            val probe = object : BinderBrokerProbe by CalendarBroker() {
                override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                    if (frame.method == "GET") {
                        return BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"visible"}]}""")
                    }
                    posted += frame
                    return BrokerResponseFrame(frame.callId, 200, body)
                }
            }
            val spoken = mutableListOf<String>()
            val speech = object : SpeechOutput {
                override fun speak(utteranceId: String, text: String, onDone: () -> Unit, onError: () -> Unit) {
                    spoken += text
                    onDone()
                }
                override fun stop() = true
                override fun release() = Unit
            }
            val transport = ResilientAlphaAgentTransport(probe = probe).apply { connect() }
            val store = AssistantStore(transport, InMemoryAssistantPersistence(), FakeVoiceBridge(), speechOutput = speech)
            store.openVoiceSheet { _, _ -> }
            store.submitPrompt(explicitPrompt = "Check calendar", fromVoice = true)
            val state = store.uiState.value
            assertTrue(spoken.isEmpty())
            assertEquals(VoiceUiPhase.MUTED, state.voicePhase)
            assertFalse(state.visibleTurns.toString().contains("private diagnostic"))
            if (problem == AssistantSendProblem.APPLIED) {
                val turn = state.visibleTurns.last()
                assertEquals("Done · reply cut off", turn.text)
                assertEquals("calendar-7", turn.receipts.single().id)
                assertTrue(turn.receipts.single().verified)
                assertNull(state.lastError)
            } else {
                assertEquals(problem.explanation, state.lastError)
                assertEquals(TurnAuthor.USER, state.visibleTurns.single().author)
            }
            assertNull(state.retryablePrompt)
            store.retryLastPrompt()
            assertEquals(1, posted.size)
            assertEquals("applied", org.json.JSONObject(posted.single().headersJson).getString("x-eliza-device-cut-off-effect"))
        }
    }

    @Test
    fun aLostLatestConversationCannotRedirectTheSameMessageOrExposePrivateErrors() = runTest {
        for (status in listOf(404, 405, 500, 0)) {
            val frames = mutableListOf<BrokerRequestFrame>()
            val failing = object : BinderBrokerProbe by CalendarBroker() {
                override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
                    frames += frame
                    if (frame.method == "GET") {
                        val id = if (frames.size == 1) "visible" else "elsewhere"
                        return BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"$id"}]}""")
                    }
                    if (status == 0) return null
                    return BrokerResponseFrame(frame.callId, status, """{"error":"private trace and secret values"}""")
                }
            }
            val store = createStore(probe = failing)
            store.submitPrompt(explicitPrompt = "Only here")
            assertEquals(listOf("/api/conversations", "/api/conversations/visible/messages"), frames.map { it.path })
            assertFalse(requireNotNull(store.uiState.value.lastError).contains("private"))
            assertEquals(ConversationRoute.Existing("visible"), store.uiState.value.conversationRoute)
            assertNull(store.uiState.value.retryablePrompt)
            store.retryLastPrompt()
            assertEquals(2, frames.size)
            assertTrue(store.uiState.value.composerText.isEmpty())
        }
    }

    @Test
    fun missingExplicitThreadNeverSendsToLatestOrFallbackChat() = runTest {
        val frames = mutableListOf<BrokerRequestFrame>()
        val failing = object : BinderBrokerProbe by CalendarBroker() {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                frames += frame
                return BrokerResponseFrame(frame.callId, 404, """{"error":"missing"}""")
            }
        }
        val persistence = InMemoryAssistantPersistence()
        persistence.saveThreadHeader(AssistantThread("first", "private", "Now", emptyList(), "missing"), 1L)
        val store = createStore(persistence = persistence, probe = failing)
        store.submitPrompt(explicitPrompt = "private")
        assertEquals(listOf("/api/conversations/missing/messages"), frames.map { it.path })
        assertNull(store.uiState.value.retryablePrompt)
        assertEquals(ConversationRoute.Existing("missing"), store.uiState.value.conversationRoute)
        store.startNewThread()
        store.submitPrompt(explicitPrompt = "new")
        assertEquals(2, frames.size)
        assertEquals(AlphaBinderContract.PATH_CONVERSATIONS, frames.last().path)
        assertEquals("POST", frames.last().method)
        assertEquals("new", store.uiState.value.retryablePrompt)
    }

    @Test
    fun threadHistoryAndReceiptsPersistAcrossRestart() = runTest {
        val sharedDb = InMemoryAssistantPersistence()
        val first = createStore(persistence = sharedDb, probe = CalendarBroker())
        first.startNewThread()
        first.updateComposer("Check my calendar for tomorrow")
        first.submitPrompt()

        val createdThreadId = first.uiState.value.activeThreadId

        // Cold relaunch reading from the same durable database
        val relaunched = createStore(persistence = sharedDb)
        val restored = relaunched.uiState.value.threads.firstOrNull { it.id == createdThreadId }
        assertTrue("Thread must survive restart", restored != null)
        assertEquals(2, restored!!.turns.size)
        assertEquals(TurnAuthor.USER, restored.turns[0].author)
        assertEquals(ToolReceiptCategory.CALENDAR, restored.turns[1].receipts.first().category)
        assertFalse(restored.turns[1].receipts.first().verified)
    }

    @Test
    fun speechRecognizerCallbacksStreamPartialsAndLiveBinderAnswersChat() = runTest {
        val liveProbe = CalendarBroker()
        val fakeVoice = FakeVoiceBridge()
        val store = createStore(voiceBridge = fakeVoice, probe = liveProbe)

        var autoSubmitted: String? = null
        store.openVoiceSheet { _, finalText -> autoSubmitted = finalText }
        assertEquals(VoiceCaptureMode.LISTENING_SPEECH_API, store.uiState.value.voiceInput?.mode)

        fakeVoice.partialCallback?.invoke("Check my evening")
        assertEquals("Check my evening", store.uiState.value.voiceInput?.transcript)

        fakeVoice.finalCallback?.invoke("Check my evening calendar")
        assertEquals("Check my evening calendar", autoSubmitted)

        store.submitPrompt(explicitPrompt = autoSubmitted)
        assertTrue(liveProbe.capturedPaths.contains("POST /api/conversations/conversation-1/messages"))
        val last = store.uiState.value.activeThread!!.turns.last()
        assertEquals("Calendar clear after 5 PM.", last.text)
        assertFalse(AntiSlopGuard.containsCannedAck(last.text))

        store.openVoiceSheet { _, finalText -> autoSubmitted = finalText }
        val retired = store.uiState.value.voiceVisit
        val lateFinal = requireNotNull(fakeVoice.finalCallback)
        fakeVoice.endedCallback?.invoke()
        assertEquals(VoiceCaptureMode.MANUAL_FALLBACK, store.uiState.value.voiceInput?.mode)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertFalse(store.uiState.value.canCloseEmptyVoiceInput)
        store.closeVoiceSheet()

        fakeVoice.recognitionAvailable = false
        store.openVoiceSheet { _, finalText -> autoSubmitted = finalText }
        val current = store.uiState.value
        assertEquals(VoiceCaptureMode.MANUAL_FALLBACK, current.voiceInput?.mode)
        assertFalse(store.closeVoiceSheet(current.voiceVisit, current))
        lateFinal("Retired recognition result")
        store.submitVoiceTranscript(retired, "Retired voice submission")
        assertEquals("Check my evening calendar", autoSubmitted)
        assertEquals(last, store.uiState.value.activeThread?.turns?.last())
        assertTrue(store.uiState.value === current)

        store.updateVoiceTranscript(current.voiceVisit, "Owner's unsent voice draft")
        assertEquals("Owner's unsent voice draft", store.uiState.value.voiceInput?.transcript)
    }

    @Test
    fun startsEmptyWithoutSeededDemoThreadsAndHandlesShareSheetIntents() = runTest {
        val store = createStore(probe = CalendarBroker())
        assertTrue(store.uiState.value.threads.isEmpty())
        assertNull(store.uiState.value.activeThread)

        val sharedTextDraft = AssistantShareIntentParser.extractDraft(
            action = "android.intent.action.SEND",
            mimeType = "text/plain",
            subject = "Log excerpt",
            text = "NullPointerException at Main.kt:42",
            streamUris = emptyList(),
        )
        assertEquals("Log excerpt\nNullPointerException at Main.kt:42", sharedTextDraft)

        val sharedMultiDraft = AssistantShareIntentParser.extractDraft(
            action = "android.intent.action.SEND_MULTIPLE",
            mimeType = "image/*",
            subject = null,
            text = null,
            streamUris = listOf("content://media/1/img1.png", "content://media/1/img2.png"),
        )
        assertEquals("Shared 2 images", sharedMultiDraft)

        store.applySharedDraft(sharedTextDraft!!)
        assertEquals("Log excerpt\nNullPointerException at Main.kt:42", store.uiState.value.composerText)
        assertTrue(store.uiState.value.threads.isEmpty())

        store.submitPrompt()
        assertEquals(1, store.uiState.value.threads.size)
        val active = store.uiState.value.activeThread!!
        assertEquals(2, active.turns.size)
        assertEquals(TurnAuthor.USER, active.turns[0].author)
        assertFalse(AntiSlopGuard.containsCannedAck(active.turns[1].text))
    }

    @Test
    fun incomingSharesAndAgentOpenDoNotOverwriteAnActiveDraft() = runTest {
        val store = createStore()
        store.updateComposer("owner draft")
        store.applySharedDraft("new message")
        assertEquals("owner draft", store.uiState.value.composerText)
        assertTrue(store.uiState.value.attachmentNotice != null)
        val replies = mutableListOf<Boolean>()
        val incoming = VerifiedAgentOpen(
            uri = "alpha://assistant/new?prompt=lost",
            claimId = "a",
            ticket = 1,
            nonce = "b",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, _ -> replies.add(switched) },
        )
        assertFalse(AssistantAgentOpenHandler.apply(store, incoming))
        assertEquals(listOf(false), replies)
        assertEquals("owner draft", store.uiState.value.composerText)
        assertTrue(store.uiState.value.threads.isEmpty())
    }

    @Test
    fun contextBuilderOmitsRawTurnBodiesAndAgentOpenHandlesNewAndPromptDraft() = runTest {
        val store = createStore()
        store.submitPrompt(explicitPrompt = "Private prompt secret-body-9921")
        val state = store.uiState.value
        val snapshot = AssistantContextBuilder.fromState(state)
        val wireJson = snapshot.toBoundedSnapshotJson()
        assertEquals("assistant", snapshot.view)
        assertEquals("chat", snapshot.screen)
        assertEquals(state.activeThreadId, snapshot.focusedEntityId)
        assertFalse(wireJson.contains("secret-body-9921"))

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openPrompt = VerifiedAgentOpen(
            uri = "alpha://assistant/new?prompt=Summarize+today",
            claimId = "c-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(AssistantAgentOpenHandler.apply(store, openPrompt))
        assertEquals("Summarize today", store.uiState.value.composerText)
        assertEquals(2, store.uiState.value.threads.size)
        assertTrue(store.uiState.value.activeThread!!.turns.isEmpty())
        assertEquals(listOf(true to null), replies)

        val wrongHost = VerifiedAgentOpen(
            uri = "alpha://notes/new",
            claimId = "c-2",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertFalse(AssistantAgentOpenHandler.apply(store, wrongHost))
        assertEquals(false to "RouteRefused", replies.last())
    }

    @Test
    fun agentOpenChatsOpensSavedThreadsDrawerAndConsumesNonceOnce() = runTest {
        val store = createStore()
        store.setAttachSheetOpen(true)
        assertEquals(0L, store.uiState.value.openThreadsRequestNonce)

        val replies = mutableListOf<Triple<Boolean, String?, String?>>()
        val openChats = VerifiedAgentOpen(
            uri = "alpha://assistant/chats",
            claimId = "c-chats-1",
            ticket = 1,
            nonce = "n-chats-1",
            payload = """{"view":"Assistant","chats":true}""",
            replySink = AgentOpenReplySink { _, switched, resultJson, err ->
                replies.add(Triple(switched, resultJson, err))
            },
        )
        assertTrue(AssistantAgentOpenHandler.apply(store, openChats))
        val nonce = store.uiState.value.openThreadsRequestNonce
        assertTrue(nonce > 0L)
        assertFalse(store.uiState.value.isAttachSheetOpen)
        assertEquals(Triple(true, """{"view":"assistant","chats":true}""", null), replies.last())

        // Consuming the nonce clears it once and ignores stale nonces
        store.consumeOpenThreadsRequest(nonce + 1)
        assertEquals(nonce, store.uiState.value.openThreadsRequestNonce)
        store.consumeOpenThreadsRequest(nonce)
        assertEquals(0L, store.uiState.value.openThreadsRequestNonce)
    }

    @Test
    fun reviewedReadAppendsOnceOnlyInTheOriginalVisibleChatAndPreservesTheNextDraft() = runTest {
        for (case in listOf("current", "voice-first", "answer-first", "leave", "switch-back", "fork", "owner", "disconnect")) {
            val first = session('a', 1)
            val result = CompletableDeferred<String?>()
            val owners = MutableStateFlow<ResidentSession?>(first)
            val transport = object : AlphaAgentTransport by ResilientAlphaAgentTransport(probe = CalendarBroker()) {
                override val ownerSession = owners
                override suspend fun sendAssistantPromptFor(
                    session: ResidentSession?, prompt: String, threadId: String?,
                    images: List<ai.alphacompute.nativeapp.common.ipc.ChatImageAttachment>,
                    attachments: List<String>, route: ConversationRoute,
                    calendarRequest: (String) -> ai.alphacompute.nativeapp.common.ipc.CalendarSubmission?,
                    admitDestination: (String?) -> Boolean,
                ): AssistantAgentReply {
                    val chat = "550e8400-e29b-41d4-a716-446655440000"
                    check(admitDestination(chat))
                    return AssistantAgentReply("Checking", conversationId = chat, reviewedRead = result)
                }
            }
            val db = InMemoryAssistantPersistence()
            val spoken = mutableListOf<String>()
            var finishSpeech: (() -> Unit)? = null
            val speaker = object : SpeechOutput {
                override fun speak(utteranceId: String, text: String, onDone: () -> Unit, onError: () -> Unit) {
                    spoken += text
                    finishSpeech = onDone
                }
                override fun stop() = true
                override fun release() = Unit
            }
            val voice = case == "voice-first" || case == "answer-first"
            val store = AssistantStore(transport, db, FakeVoiceBridge(), speechOutput = speaker)
            if (voice) store.openVoiceSheet { _, _ -> }
            val send = async { store.submitPrompt(explicitPrompt = "Read tomorrow", fromVoice = voice) }
            runCurrent()
            val original = requireNotNull(store.uiState.value.activeThread)
            assertEquals("Checking", original.turns.last().text)
            assertFalse(store.uiState.value.isSending)
            when (case) {
                "voice-first" -> requireNotNull(finishSpeech).invoke()
                "answer-first" -> assertEquals(VoiceUiPhase.SPEAKING, store.uiState.value.voicePhase)
                "current" -> store.updateComposer("Keep this text")
                "leave" -> store.retireReadReply()
                "switch-back" -> {
                    store.startNewThread()
                    store.selectThread(original.id)
                }
                "fork" -> store.forkConversationFromTurn(original.turns.last().id)
                "owner" -> owners.value = session('b', 2)
                "disconnect" -> store.replaceOwner(InMemoryAssistantPersistence(), null)
            }
            result.complete("Fixture answer")
            assertFalse(result.complete("Duplicate"))
            send.await()
            val replies = db.loadThreads().flatMap { it.turns }.filter { it.text == "Fixture answer" }
            assertEquals(case, if (case == "current" || voice) 1 else 0, replies.size)
            if (voice) {
                if (case == "answer-first") requireNotNull(finishSpeech).invoke()
                assertEquals(listOf("Checking"), spoken)
                assertTrue(store.uiState.value.voicePhase in setOf(VoiceUiPhase.STARTING, VoiceUiPhase.LISTENING))
                store.closeVoiceSheet()
            }
            if (case == "current") {
                assertEquals("Keep this text", store.uiState.value.composerText)
                assertEquals("Fixture answer", store.uiState.value.activeThread?.turns?.last()?.text)
            }
        }
    }

    @Test
    fun localThreadChangesAndOwnerReplacementRetireExactlyTheOriginatingCall() = runTest {
        val probe = CalendarBroker()
        val store = createStore(probe = probe)
        store.submitPrompt("First")
        val first = store.uiState.value.activeThreadId
        val call = probe.frames.last().callId
        store.selectThread(first)
        store.selectThread("missing")
        assertTrue(probe.retired.isEmpty())
        store.startNewThread()
        val second = store.uiState.value.activeThreadId
        assertTrue(second != first)
        assertEquals(listOf(call to true), probe.retired)
        store.submitPrompt("Second")
        val next = probe.frames.last().callId
        store.selectThread(first)
        store.selectThread(second)
        assertEquals(listOf(call to true, next to true), probe.retired)
        store.submitPrompt("Third")
        val last = probe.frames.last().callId
        store.replaceOwner(InMemoryAssistantPersistence())
        assertEquals(listOf(call to true, next to true, last to true), probe.retired)
        assertTrue(store.uiState.value.threads.isEmpty())
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test
    fun calendarOwnerVoiceRequiresTheVerifiedFinalOrManualInputFromThisVisit() {
        val visit = Any()
        val voice = FakeVoiceBridge()
        val store = createStore(voiceBridge = voice)
        var spoken: String? = null
        store.openVoiceSheet { _, words -> spoken = words }
        requireNotNull(voice.partialCallback)("Move")
        assertFalse(store.uiState.value.directInput(visit, "Move", true))
        requireNotNull(voice.finalCallback)("Move lunch")
        val final = store.uiState.value
        assertEquals("Move lunch", spoken)
        assertTrue(final.directInput(visit, spoken, true))
        assertFalse(final.directInput(null, spoken, true))
        assertFalse(final.directInput(visit, "Other words", true))
        assertFalse(final.directInput(visit, spoken, false))

        val manual = createStore(voiceBridge = FakeVoiceBridge().apply { recognitionAvailable = false })
        manual.openVoiceSheet()
        val id = manual.uiState.value.voiceVisit
        assertTrue(manual.updateVoiceTranscript(id, "Meeting", ownerVisit = visit))
        assertTrue(manual.uiState.value.directInput(visit, "Meeting", true))
        assertFalse(manual.uiState.value.directInput(Any(), "Meeting", true))
        assertTrue(manual.updateVoiceTranscript(id, "Filled", manual.uiState.value))
        assertFalse(manual.uiState.value.directInput(visit, "Filled", true))
    }

    @Test
    fun replacingOwnerRetiresPendingVoiceAndLateRepliesWithoutMovingPrivateHistory() = runTest {
        val gate = CompletableDeferred<Unit>()
        val transport = object : AlphaAgentTransport by ResilientAlphaAgentTransport(probe = CalendarBroker()) {
            override suspend fun sendAssistantPromptFor(
                session: ai.alphacompute.nativeapp.common.ipc.ResidentSession?,
                prompt: String,
                threadId: String?,
                images: List<ai.alphacompute.nativeapp.common.ipc.ChatImageAttachment>,
                attachments: List<String>,
                route: ConversationRoute,
                calendarRequest: (String) -> ai.alphacompute.nativeapp.common.ipc.CalendarSubmission?,
                admitDestination: (String?) -> Boolean,
            ): AssistantAgentReply {
                gate.await()
                return AssistantAgentReply("private reply")
            }
        }
        val first = InMemoryAssistantPersistence()
        val second = InMemoryAssistantPersistence()
        val voice = FakeVoiceBridge()
        val store = AssistantStore(transport, voiceBridge = voice)
        store.replaceOwner(first)
        store.updateComposer("shared draft")
        store.openVoiceSheet { _, _ -> error("retired speech triggered a send") }
        val lateFinal = voice.finalCallback
        val sending = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitPrompt(explicitPrompt = "private prompt", fromVoice = true)
        }
        assertEquals(AssistantVoiceHandoff("", true), store.handOffVoice { error("stale handoff") })
        store.replaceOwner(second)
        store.updateComposer("second draft")
        lateFinal?.invoke("stale voice")
        gate.complete(Unit)
        sending.await()
        assertEquals("second draft", store.uiState.value.composerText)
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertTrue(store.uiState.value.threads.isEmpty())
        assertTrue(second.loadThreads().isEmpty())
        store.replaceOwner(first)
        assertEquals("", store.uiState.value.composerText)
        assertEquals("private prompt", store.uiState.value.activeThread!!.turns.single().text)
    }

    @Test
    fun submitPromptResetsSendingOnTransportFailureAndRetryReusesUserTurn() = runTest {
        var shouldFail = true
        val flakyTransport = object : AlphaAgentTransport {
            override val connectionState: StateFlow<AgentConnectionState> =
                MutableStateFlow(AgentConnectionState(modelLabel = ""))
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun refreshRuntimeStatus() = Unit
            override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
                if (shouldFail) {
                    throw AssistantSendFailure(AssistantSendProblem.BUSY)
                }
                return AssistantAgentReply(text = "Logs look clean.")
            }
            override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
            override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
                return NoteAgentAnalysis(summary = "ok", actionItems = emptyList())
            }
        }
        val persistence = InMemoryAssistantPersistence()
        val store = AssistantStore(flakyTransport, persistence)
        assertEquals(AlphaBinderContract.DEFAULT_LOCAL_MODEL, store.currentModelLabel())

        store.submitPrompt(explicitPrompt = "Summarize logs")
        assertFalse(store.uiState.value.isSending)
        assertEquals(AssistantSendProblem.BUSY.explanation, store.uiState.value.lastError)
        assertEquals("Summarize logs", store.uiState.value.retryablePrompt)
        assertEquals(1, store.uiState.value.activeThread!!.turns.size)
        assertEquals(TurnAuthor.USER, store.uiState.value.activeThread!!.turns.single().author)

        store.retryLastPrompt()
        assertEquals("Summarize logs", store.uiState.value.composerText)
        assertFalse(store.uiState.value.isSending)
        shouldFail = false
        store.submitPrompt()
        assertFalse(store.uiState.value.isSending)
        assertNull(store.uiState.value.lastError)
        assertNull(store.uiState.value.retryablePrompt)
        val turns = store.uiState.value.activeThread!!.turns
        assertEquals(2, turns.size)
        assertEquals(TurnAuthor.USER, turns[0].author)
        assertEquals("Summarize logs", turns[0].text)
        assertEquals(TurnAuthor.ASSISTANT, turns[1].author)
        assertEquals("Logs look clean.", turns[1].text)
        assertEquals(2, persistence.loadThreads().single().turns.size)

        shouldFail = true
        store.submitPrompt(explicitPrompt = "Follow up")
        assertEquals(AssistantSendProblem.BUSY.explanation, store.uiState.value.lastError)
        assertNull(store.startNewThread(store.uiState.value))
        assertEquals("Follow up", store.uiState.value.retryablePrompt)
        store.startNewThread()
        assertNull(store.uiState.value.lastError)
        assertNull(store.uiState.value.retryablePrompt)
    }

    @Test
    fun stopBeforeTheChatLookupReturnsNeverPostsOrPinsItsResult() = runTest {
        for ((status, body) in listOf(200 to """{"conversations":[{"id":"late"}]}""", 200 to """{"conversations":[]}""", 405 to "")) {
            val gate = CompletableDeferred<Unit>()
            val methods = mutableListOf<String>()
            val probe = object : BinderBrokerProbe by CalendarBroker() {
                override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                    methods += frame.method
                    gate.await()
                    return BrokerResponseFrame(frame.callId, status, body)
                }
            }
            val store = createStore(probe = probe)
            val send = async(start = CoroutineStart.UNDISPATCHED) { store.submitPrompt("Hold") }
            store.cancelSending()
            gate.complete(Unit)
            send.await()
            assertEquals(listOf("GET"), methods)
            assertNull(store.uiState.value.activeThread?.conversationId)
            assertFalse(store.uiState.value.isSending)
        }
    }

    @Test
    fun stoppedOrFailedVoiceRequestsReleaseTheDisplayAndIgnoreLateReplies() = runTest {
        val late = CompletableDeferred<Unit>()
        val next = CompletableDeferred<Unit>()
        var sends = 0
        val probe = object : BinderBrokerProbe by CalendarBroker() {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS) {
                    return BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"conv-shared","roomId":"room-shared"}]}""")
                }
                if (++sends == 1) {
                    late.await()
                    return BrokerResponseFrame(frame.callId, 200, """{"reply":"Stopped reply"}""")
                }
                next.await()
                return BrokerResponseFrame(frame.callId, 400, """{"error":"Unavailable"}""")
            }
        }
        val store = createStore(voiceBridge = FakeVoiceBridge(), probe = probe)
        store.openVoiceSheet { _, _ -> }
        val stopped = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitPrompt(explicitPrompt = "First turn", fromVoice = true)
        }
        assertTrue(store.uiState.value.voiceHoldsScreen)
        assertEquals(ConversationRoute.Existing("conv-shared"), store.uiState.value.conversationRoute)
        val previousSend = requireNotNull(store.pendingSend)
        store.cancelSending()
        assertNull(store.pendingSend)
        assertTrue(requireNotNull(store.uiState.value.lastError).contains("Check this chat later"))
        assertNull(store.uiState.value.retryablePrompt)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertTrue(store.uiState.value.isVoiceMicMuted)
        store.toggleVoiceMicMuted()
        val active = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitPrompt(explicitPrompt = "Second turn", fromVoice = true)
        }
        assertTrue(previousSend !== requireNotNull(store.pendingSend))
        late.complete(Unit)
        stopped.await()
        assertTrue(store.uiState.value.isSending)
        assertTrue(store.uiState.value.voiceHoldsScreen)
        assertFalse(store.uiState.value.activeThread!!.turns.any { it.text == "Stopped reply" })
        next.complete(Unit)
        active.await()
        assertEquals("Second turn", store.uiState.value.retryablePrompt)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertTrue(store.uiState.value.isVoiceMicMuted)
        store.toggleVoiceMicMuted()
        assertTrue(store.uiState.value.voiceHoldsScreen)
        store.closeVoiceSheet()
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test
    fun voiceControlsExpireOnPaneLossAndReopeningVoiceInTheSameEditor() {
        val screen = AssistantScreenVisit {}
        val voice = FakeVoiceBridge()
        val store = createStore(voiceBridge = voice)
        screen.resume()
        screen.foreground(true)
        val visit = requireNotNull(screen.token)
        val idle = store.uiState.value
        store.openVoiceSheet()
        val first = store.uiState.value
        voice.partialCallback?.invoke("live")
        assertTrue(screen.currentVoice(visit, first, store.uiState.value))
        assertFalse(screen.currentVoice(visit, idle, store.uiState.value))
        store.closeVoiceSheet()
        assertFalse(screen.currentVoice(visit, first, store.uiState.value))
        assertFalse(screen.currentVoice(visit, idle, store.uiState.value))
        store.openVoiceSheet()
        val second = store.uiState.value
        assertTrue(store.currentEditor(first))
        assertFalse(screen.currentVoice(visit, first, second))
        screen.foreground(false)
        assertFalse(screen.currentVoice(visit, second, second))
        screen.foreground(true)
        assertFalse(screen.currentVoice(visit, second, second))
        assertTrue(screen.currentVoice(screen.token, second, second))
        store.closeVoiceSheet()
    }

    @Test
    fun revokedMicrophonePermissionRejectsALateFinalBeforeItCanSubmit() {
        val voice = FakeVoiceBridge()
        val store = createStore(voiceBridge = voice)
        store.openVoiceSheet { _, _ -> error("Revoked microphone sent words") }
        voice.recognitionAvailable = false
        requireNotNull(voice.finalCallback)("unavailable")
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertEquals("", store.uiState.value.composerText)
    }

    @Test
    fun assistantActivityHandsOffActiveVoiceOnlyWhenBackgroundedAcrossApps() {
        assertTrue(AssistantActivity.shouldHandoffVoiceOnStop(true, false, false))
        assertFalse(AssistantActivity.shouldHandoffVoiceOnStop(false, false, false))
        assertFalse(AssistantActivity.shouldHandoffVoiceOnStop(true, true, false))
        assertFalse(AssistantActivity.shouldHandoffVoiceOnStop(true, false, true))
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test
    fun onlyUnclaimedSpeechReturnsAsAnUnsentDraftInTheSameEmptyEditor() {
        for (result in listOf(" final words ", "", null)) {
            val broker = CalendarBroker()
            val owner = requireNotNull(ResidentSession.read(
                """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":1,"assistantDraftVisit":"${"b".repeat(64)}"}""",
            ))
            val probe = object : BinderBrokerProbe by broker {
                override val ownerSession = MutableStateFlow<ResidentSession?>(owner)
            }
            val voice = FakeVoiceBridge()
            val chat = AssistantThread("saved", "Private", "Now", emptyList(), "resident", updatedEpochSec = 1L)
            val storage = InMemoryAssistantPersistence().apply { if (result != null) saveThreadHeader(chat, 1) }
            val store = createStore(persistence = storage, voiceBridge = voice, probe = probe)
            store.openVoiceSheet { _, _ -> error("A handoff must not submit locally") }
            voice.partialCallback?.invoke("early words")
            assertEquals("early words", store.leaveVoiceScreen(true) {}?.heard)
            val stops = voice.endCalls
            store.keepHandedOffReply()
            assertNull(store.leaveVoiceScreen(false) { error("Duplicate handoff") })
            assertEquals(stops, voice.endCalls)
            voice.finalCallback?.invoke("stale recognizer")
            assertEquals("", store.uiState.value.composerText)
            val decline = requireNotNull(voice.unclaimed)
            decline(result)
            val restored = store.uiState.value
            assertEquals(if (result.isNullOrBlank()) "early words" else "final words", restored.composerText)
            assertFalse(restored.isVoiceSheetOpen)
            assertFalse(restored.voiceHoldsScreen)
            assertFalse(restored.isSending)
            if (result == null) {
                assertTrue(restored.conversationRoute is ConversationRoute.New)
                assertTrue(restored.threads.isEmpty())
            } else {
                assertEquals(ConversationRoute.Existing("resident"), restored.conversationRoute)
                assertEquals(listOf(chat), restored.threads)
            }
            assertNull(store.rotationDraft())
            decline("duplicate")
            assertTrue(restored === store.uiState.value)
            probe.ownerSession.value = null
            store.replaceOwner(InMemoryAssistantPersistence())
            probe.ownerSession.value = owner
            store.replaceOwner(storage)
            assertEquals("", store.uiState.value.composerText)
            assertTrue(broker.frames.isEmpty())
        }
    }

    @Test
    fun anUnclaimedTranscriptCannotFollowAChangedVisitOrOverwriteAnEditor() {
        for (reason in listOf(
            "locked", "permission", "owner", "rebind", "disconnect", "released", "stop",
            "restart", "thread", "edited", "existing", "attachment", "empty",
        )) {
            val probe = object : BinderBrokerProbe by CalendarBroker() {
                override val ownerSession = MutableStateFlow<ResidentSession?>(session('a', 1))
            }
            var unlocked = true
            val voice = FakeVoiceBridge()
            val store = AssistantStore(
                ResilientAlphaAgentTransport(probe = probe), voiceBridge = voice, voiceAllowed = { unlocked },
            )
            if (reason == "existing") store.updateComposer("Already here")
            store.openVoiceSheet { _, _ -> error("A late callback must not send") }
            if (reason != "empty") voice.partialCallback?.invoke("Orchid")
            requireNotNull(store.handOffVoice {})
            val decline = requireNotNull(voice.unclaimed)
            when (reason) {
                "locked" -> unlocked = false
                "permission" -> voice.recognitionAvailable = false
                "owner" -> probe.ownerSession.value = session('b', 2)
                "rebind" -> probe.ownerSession.value = session('a', 1)
                "disconnect" -> probe.ownerSession.value = null
                "released" -> store.release()
                "stop" -> store.closeVoiceSheet()
                "restart" -> store.openVoiceSheet()
                "thread" -> store.startNewThread()
                "edited" -> {
                    store.updateComposer("New text")
                    store.updateComposer("")
                }
                "attachment" -> requireNotNull(store.beginAttachmentRead())
            }
            val before = store.uiState.value
            decline(null)
            unlocked = true
            decline("late words")
            assertTrue(reason, before === store.uiState.value)
        }
    }

    @Test
    fun handingOffVoiceMidTurnSpeaksTheReplyHereBeforeAskAlphaListensInTheSameConversation() = runTest {
        var reply = CompletableDeferred<Unit>()
        val liveProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected(null)
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS) {
                    return BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"conv-shared","roomId":"room-shared"}]}""")
                }
                reply.await()
                return BrokerResponseFrame(frame.callId, 200, """{"reply":"Signal is open."}""")
            }
        }
        val spoken = mutableListOf<String>()
        val speech = object : SpeechOutput {
            override fun speak(utteranceId: String, text: String, onDone: () -> Unit, onError: () -> Unit) {
                spoken += text
                onDone()
            }
            override fun stop() = true
            override fun release() = Unit
        }
        val voice = FakeVoiceBridge()
        val transport = ResilientAlphaAgentTransport(probe = liveProbe).apply { connect() }
        val store = AssistantStore(transport, InMemoryAssistantPersistence(), voice, speechOutput = speech)

        store.openVoiceSheet { _, _ -> }
        val sending = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitPrompt(explicitPrompt = "Open Signal", fromVoice = true)
        }
        var handedOver = 0
        assertTrue(store.uiState.value.voiceHoldsScreen)
        assertEquals(AssistantVoiceHandoff("", true), store.handOffVoice { handedOver += 1 })
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertEquals("conv-shared", transport.conversationId)
        assertEquals(0, handedOver)
        reply.complete(Unit)
        sending.await()
        assertEquals(listOf("Signal is open."), spoken)
        assertEquals(1, handedOver)

        store.openVoiceSheet { _, _ -> }
        voice.partialCallback?.invoke("Remind me to call")
        assertTrue(store.uiState.value.voiceHoldsScreen)
        assertEquals(AssistantVoiceHandoff("Remind me to call", false), store.handOffVoice { handedOver += 1 })
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertEquals(1, handedOver)
        assertNull(store.handOffVoice { handedOver += 1 })

        store.openVoiceSheet { _, _ -> }
        voice.partialCallback?.invoke("Muted speech")
        store.toggleVoiceMicMuted()
        assertTrue(store.uiState.value.voiceHoldsScreen)
        assertNull(store.handOffVoice { handedOver += 1 })
        store.closeVoiceSheet()
        assertFalse(store.uiState.value.voiceHoldsScreen)
        val manual = AssistantStore(transport, InMemoryAssistantPersistence())
        manual.openVoiceSheet()
        manual.updateVoiceTranscript(manual.uiState.value.voiceVisit, "Private typed draft")
        assertFalse(manual.uiState.value.voiceHoldsScreen)
        assertNull(manual.handOffVoice { handedOver += 1 })
        assertEquals(1, handedOver)

        reply = CompletableDeferred()
        store.openVoiceSheet { _, _ -> }
        val background = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitPrompt(explicitPrompt = "Read my reply", fromVoice = true)
        }
        assertEquals(AssistantVoiceHandoff("", true), store.handOffVoice { handedOver += 1 })
        store.retireVoice()
        store.keepHandedOffReply()
        reply.complete(Unit)
        background.await()
        assertEquals(1, handedOver)
        assertEquals(listOf("Signal is open."), spoken)
        assertFalse(store.uiState.value.isVoiceSheetOpen)
    }

    @Test
    fun onboardingGateTriggersOnlyOnCleanUnconfiguredLaunch() {
        assertTrue(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.MAIN",
                hasDirectPayload = false,
                hasExistingThreads = false,
            ),
        )
        assertTrue(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "ai.alphacompute.native.assistant.OPEN",
                hasDirectPayload = false,
                hasExistingThreads = false,
            ),
        )
        assertFalse(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.SEND",
                hasDirectPayload = false,
                hasExistingThreads = false,
            ),
        )
        assertFalse(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.MAIN",
                hasDirectPayload = true,
                hasExistingThreads = false,
            ),
        )
        assertFalse(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.MAIN",
                hasDirectPayload = false,
                hasExistingThreads = true,
            ),
        )
        assertTrue(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 0, configured = 0))
        assertFalse(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 1, configured = 0))
        assertFalse(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 0, configured = 1))
        assertFalse(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 1, configured = 1))
    }
}
