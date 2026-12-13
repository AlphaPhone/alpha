package ai.alphacompute.os.overlay.model

import ai.alphacompute.nativeapp.common.ipc.CalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.CalendarOrigin
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import org.json.JSONObject

// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
data class CalendarTurn(
    val origin: CalendarOrigin,
    val assistantId: String,
    val result: CalendarCompletion? = null,
) {
    internal fun encode(): JSONObject = JSONObject().put("origin", origin.encode())
        .put("messageId", assistantId).put("result", result?.encode())

    companion object {
        internal fun confirmed(
            session: ResidentSession,
            conversationId: String,
            requestId: String,
            terminal: JSONObject,
        ): CalendarTurn? {
            val origin = CalendarOrigin.confirmed(session, conversationId, requestId, terminal) ?: return null
            return CalendarTurn(origin, terminal.getString("messageId"))
        }

        internal fun decode(json: JSONObject, session: ResidentSession, conversationId: String): CalendarTurn? {
            val origin = CalendarOrigin.decode(json.optJSONObject("origin") ?: return null) ?: return null
            if (!origin.matches(session) || origin.conversationId != conversationId) return null
            val turn = confirmed(session, conversationId, origin.requestId, JSONObject()
                .put("userMessageId", origin.inReplyTo).put("messageId", json.opt("messageId"))) ?: return null
            val result = json.optJSONObject("result")?.let { CalendarCompletion.decode(it) } ?: return turn
            return turn.copy(result = result.takeIf { it.origin == origin && it.messageId != turn.assistantId })
        }
    }
}

internal fun List<AssistTurn>.withCalendarResult(result: CalendarCompletion): List<AssistTurn>? {
    val origin = result.origin
    val target = singleOrNull { turn ->
        turn.calendar?.let { it.origin.requestId == origin.requestId || it.origin.inReplyTo == origin.inReplyTo } == true
    } ?: return null
    val verified = target.calendar ?: return null
    if (verified.origin != origin || target.isError || target.isPending || target.isLocal) return null
    for (turn in this) {
        val slot = turn.calendar ?: continue
        if (result.messageId == slot.origin.requestId || result.messageId == slot.origin.inReplyTo ||
            result.messageId == slot.assistantId || turn !== target && result.messageId == slot.result?.messageId
        ) return null
    }
    if (verified.result != null) return takeIf { verified.result == result }
    return map { if (it === target) it.copy(calendar = verified.copy(result = result)) else it }
}

internal suspend fun pullVisibleCalendar(
    session: ResidentSession,
    conversationId: String,
    store: OverlayReceiptStore,
    current: () -> Boolean,
    state: () -> AssistSheetState,
    publish: (AssistSheetState) -> Unit,
    pull: suspend (CalendarOrigin, () -> Boolean, suspend (CalendarCompletion) -> Boolean) -> Boolean,
) {
    if (!current()) return
    val visit = state().conversationVisit
    val origins = state().turns.asReversed().asSequence().mapNotNull { it.calendar?.origin }
        .filter { it.matches(session) && it.conversationId == conversationId }
        .take(OverlayReceiptStore.DEFAULT_MAX_TURNS).toList()
    fun active() = current() && state().conversationVisit == visit
    for (origin in origins) {
        if (!active()) return
        pull(origin, ::active) accept@{ result ->
            if (result.origin != origin || !active()) return@accept false
            val before = state()
            val turns = before.turns.withCalendarResult(result) ?: return@accept false
            store.commitCalendar(result) {
                if (turns !== before.turns) publish(before.copy(turns = turns))
            } && active()
        }
    }
}
