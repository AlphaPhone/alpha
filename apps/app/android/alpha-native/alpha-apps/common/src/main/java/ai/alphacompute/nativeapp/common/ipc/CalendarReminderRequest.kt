// spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
package ai.alphacompute.nativeapp.common.ipc

import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** No reminder contents or resident undo key cross this boundary. */
class CalendarReminderRequest private constructor(
    val owner: String, val epoch: Long, val id: String, val revision: Int,
    val due: Long, val target: Long?, val undo: UUID?, val zone: ZoneId,
    val started: Long, val elapsed: Long, val attempt: UUID,
) {
    val argument get() = "$owner|$epoch|$id|$revision|$due|${target ?: ""}|${undo ?: ""}|$zone|$started|$elapsed|$attempt"

    fun matches(session: ResidentSession) = session.ownerScope == owner && session.epoch == epoch

    fun fresh(nowMs: Long, elapsedMs: Long) = nowMs - started in 0L..15_000L && elapsedMs - elapsed in 0L..15_000L

    fun receipt(resultRevision: Int, reversible: Boolean): String =
        "$attempt|$resultRevision|${if (reversible) 1 else 0}"

    fun answer(raw: String?): Receipt? {
        val fields = raw?.takeIf { it.length <= 64 }?.split('|') ?: return null
        if (fields.size != 3) return null
        val after = fields[1].toIntOrNull() ?: return null
        val reversible = fields[2] == "1"
        if (after <= revision || after <= 0 || raw != receipt(after, reversible) ||
            reversible && (target != null || undo != null || after >= Int.MAX_VALUE)
        ) return null
        return Receipt(this, after, reversible)
    }

    class Receipt internal constructor(val request: CalendarReminderRequest, val revision: Int, val reversible: Boolean) {
        fun remaining(nowMs: Long, elapsedMs: Long): Long {
            val wall = nowMs - request.started
            val clock = elapsedMs - request.elapsed
            if (!reversible || wall < 0 || clock < 0) return 0
            return (5_000L - maxOf(wall, clock)).coerceAtLeast(0L)
        }
    }

    companion object {
        const val METHOD = "change-reminder"
        private val scope = Regex("[0-9a-f]{64}")
        private val times = 0L..253402300799999L

        fun create(session: ResidentSession, id: String, revision: Long, due: Long, target: Long?,
                   undo: Receipt?, zone: ZoneId, nowMs: Long, elapsedMs: Long): CalendarReminderRequest? {
            if (undo != null && (undo.remaining(nowMs, elapsedMs) == 0L || !undo.request.matches(session) ||
                    undo.request.id != id || undo.request.due != due || undo.request.zone != zone ||
                    undo.request.revision.toLong() != revision || target != null)) return null
            if (revision !in 1L until Int.MAX_VALUE.toLong()) return null
            val input = CalendarReminderRequest(session.ownerScope, session.epoch, id,
                undo?.revision ?: revision.toInt(), due, target, undo?.request?.attempt, zone,
                nowMs, elapsedMs, UUID.randomUUID())
            return read(input.argument, nowMs, elapsedMs, zone)
        }

        fun read(raw: String?, nowMs: Long, elapsedMs: Long, zone: ZoneId): CalendarReminderRequest? {
            val values = raw?.takeIf { it.length <= 450 }?.split('|', limit = 12) ?: return null
            if (values.size != 11 || !scope.matches(values[0]) || !CalendarSnoozeRequest.supports(values[2]) ||
                values[7] != zone.id || (values[5].isNotEmpty() && values[6].isNotEmpty())) return null
            return runCatching {
                val request = CalendarReminderRequest(values[0], values[1].toLong(), values[2], values[3].toInt(),
                    values[4].toLong(), values[5].takeIf { it.isNotEmpty() }?.toLong(),
                    values[6].takeIf { it.isNotEmpty() }?.let(UUID::fromString), zone,
                    values[8].toLong(), values[9].toLong(), UUID.fromString(values[10]))
                require(request.argument == raw && request.epoch > 0 && request.revision in 1 until Int.MAX_VALUE &&
                    request.started in times && request.elapsed >= 0L && request.fresh(nowMs, elapsedMs) &&
                    request.due in times && request.attempt.version() == 4 &&
                    (request.undo == null || request.undo.version() == 4 && request.undo != request.attempt))
                request.target?.let { time ->
                    require(time in times && time > nowMs && time != request.due && time % 60_000L == 0L)
                    require(zone.rules.getValidOffsets(Instant.ofEpochMilli(time).atZone(zone).toLocalDateTime()).size == 1)
                }
                request
            }.getOrNull()
        }
    }
}
