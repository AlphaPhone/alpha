// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
package ai.alphacompute.nativeapp.common.ipc

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.UUID

/** Stable identity and fields only. No note, account token, provider route or authority to submit. */
data class CalendarCreation(
    val day: String, val time: String = "09:00", val title: String = "",
    val lead: Int = 0, val repeat: String = "none", val key: UUID = UUID.randomUUID(),
) {
    val id get() = "calendar-$key"
    val encoded: String get() {
        val bytes = title.toByteArray()
        require(title.length <= 240 && bytes.toString(Charsets.UTF_8) == title && day.length <= 10 && time.length <= 5)
        require(day.all { it in "0123456789-" } && time.all { it in "0123456789:" })
        require(lead in leads && repeat in repeats && key.version() == 4)
        return "$key|$day|$time|$lead|$repeat|${Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)}"
    }

    fun due(zone: ZoneId): Long? = runCatching {
        require(day.length == 10 && time.length == 5)
        val local = LocalDateTime.parse("${day}T$time")
        require(local.year in 1970..9999 && zone.rules.getValidOffsets(local).size == 1)
        local.atZone(zone).toInstant().toEpochMilli()
    }.getOrNull()

    fun valid(zone: ZoneId, now: Long, checking: Boolean): Boolean {
        val at = due(zone) ?: return false
        return title.isNotBlank() && title == title.trim() && title.none { it.isISOControl() } &&
            (checking || at - lead * 60_000L > now) && runCatching { encoded }.isSuccess
    }

    override fun toString() = "Private reminder"

    companion object {
        val leads = listOf(0, 10, 30, 60)
        val repeats = listOf("none", "daily", "weekly", "monthly")
        fun decode(value: String): CalendarCreation {
            require(value.length <= 1_100)
            val fields = value.split('|', limit = 7)
            require(fields.size == 6)
            val title = Base64.getUrlDecoder().decode(fields[5]).toString(Charsets.UTF_8)
            return CalendarCreation(fields[1], fields[2], title, fields[3].toInt(), fields[4], UUID.fromString(fields[0]))
                .also { require(it.encoded == value) }
        }
    }
}

/** Separate submission and read-only lookup. Both bind a fresh private receipt to this form. */
class CalendarCreateRequest private constructor(
    private val scope: String, private val epoch: Long, val form: CalendarCreation, val checking: Boolean,
    private val at: Long, private val tick: Long, val zone: ZoneId, private val attempt: UUID,
) {
    val argument get() = "$scope|$epoch|$at|$tick|$zone|$attempt|$checking|${form.encoded}"
    val receipt get() = "$attempt|${form.id}|$checking"
    fun matches(session: ResidentSession) = session.ownerScope == scope && session.epoch == epoch
    fun live(now: Long, elapsed: Long, currentZone: ZoneId) = currentZone == zone &&
        now - at in 0L..15_000L && elapsed - tick in 0L..15_000L

    companion object {
        const val METHOD = "create-reminder"
        fun create(owner: ResidentSession, form: CalendarCreation, checking: Boolean,
                   now: Long, elapsed: Long, zone: ZoneId): CalendarCreateRequest? {
            if (!form.valid(zone, now, checking)) return null
            return CalendarCreateRequest(owner.ownerScope, owner.epoch, form, checking, now, elapsed, zone, UUID.randomUUID())
        }

        fun read(raw: String?, now: Long, elapsed: Long, zone: ZoneId): CalendarCreateRequest? = runCatching {
            require(raw != null && raw.length <= 1_400)
            val parts = raw.split('|', limit = 8)
            require(parts.size == 8 && parts[4] == zone.id && parts[0].matches(Regex("[a-f0-9]{64}")))
            val request = CalendarCreateRequest(parts[0], parts[1].toLong(), CalendarCreation.decode(parts[7]),
                parts[6].toBooleanStrict(), parts[2].toLong(), parts[3].toLong(), zone, UUID.fromString(parts[5]))
            require(request.argument == raw && request.attempt.version() == 4 && request.epoch > 0 &&
                request.at >= 0 && request.tick >= 0 && request.live(now, elapsed, zone) &&
                request.form.valid(zone, now, request.checking))
            request
        }.getOrNull()
    }
}
