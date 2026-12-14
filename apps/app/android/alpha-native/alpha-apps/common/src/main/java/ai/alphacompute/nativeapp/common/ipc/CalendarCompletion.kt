package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaRequestCallback
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
private val messageKey = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
internal val calendarRequestKey = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
private val ownerKey = Regex("[0-9a-f]{64}")

data class CalendarOrigin(
    val ownerScope: String,
    val epoch: Long,
    val conversationId: String,
    val requestId: String,
    val inReplyTo: String,
) {
    internal fun valid() = ownerKey.matches(ownerScope) && epoch > 0 && AlphaIpcContract.isConversationId(conversationId) &&
        calendarRequestKey.matches(requestId) && messageKey.matches(inReplyTo) && inReplyTo != requestId

    fun matches(session: ResidentSession) = ownerScope == session.ownerScope && epoch == session.epoch && valid()

    fun encode(): JSONObject = JSONObject().put("version", 1).put("ownerScope", ownerScope).put("epoch", epoch)
        .put("conversationId", conversationId).put("requestId", requestId).put("inReplyTo", inReplyTo)

    companion object {
        fun confirmed(session: ResidentSession, conversationId: String, requestId: String, terminal: JSONObject): CalendarOrigin? {
            val user = terminal.opt("userMessageId") as? String ?: return null
            val reply = terminal.opt("messageId") as? String ?: return null
            if (reply == user || reply == requestId || !messageKey.matches(reply) ||
                terminal.has("conversationId") && terminal.opt("conversationId") != conversationId ||
                terminal.has("clientMessageId") && terminal.opt("clientMessageId") != requestId ||
                terminal.has("requestId") && terminal.opt("requestId") != requestId
            ) return null
            return CalendarOrigin(session.ownerScope, session.epoch, conversationId, requestId, user).takeIf { it.valid() }
        }

        fun decode(value: JSONObject): CalendarOrigin? {
            if (value.length() != 6 || value.opt("version") != 1) return null
            val epoch = when (val n = value.opt("epoch")) {
                is Int -> n.toLong()
                is Long -> n
                else -> return null
            }
            return CalendarOrigin(
                value.opt("ownerScope") as? String ?: return null, epoch,
                value.opt("conversationId") as? String ?: return null,
                value.opt("requestId") as? String ?: return null,
                value.opt("inReplyTo") as? String ?: return null,
            ).takeIf { it.valid() }
        }
    }
}

data class CalendarCompletion(val origin: CalendarOrigin, val messageId: String, val text: String) {
    fun encode(): JSONObject = JSONObject().put("origin", origin.encode()).put("messageId", messageId).put("text", text)

    companion object {
        fun decode(value: JSONObject): CalendarCompletion? {
            if (value.length() != 3) return null
            val origin = CalendarOrigin.decode(value.optJSONObject("origin") ?: return null) ?: return null
            return read(origin, value)
        }

        internal fun response(origin: CalendarOrigin, root: JSONObject): CalendarCompletion? {
            val value = root.optJSONObject("reply") ?: return null
            if (root.length() != 1 || value.length() != 6 || value.opt("version") != 1 ||
                value.opt("conversationId") != origin.conversationId || value.opt("requestId") != origin.requestId ||
                value.opt("inReplyTo") != origin.inReplyTo
            ) return null
            return read(origin, value)
        }

        private fun read(origin: CalendarOrigin, value: JSONObject): CalendarCompletion? {
            val message = value.opt("messageId") as? String ?: return null
            val text = value.opt("text") as? String ?: return null
            if (!messageKey.matches(message) || message == origin.inReplyTo || message == origin.requestId ||
                text.length > 32768 || text.isBlank() || '\u0000' in text
            ) return null
            return CalendarCompletion(origin, message, text)
        }
    }
}

suspend fun pullCalendarCompletion(
    broker: IAlphaAgentBroker,
    origin: CalendarOrigin,
    current: () -> Boolean,
    persist: suspend (CalendarCompletion) -> Boolean,
): Boolean = exchangeCalendarCompletion(origin, current, persist, { broker.abort(it) }) { id, json, callback ->
    broker.pullCalendarCompletion(id, json, callback)
}

internal suspend fun exchangeCalendarCompletion(
    origin: CalendarOrigin,
    current: () -> Boolean,
    persist: suspend (CalendarCompletion) -> Boolean,
    abort: (String) -> Unit = {},
    dispatch: (String, String, IAlphaRequestCallback) -> Unit,
): Boolean {
    suspend fun call(json: JSONObject): BrokerResponseFrame? {
        currentCoroutineContext().ensureActive()
        if (!current()) return null
        val frame = BrokerRequestFrame(UUID.randomUUID().toString(), "pullCalendarCompletion", "")
        val timeout = if (json.has("ackMessageId")) 3_000L else 12_000L
        return frame.exchangeAgentFrame(timeout, ResidentSession.unavailable, null, { true }, abort) { _, callback ->
            dispatch(frame.callId, json.toString(), callback)
        }?.takeIf { it.isSuccess && current() }
    }
    return try {
        if (!origin.valid()) return false
        val result = call(origin.encode()) ?: return false
        if (result.status != 200) return false
        val completion = CalendarCompletion.response(origin, JSONObject(result.bodyJson)) ?: return false
        if (!persist(completion)) return false
        call(origin.encode().put("ackMessageId", completion.messageId))?.status == 204
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
