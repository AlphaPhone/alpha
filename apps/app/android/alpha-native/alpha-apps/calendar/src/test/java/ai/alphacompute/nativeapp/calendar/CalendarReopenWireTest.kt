package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarReopenWireTest {
    private val day = LocalDate.of(2028, 2, 29)
    private val zone = ZoneId.of("Asia/Kathmandu")
    private val due = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
    private val item = CalendarReminder(
        "rem:1", "Private", day, null, completedAtMs = due - 120_000, recurrence = "none", revision = 7L,
    )
    private val review = CalendarReopen(item, due, zone, sending = true)
    private val receipt = """{"id":"rem:1","revision":8,"dueDate":"2028-02-29","dueMinute":540,"completed":false,"alertMinutes":null}"""
    private val status = """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":5}"""

    private inner class Agent : BinderBrokerProbe {
        override val ownerSession = MutableStateFlow(ResidentSession.read(status))
        override var isConnected = true
        val calls = mutableListOf<BrokerRequestFrame>()
        var reply: (BrokerRequestFrame) -> BrokerResponseFrame? = { BrokerResponseFrame(it.callId, 200, receipt) }
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = false
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            calls += frame
            return reply(frame)
        }
    }

    // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
    @Test fun oneOwnerBoundPostKeepsTheReviewedLocalMinuteAndOnlyFiveFields() = runTest {
        val agent = Agent()
        val probe = agent.forSession(requireNotNull(agent.ownerSession.value))
        val client = BinderCalendarRemoteSyncClient(probe, nowMs = { due - 60_000 })
        assertTrue(client.reopenReminder(review))
        val frame = agent.calls.single()
        assertEquals("POST", frame.method)
        assertEquals("/api/alpha/calendar/reopen-reminder", frame.path)
        val headers = JSONObject(frame.headersJson)
        assertEquals("a".repeat(64), headers.getString("X-Alpha-Owner-Scope"))
        assertEquals("5", headers.getString("X-Alpha-Owner-Epoch"))
        val request = JSONObject(requireNotNull(frame.bodyJson))
        assertEquals(5, request.length())
        assertEquals("rem:1", request.get("id"))
        assertEquals(7, request.get("expectedRevision"))
        assertEquals("2028-02-29", request.get("dueDate"))
        assertEquals(540, request.get("dueMinute"))
        assertEquals(due, request.get("dueAtMs"))
        val midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        agent.reply = { BrokerResponseFrame(it.callId, 200, receipt.replace("2028-02-29", "2028-03-01").replace("540", "0").replace(":8", ":9")) }
        assertTrue(BinderCalendarRemoteSyncClient(probe, nowMs = { midnight - 20_000 }).reopenReminder(review.copy(dueAtMs = midnight)))
    }

    // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
    @Test fun unopenedInvalidExpiredOrUnavailableReviewsNeverPost() = runTest {
        val agent = Agent()
        val client = BinderCalendarRemoteSyncClient(agent, nowMs = { due - 1 })
        for (invalid in listOf(
            review.copy(sending = false), review.copy(dueAtMs = due + 1), review.copy(item = item.copy(id = " bad")),
            review.copy(item = item.copy(revision = 0)), review.copy(item = item.copy(completedAtMs = null)),
            review.copy(item = item.copy(recurrence = "daily")),
        )) assertFalse(client.reopenReminder(invalid))
        assertFalse(BinderCalendarRemoteSyncClient(agent, nowMs = { due }).reopenReminder(review))
        agent.isConnected = false
        assertFalse(client.reopenReminder(review))
        agent.isConnected = true
        agent.ownerSession.value = null
        assertFalse(client.reopenReminder(review))
        assertTrue(agent.calls.isEmpty())
    }

    // spec/app/calendar/reminderReopen.md, "A cancelled review has no effect, and only the current answer can retire a sent review"
    @Test fun onlyTheExactWholeReceiptConfirmsWithoutRetry() = runTest {
        val agent = Agent()
        val client = BinderCalendarRemoteSyncClient(agent, nowMs = { due - 1 })
        val invalid = listOf(
            receipt.replace("rem:1", "rem:2"), receipt.replace(":8", ":7"), receipt.replace(":8", ":10"),
            receipt.replace(":8", ":8.0"), receipt.replace("02-29", "02-28"), receipt.replace("540", "541"),
            receipt.replace("540", "\"540\""), receipt.replace("false", "true"), receipt.replace("null", "0"),
            receipt.replace(",\"alertMinutes\":null", ""), receipt.replace("}", ",\"owner\":\"other\"}"), receipt + "{}",
            receipt.replace("{", "{\"id\":\"other\","), " ".repeat(1024) + receipt,
        )
        for (raw in invalid) {
            agent.reply = { BrokerResponseFrame(it.callId, 200, raw) }
            assertFalse(raw, client.reopenReminder(review))
        }
        agent.reply = { BrokerResponseFrame(it.callId, 206, receipt) }
        assertFalse(client.reopenReminder(review))
        agent.reply = { BrokerResponseFrame("stale", 200, receipt) }
        assertFalse(client.reopenReminder(review))
        agent.reply = { BrokerResponseFrame(it.callId, 200, receipt, errorCode = "stale") }
        assertFalse(client.reopenReminder(review))
        agent.reply = { null }
        assertFalse(client.reopenReminder(review))
        agent.reply = {
            agent.ownerSession.value = ResidentSession.read(status)
            BrokerResponseFrame(it.callId, 200, receipt)
        }
        assertFalse(client.reopenReminder(review))
        assertEquals(invalid.size + 5, agent.calls.size)
    }
}
