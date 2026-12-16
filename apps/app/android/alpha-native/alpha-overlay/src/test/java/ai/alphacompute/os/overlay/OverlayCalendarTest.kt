package ai.alphacompute.os.overlay

import ai.alphacompute.nativeapp.common.ipc.CalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol.BrokerChatOutcome
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.OverlayVoiceUiPhase
import ai.alphacompute.os.overlay.model.OwnerComposerVisit
import ai.alphacompute.os.overlay.model.pullVisibleCalendar
import ai.alphacompute.os.overlay.storage.InMemoryOverlayStore
import ai.alphacompute.os.overlay.storage.OverlayKeyValueStore
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
class OverlayCalendarTest {
    private fun session(owner: String = "a", epoch: Int = 7) = requireNotNull(ResidentSession.read(
        JSONObject().put("state", "running").put("ownerScope", owner.repeat(64)).put("epoch", epoch).toString(),
    ))

    private val owner = session()
    private val room = "calendar-chat"
    private fun newPost() = AlphaOverlayBrokerProtocol.ChatPost(owner, room, UUID.randomUUID().toString())

    private fun settle(before: AssistSheetState): AssistSheetState {
        val turn = AssistSheetReducer.beginSubmission(before, "Find my event") as AssistSheetReducer.Submission.Broker
        val terminal = JSONObject().put("fullText", "Checking").put("userMessageId", "user-${turn.turnId}")
            .put("messageId", "assistant-${turn.turnId}")
        val outcome = AlphaOverlayBrokerProtocol.decodeChatOutcome(terminal.toString(), 200, 1, newPost()) as BrokerChatOutcome.Success
        return AssistSheetReducer.completeSubmission(turn.state, turn.turnId, outcome.reply)
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test
    fun directInputDoesNotFollowASeedQuoteOrReplacedVisit() {
        val visit = OwnerComposerVisit()
        val empty = AssistSheetState()
        val first = visit.edit(empty, "Move", owner)
        val typed = visit.edit(first, "Move the meeting", owner)
        assertTrue(visit.ownsPlainInput(typed))
        assertFalse(visit.ownsPlainInput(typed.copy(replyQuoteText = "Another request")))
        assertFalse(visit.ownsPlainInput(typed.copy(sharedAttachments = listOf("shared"))))
        visit.leaveForeground(true)
        assertFalse(visit.ownsPlainInput(typed))
        assertFalse(visit.ownsPlainInput(visit.edit(typed, "Move it later", owner)))
        assertFalse(visit.ownsPlainInput(visit.edit(empty, "Offline")))
        val seeded = empty.copy(composerText = "Shared draft")
        assertFalse(visit.ownsPlainInput(visit.edit(seeded, "Shared draft!", owner)))

        fun marked(ask: Boolean, delivery: Boolean, refs: List<String> = emptyList()): Boolean {
            val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
                "call", room, "Move the meeting", sharedAttachments = refs, askBeforeActing = ask,
                clientMessageId = newPost().requestId, calendarDelivery = delivery, calendarOwner = true,
            )
            assertFalse(JSONObject(frame.bodyUtf8).has("X-Alpha-Calendar-Owner"))
            return JSONObject(frame.headersJson).opt("X-Alpha-Calendar-Owner") == "1"
        }
        assertTrue(marked(false, true))
        assertFalse(marked(true, true))
        assertFalse(marked(false, false))
        assertFalse(marked(false, true, listOf("shared")))
    }

