package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantDatabaseTest {
    private fun session(owner: Char, epoch: Int): ResidentSession {
        val scope = owner.toString().repeat(64)
        return requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"$scope","epoch":$epoch}"""))
    }

    private class CalendarProbe(session: ResidentSession) : BinderBrokerProbe {
        override val ownerSession = MutableStateFlow<ResidentSession?>(session)
        override val isConnected = true
        val sent = mutableListOf<BrokerRequestFrame>()
        var terminal: ((BrokerRequestFrame) -> BrokerResponseFrame)? = null

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("{}")
            return true
        }
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS) {
                if (frame.method == "POST") return BrokerResponseFrame(frame.callId, 200, """{"conversation":{"id":"fork"}}""")
                return BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"chat"}]}""")
            }
            sent += frame
            val index = sent.size
            return terminal?.invoke(frame) ?: BrokerResponseFrame(
                frame.callId, 200, """{"text":"Answer $index","messageId":"answer-$index","userMessageId":"user-$index"}""",
            )
        }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun committedCompletionSurvivesReopenBeneathItsTurnWithoutOverwritingANewerTurnOrDraft() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val owner = session('c', 9)
        val api = CalendarProbe(owner)
        val transport = ResilientAlphaAgentTransport(api).apply { connect() }
        val original = AlphaAssistantDatabase(context, owner).use { helper ->
            val saved = SqliteAssistantPersistence(helper)
            val store = AssistantStore(transport, saved)
            store.submitPrompt("Change tomorrow's meeting")
            val submitted = api.sent.single()
            assertEquals("1", JSONObject(submitted.headersJson).getString("X-Alpha-Calendar-Completion"))
            val request = JSONObject(requireNotNull(submitted.bodyJson)).getString("clientMessageId")
            val turns = saved.loadThreads().single().turns
            val origin = requireNotNull(turns[1].calendarOrigin)
            assertEquals(request, turns[0].clientMessageId)
            assertEquals(request, origin.requestId)
            assertEquals("chat", origin.conversationId)
            assertEquals("user-1", origin.inReplyTo)
            store.submitPrompt("A different question")
            origin
        }
        val completion = CalendarCompletion(original, "result", "Two matching events.")
        repeat(2) {
            AlphaAssistantDatabase(context, owner).use { helper ->
                val saved = SqliteAssistantPersistence(helper)
                val store = AssistantStore(transport, saved)
                val initial = requireNotNull(store.uiState.value.activeThread)
                if (it == 0) {
                    var checks = 0
                    val revoked = AssistantTurn("calendar-revoked", TurnAuthor.ASSISTANT, "stale", "Now", serverMessageId = "revoked")
                    assertFalse(saved.commitCalendar(owner, initial, 1, revoked) { ++checks == 1 })
                    assertEquals(2, checks)
                    assertEquals(initial, saved.loadThreads().single())
                }
                store.updateComposer("unsent")
                val checked = mutableListOf<String>()
                store.receiveCalendar(owner, { true }) { origin, _, persist ->
                    checked += origin.inReplyTo
                    if (origin == original) {
                        assertFalse(persist(completion.copy(messageId = "answer-1")))
                        assertTrue(persist(completion))
                        assertFalse(persist(completion.copy(text = "conflicting text")))
                        assertFalse(persist(completion.copy(messageId = "second")))
                    }
                }
                assertEquals(listOf("user-2", "user-1"), checked)
                val state = store.uiState.value
                assertEquals("unsent", state.composerText)
                assertEquals(state.activeThreadId, saved.selectedThreadId)
                val turns = saved.loadThreads().single().turns
                assertEquals(state.visibleTurns, turns)
                assertEquals(
                    listOf("Change tomorrow's meeting", "Answer 1", completion.text, "A different question", "Answer 2"),
                    turns.map { it.text },
                )
                assertTrue(turns[2].receipts.isEmpty())
                val literal = turns[2].copy(text = "[CHOICE:reply]one|two[/CHOICE]")
                for (turn in listOf(literal, literal.forked())) {
                    assertEquals(literal.text, turn.replyContent().plainText)
                    assertTrue(turn.replyContent().choices.isEmpty())
                    assertTrue(turn.replyContent().cards.isEmpty())
                }
            }
        }
        for (next in listOf(session('c', 10), session('d', 9))) {
            api.ownerSession.value = next
            AlphaAssistantDatabase(context, next).use { helper ->
                val store = AssistantStore(transport, SqliteAssistantPersistence(helper))
                if (next.ownerScope != owner.ownerScope) assertTrue(store.uiState.value.threads.isEmpty())
                store.receiveCalendar(next, { true }) { _, _, _ -> error("Stale owner or epoch") }
            }
        }
    }

    // spec/app/assistant/chats.md, "A hit opens its conversation around its message, and another conversation only while the turn and the composer are free"
    @Test
    fun aPendingNotificationWinsOverALateCalendarStatusAndTheOriginalCanStillReceiveIt() = runBlocking {
        val owner = session('7', 13)
        val api = CalendarProbe(owner)
        val transport = ResilientAlphaAgentTransport(api).apply { connect() }
        val target = "abfe0040-9c5b-4cef-b199-920dbe3238a1"
        val tap = VerifiedAgentOpen("alpha://assistant/thread/$target", null, 0, null, null)
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val broker = object : BinderBrokerProbe by api {
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val body = if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS) {
                    """{"conversations":[{"id":"$target"}]}"""
                } else {
                    reading.complete(Unit)
                    release.await()
                    """{"messages":[{"id":"latest","role":"assistant","text":"Notice"}]}"""
                }
                return BrokerResponseFrame(frame.callId, 200, body)
            }
        }
        AlphaAssistantDatabase(RuntimeEnvironment.getApplication(), owner).use { helper ->
            val saved = SqliteAssistantPersistence(helper)
            val store = AssistantStore(transport, saved)
            store.submitPrompt("Change the meeting")
            val original = store.uiState.value.activeThreadId
            var held = false
            store.receiveCalendar(owner, { true }) { origin, current, persist ->
                val opening = async { AssistantAgentOpenHandler.open(store, tap, broker, owner) { true } }
                try {
                    withTimeout(5_000) { reading.await() }
                    held = true
                    assertFalse(current())
                    assertFalse(persist(CalendarCompletion(origin, "result", "Two events match.")))
                    store.receiveCalendar(owner, { true }) { _, _, _ -> error("Read in progress") }
                } finally {
                    release.complete(Unit)
                }
                assertTrue(opening.await())
            }
            assertTrue(held)
            assertNull(store.noticeRead.value)
            assertEquals("Notice", store.uiState.value.visibleTurns.single().text)
            assertEquals(2, saved.loadThreads().single { it.id == original }.turns.size)
            store.selectThread(original)
            store.receiveCalendar(owner, { true }) { origin, _, persist ->
                assertTrue(persist(CalendarCompletion(origin, "result", "Two events match.")))
            }
            assertEquals("Two events match.", store.uiState.value.visibleTurns.last().text)
        }
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun onlyAPersistedOwnerRequestFromThisVisitOptsIntoDirectCalendarHandoff() = runBlocking {
        val owner = session('8', 14)
        val api = CalendarProbe(owner)
        var askFirst = false
        val transport = ResilientAlphaAgentTransport(api, askBeforeActingProvider = { askFirst }).apply { connect() }
        val visit = Any()
        AlphaAssistantDatabase(RuntimeEnvironment.getApplication(), owner).use { helper ->
            val store = AssistantStore(transport, SqliteAssistantPersistence(helper))
            suspend fun send(direct: Boolean, source: Any? = visit, explicit: String? = null) {
                val count = api.sent.size
                store.submitPrompt(explicit) { source }
                assertEquals(count + 1, api.sent.size)
                val headers = JSONObject(api.sent.last().headersJson)
                assertFalse(headers.has("X-Alpha-Reply-Choice"))
                assertEquals("1", headers.getString("X-Alpha-Calendar-Completion"))
                assertEquals(if (direct) "1" else null, headers.opt("X-Alpha-Calendar-Owner"))
            }
            store.editComposer("Move", visit)
            store.editComposer("Move lunch", visit)
            send(true)
            store.applySharedDraft("Shared text")
            store.editComposer("Shared text edited", visit)
            send(false)
            store.updateComposer("From a screen action")
            send(false)
            send(false, explicit = "Selected suggestion")
            store.editComposer("After Home", visit)
            send(false, source = Any())
            store.editComposer("Ask first", visit)
            askFirst = true
            send(false)
            askFirst = false
            store.startReplyToTurn(store.uiState.value.visibleTurns.first().id)
            store.editComposer("With a quote", visit)
            send(false)
            store.attachScreenshots(listOf(AssistantScreenshotAttachment("shot", "shot.png", "image/png", "eA==", "", 1, 1, 1)))
            store.editComposer("With an image", visit)
            send(false)
            assertTrue(JSONObject(requireNotNull(api.sent.last().bodyJson)).has("images"))
            assertTrue(store.forkConversationFromTurn(store.uiState.value.visibleTurns.first().id) != null)
            store.editComposer("With earlier turns", visit)
            send(false)
            assertTrue(JSONObject(requireNotNull(api.sent.last().bodyJson)).getString("text").startsWith("Earlier in this chat:"))
            api.terminal = { frame ->
                val text = "Pick one\n[CHOICE:maps-share id=c7]\nSend now=Share\nSkip=No\n[/CHOICE]"
                BrokerResponseFrame(frame.callId, 200, JSONObject().put("text", text).toString())
            }
            store.editComposer("A fresh question", visit)
            send(true)
            api.terminal = null
            val shown = store.uiState.value
            store.answerQuestion(shown, shown.visibleTurns.last(), "maps-share/c7", 1)
            val answer = api.sent.last()
            val headers = JSONObject(answer.headersJson)
            assertEquals("1", headers.getString("X-Alpha-Reply-Choice"))
            assertFalse(headers.has("X-Alpha-Calendar-Completion"))
            assertFalse(headers.has("X-Alpha-Calendar-Owner"))
            val body = JSONObject(requireNotNull(answer.bodyJson))
            assertEquals("Skip", body.getString("text"))
            assertTrue(body.getJSONObject("metadata").getBoolean("askBeforeActing"))
            assertFalse(body.has("images"))
            store.editComposer("Skip", visit)
            send(true)
            assertFalse(JSONObject(requireNotNull(api.sent.last().bodyJson)).getJSONObject("metadata").optBoolean("askBeforeActing"))
        }
        val temporary = AssistantStore(transport)
        temporary.editComposer("No durable store", visit)
        temporary.submitPrompt { visit }
        val headers = JSONObject(api.sent.last().headersJson)
        assertFalse(headers.has("X-Alpha-Calendar-Completion"))
        assertFalse(headers.has("X-Alpha-Calendar-Owner"))
    }

    @Test
    fun completionWindowIsBoundedAndAnInterruptedVisitNeverCommitsIntoVoiceOrAnotherChat() = runBlocking {
        val owner = session('e', 11)
        val api = CalendarProbe(owner)
        val transport = ResilientAlphaAgentTransport(api).apply { connect() }
        AlphaAssistantDatabase(RuntimeEnvironment.getApplication(), owner).use { helper ->
            val saved = SqliteAssistantPersistence(helper)
            val store = AssistantStore(transport, saved)
            repeat(14) { store.submitPrompt("Question $it") }
            val start = store.uiState.value.activeThreadId
            val offered = mutableListOf<String>()
            store.receiveCalendar(owner, { true }) { origin, _, _ -> offered += origin.inReplyTo }
            assertEquals((14 downTo 3).map { "user-$it" }, offered)
            for (case in listOf("voice", "thread", "owner")) {
                var count = 0
                store.receiveCalendar(owner, { true }) { origin, current, persist ->
                    count++
                    when (case) {
                        "voice" -> store.openVoiceSheet()
                        "thread" -> store.startNewThread()
                        "owner" -> api.ownerSession.value = session('e', 11)
                    }
                    assertFalse(current())
                    assertFalse(persist(CalendarCompletion(origin, "late", "Old answer")))
                }
                assertEquals(1, count)
                if (case == "voice") store.closeVoiceSheet()
                if (case == "thread") {
                    assertTrue(saved.selectedThreadId != start)
                    store.selectThread(start)
                }
            }
            assertEquals(28, saved.loadThreads().single { it.id == start }.turns.size)
        }
    }

    @Test
    fun missingOrContradictoryMetadataStillShowsTheAnswerAndAForkNeverClaimsTheSourceTurn() = runBlocking {
        val owner = session('f', 3)
        val api = CalendarProbe(owner)
        val transport = ResilientAlphaAgentTransport(api).apply { connect() }
        AlphaAssistantDatabase(RuntimeEnvironment.getApplication(), owner).use { helper ->
            val saved = SqliteAssistantPersistence(helper)
            val store = AssistantStore(transport, saved)
            for (field in listOf("clientMessageId", "conversationId", "userMessageId", "absent")) {
                api.terminal = {
                    val body = JSONObject().put("text", "Normal reply")
                    if (field != "absent") body.put("messageId", "answer").put("userMessageId", "user")
                        .put(field, if (field == "userMessageId") "answer" else "wrong")
                    BrokerResponseFrame(it.callId, 200, body.toString())
                }
                store.submitPrompt("Question")
                val answer = saved.loadThreads().single().turns.last()
                assertEquals("Normal reply", answer.text)
                assertNull(answer.calendarOrigin)
            }
            api.terminal = { BrokerResponseFrame(it.callId, 429, "{}") }
            store.submitPrompt("Try")
            val before = saved.loadThreads().single().turns.last().clientMessageId
            store.retryLastPrompt()
            api.terminal = null
            store.submitPrompt()
            val restored = saved.loadThreads().single().turns
            assertEquals(10, restored.size)
            assertTrue(requireNotNull(restored.last().calendarOrigin).requestId != before)
            assertTrue(store.forkConversationFromTurn(restored.last().id) != null)
            assertTrue(store.uiState.value.visibleTurns.all { it.calendarOrigin == null && it.clientMessageId == null })
            store.receiveCalendar(owner, { true }) { _, _, _ -> error("Fork offered an original turn") }
        }
    }

    @Test
    fun ownerScopedVersionTwoHistorySurvivesUpgradeWithoutJoiningTheLatestChat() {
        val context = RuntimeEnvironment.getApplication()
        val a = session('a', 1)
        val dbName = AssistantDbSchema.DB_NAME + "-" + a.ownerScope
        context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                """CREATE TABLE threads (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL,
                    updated_label TEXT NOT NULL, updated_epoch_sec INTEGER NOT NULL)""",
            )
            db.execSQL("INSERT INTO threads VALUES ('one','private','Today',1)")
            db.execSQL(
                """CREATE TABLE turns (id TEXT PRIMARY KEY NOT NULL, thread_id TEXT NOT NULL, author TEXT NOT NULL,
                   body_text TEXT NOT NULL, timestamp_label TEXT NOT NULL, receipts_json TEXT NOT NULL,
                   seq INTEGER NOT NULL, quoted_text TEXT)""",
            )
            db.version = 2
        }
        AlphaAssistantDatabase(context, a).use { helper ->
            val db = SqliteAssistantPersistence(helper)
            val old = db.loadThreads().single()
            assertNull(old.conversationId)
            assertEquals("private", old.title)
            db.saveThreadHeader(old.copy(conversationId = "chat-1", originalThreadId = "original"), 2L)
            db.selectedThreadId = old.id
            db.appendTurn(old.id, AssistantTurn("prompt", TurnAuthor.USER, "private draft", "Today"), 0)
        }
        AlphaAssistantDatabase(context, session('b', 2)).use { helper ->
            assertTrue(SqliteAssistantPersistence(helper).loadThreads().isEmpty())
        }
        AlphaAssistantDatabase(context, session('a', 3)).use { helper ->
            val db = SqliteAssistantPersistence(helper)
            val restored = db.loadThreads().single()
            assertEquals("one", db.selectedThreadId)
            assertEquals("original", restored.originalThreadId)
            assertEquals("chat-1", restored.conversationId)
            assertEquals("private draft", restored.turns.single().text)
        }
    }
}
