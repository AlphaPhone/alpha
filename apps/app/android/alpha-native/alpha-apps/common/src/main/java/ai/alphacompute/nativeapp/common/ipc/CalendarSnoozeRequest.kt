// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
package ai.alphacompute.nativeapp.common.ipc

import java.util.UUID

class CalendarSnoozeRequest private constructor(
    val owner: String,
    val epoch: Long,
    val id: String,
    val revision: Int,
    val untilMs: Long,
    private val attempt: UUID,
) {
    val argument: String get() = "$owner|$epoch|$id|$revision|$untilMs|$attempt"
    val receipt: String get() = "$attempt|${revision + 1}|$untilMs"

    fun matches(session: ResidentSession?): Boolean = session?.ownerScope == owner && session.epoch == epoch

    companion object {
        const val CALENDAR = "ai.alphacompute.native.calendar"
        const val REMINDERS = "ai.alphacompute.native.reminders"
        const val AUTHORITY = "$REMINDERS.calendar"
        const val METHOD = "snooze"
        const val SAVED = "saved"
        const val PERMISSION = "ai.alphacompute.permission.AGENT_IPC"
        private val scope = Regex("[0-9a-f]{64}")
        private val key = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")

        fun supports(id: String) = key.matches(id)

        fun create(session: ResidentSession, id: String, revision: Long, untilMs: Long): CalendarSnoozeRequest? =
            if (!key.matches(id) || revision !in 1L until Int.MAX_VALUE.toLong()) null
            else CalendarSnoozeRequest(session.ownerScope, session.epoch, id, revision.toInt(), untilMs, UUID.randomUUID())

        fun read(argument: String?, now: Long): CalendarSnoozeRequest? {
            if (argument == null || argument.length > 300) return null
            val values = argument.split('|', limit = 7)
            if (values.size != 6 || !scope.matches(values[0]) || !key.matches(values[2])) return null
            val epoch = values[1].toLongOrNull() ?: return null
            val revision = values[3].toIntOrNull() ?: return null
            val until = values[4].toLongOrNull() ?: return null
            val attempt = runCatching { UUID.fromString(values[5]) }.getOrNull() ?: return null
            if (epoch <= 0L || revision !in 1 until Int.MAX_VALUE || until !in 1L..253402300799999L ||
                now < 0L || until - now !in 585_000L..600_000L || attempt.version() != 4
            ) return null
            return CalendarSnoozeRequest(values[0], epoch, values[2], revision, until, attempt)
                .takeIf { it.argument == argument }
        }
    }
}