    @Test
    fun onlyTheVerifiedPostBindsAndOldTerminalsStillSettle() {
        val post = newPost()
        val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            "call", room, "Find my event", clientMessageId = post.requestId, calendarDelivery = true,
        )
        assertEquals("1", JSONObject(frame.headersJson).getString("X-Alpha-Calendar-Completion"))
        assertFalse(JSONObject(frame.headersJson).has("X-Alpha-Calendar-Owner"))
        assertEquals(post.requestId, JSONObject(frame.bodyUtf8).getString("clientMessageId"))
        val terminal = JSONObject().put("fullText", "Checking")
        fun read() = (AlphaOverlayBrokerProtocol.decodeChatOutcome(terminal.toString(), 200, 1, post) as BrokerChatOutcome.Success).reply
        assertEquals("Checking", read().text)
        assertNull(read().calendar)
        terminal.put("messageId", "answer").put("userMessageId", "user").put("conversationId", "another")
        assertNull(read().calendar)
        terminal.put("conversationId", room).put("clientMessageId", newPost().requestId)
        assertNull(read().calendar)
        terminal.put("clientMessageId", post.requestId)
        assertEquals("user", read().calendar?.origin?.inReplyTo)
        terminal.put("error", "refused")
        assertTrue(AlphaOverlayBrokerProtocol.decodeChatOutcome(terminal.toString(), 200, 1, post) is BrokerChatOutcome.Failed)
    }

    @Test
    fun exactSubmittedTurnSurvivesRedeliveryRestartAndAnUnrelatedActiveComposer() = runBlocking {
        var shown = settle(settle(AssistSheetState())).copy(
            composerText = "Unsent", voicePhase = OverlayVoiceUiPhase.SPEAKING, readingAloudTurnId = 2,
            selectedActionMessageKey = "a:2", conversationVisit = 12L,
        )
        val before = shown
        val origin = requireNotNull(before.turns.first().calendar).origin
        val result = CalendarCompletion(origin, "delayed", "Several events match")
        val backing = InMemoryOverlayStore()
        val store = OverlayReceiptStore(backing, session = owner)
        store.saveTurns(shown.turns, room)
        var changes = 0
        repeat(2) {
            var offered = 0
            pullVisibleCalendar(owner, room, store, { true }, { shown }, { shown = it; changes++ }) { key, current, persist ->
                offered++
                assertTrue(current())
                if (key != origin) {
                    assertFalse(persist(result))
                    return@pullVisibleCalendar false
                }
                for (foreign in listOf(origin.copy(inReplyTo = "user-2"), origin.copy(conversationId = "elsewhere"),
                    origin.copy(requestId = newPost().requestId), origin.copy(ownerScope = "b".repeat(64)), origin.copy(epoch = 8))) {
                    assertFalse(persist(result.copy(origin = foreign)))
                }
                assertFalse(persist(result.copy(messageId = "assistant-1")))
                assertFalse(persist(result.copy(messageId = "user-2")))
                assertTrue(persist(result))
                assertFalse(persist(result.copy(messageId = "different")))
                assertFalse(persist(result.copy(text = "conflicting")))
                true
            }
            assertEquals(2, offered)
        }
        assertEquals(1, changes)
        val expected = before.turns.first().copy(calendar = requireNotNull(before.turns.first().calendar).copy(result = result))
        assertEquals(before.copy(turns = listOf(expected, before.turns.last())), shown)
        assertEquals(shown.turns, OverlayReceiptStore(backing, session = session()).loadTurns())
        for (changed in listOf(session("b"), session(epoch = 8))) {
            val hidden = requireNotNull(OverlayReceiptStore(backing, session = changed).loadTurns())
            assertTrue(hidden.none { it.calendar != null })
        }
        val fork = AssistSheetReducer.forkConversationFromTurn(shown, 2, true)
        assertTrue(fork.turns.none { it.calendar != null })
        val edit = AssistSheetReducer.beginSubmission(shown.copy(editingTurnId = 2), "Try again") as AssistSheetReducer.Submission.Broker
        assertTrue(edit.state.turns.none { it.calendar != null })
    }

    @Test
    fun noAckOnLostFocusReplacedVisitDeletedHistoryOrFailedCommit() = runBlocking {
        val initial = settle(AssistSheetState())
        val backing = object : OverlayKeyValueStore by InMemoryOverlayStore() {
            var durable = false
            override suspend fun flush(): Boolean = durable
        }
        val store = OverlayReceiptStore(backing, session = owner)
        store.saveTurns(initial.turns, room)
        var state = initial
        for (event in listOf("focus", "visit", "cleared", "failed", "retry")) {
            var visible = true
            if (event == "failed") store.saveTurns(initial.turns, room)
            var called = false
            pullVisibleCalendar(owner, room, store, { visible }, { state }, { state = it }) { origin, _, persist ->
                called = true
                when (event) {
                    "focus" -> visible = false
                    "visit" -> state = state.copy(conversationVisit = 5L)
                    "cleared" -> store.clear()
                    "retry" -> backing.durable = true
                }
                val committed = persist(CalendarCompletion(origin, "delayed", "Couldn't find a match"))
                assertEquals(event, event == "retry", committed)
                committed
            }
            assertTrue(called)
            if (event == "cleared") assertNull(store.loadConversation())
            if (event !in setOf("failed", "retry")) assertNull(state.turns.first().calendar?.result)
        }
        assertEquals(state.turns, store.loadTurns())
    }

    @Test
    fun onlyTheTwelveRetainedTargetsInTheCurrentThreadCanBeChecked() = runBlocking {
        var shown = AssistSheetState()
        repeat(14) { shown = settle(shown) }
        val store = OverlayReceiptStore(InMemoryOverlayStore(), session = owner)
        store.saveTurns(shown.turns, room)
        val asked = mutableListOf<String>()
        for ((session, conversation) in listOf(session("b") to room, session(epoch = 8) to room, owner to "another", owner to room)) {
            pullVisibleCalendar(session, conversation, store, { true }, { shown }, { error("No result") }) { origin, _, _ ->
                asked.add(origin.inReplyTo)
                false
            }
        }
        assertEquals((14 downTo 3).map { "user-$it" }, asked)
    }
}
