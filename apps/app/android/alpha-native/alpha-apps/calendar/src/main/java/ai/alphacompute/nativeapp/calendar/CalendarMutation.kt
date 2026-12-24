package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import org.json.JSONObject

internal class CalendarWriteUnconfirmed(val approval: Boolean = false) : Exception(
    if (approval) "Approval requested in Alpha. Check Calendar after you decide."
    else "Calendar couldn’t confirm the change. Refresh before trying again.",
)

internal fun JSONObject.calendarOrigin(): CalendarOrigin? {
    val provider = opt("provider") as? String ?: return null
    val side = opt("side") as? String ?: return null
    val account = opt("connectorAccountId") as? String ?: return null
    if (provider !in setOf("eliza", "google") || side !in setOf("owner", "agent") || account.isBlank()) return null
    return CalendarOrigin(provider, side, account)
}

internal enum class CalendarMutation(private val operation: String) {
    CREATE("schedule_event"),
    EDIT("modify_event"),
    DELETE("cancel_event"),
    DECLINE("respond_invitation");

    /** The draft's local event ID includes a per-visit nonce. Identical retries name the same ledger request. */
    fun key(event: CalendarEvent, zone: ZoneId? = null): String {
        val parts = listOf(
            operation, event.eventId, event.calendarId, event.grantId.orEmpty(), event.origin?.connectorAccountId.orEmpty(),
            event.origin?.provider.orEmpty(), event.origin?.side.orEmpty(), event.providerVersion.orEmpty(),
            event.title, event.description, event.location, event.startEpochMs.toString(), event.endEpochMs.toString(),
            event.isAllDay.toString(), if (event.isAllDay) "UTC" else zone?.id.orEmpty(), event.cancellationMode,
        )
        val input = parts.joinToString("") { it.length.toString() + ":" + it }
        val hash = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return "native-calendar-" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    }

    /** Only a verified read-back or deletion receipt changes the locally displayed event. */
    fun checked(response: BrokerResponseFrame?, expected: CalendarEvent): CalendarEvent? {
        fun unknown(): Nothing = throw CalendarWriteUnconfirmed()
        if (response == null || response.errorCode != null || response.errorMessage != null) unknown()
        val root = runCatching { JSONObject(response.bodyJson) }.getOrNull()
        if (response.status == 202 && !(root?.opt("approvalRequestId") as? String).isNullOrBlank()) {
            throw CalendarWriteUnconfirmed(approval = true)
        }
        if (response.status in 400..499 && response.status != 408 &&
            root?.opt("code") !in setOf("CALENDAR_MUTATION_IN_FLIGHT", "CALENDAR_MUTATION_OUTCOME_UNKNOWN")
        ) return null
        if (response.status != 200 || root == null || root.has("approvalRequestId") || root.has("confirmed") ||
            !root.isNull("error")
        ) unknown()

        val receipt = root.optJSONObject("receipt") ?: unknown()
        val source = receipt.optJSONObject("source") ?: unknown()
        val id = receipt.opt("eventId") as? String ?: unknown()
        val version = receipt.opt("providerVersion") as? String ?: unknown()
        val accepted = receipt.opt("acceptedAt") as? String ?: unknown()
        if (!receipt.isNull("error") || !source.isNull("error") ||
            receipt.opt("operation") != operation || id.isBlank() || version.isBlank() ||
            runCatching { Instant.parse(accepted) }.isFailure || expected.origin == null ||
            source.calendarOrigin() != expected.origin || source.opt("grantId") != expected.grantId ||
            source.opt("calendarId") != expected.calendarId || this != CREATE && id != expected.eventId
        ) unknown()

        fun read(raw: JSONObject?): CalendarEvent {
            if (raw == null || !raw.isNull("error") || raw.opt("calendarId") != expected.calendarId ||
                raw.opt("title") !is String || raw.opt("description") !is String || raw.opt("location") !is String
            ) unknown()
            val allDay = raw.opt("isAllDay") as? Boolean ?: unknown()
            val start = raw.opt("startAt") as? String ?: unknown()
            val end = raw.opt("endAt") as? String ?: unknown()
            val event = CalendarSyncJsonParser.parseAgentEventObject(raw) ?: unknown()
            if (event.isAllDay != allDay || CalendarSyncJsonParser.parseIsoEpochMs(start, allDay) != event.startEpochMs ||
                CalendarSyncJsonParser.parseIsoEpochMs(end, allDay) != event.storedEndMs ||
                event.eventId != id || event.origin != expected.origin || event.grantId != expected.grantId ||
                event.calendarId != expected.calendarId || event.repeating || event.providerVersion.isNullOrBlank()
            ) unknown()
            return event
        }

        val shown = read(root.optJSONObject("event"))
        if (this == CREATE) {
            if (!receipt.has("target") || !receipt.isNull("target")) unknown()
        } else {
            val target = read(receipt.optJSONObject("target"))
            if (target.providerVersion != expected.providerVersion || !target.sameProviderEvent(expected)) unknown()
            if (this == DELETE) {
                if (root.opt("deleted") != true || !receipt.has("event") || !receipt.isNull("event") ||
                    version != "deleted:" + target.providerVersion || shown != target
                ) unknown()
                return expected
            }
        }
        val rawEvent = receipt.optJSONObject("event") ?: unknown()
        val event = read(rawEvent)
        if (root.has("deleted") || shown != event || version != event.providerVersion) unknown()
        if (this == DECLINE) {
            val attendees = rawEvent.optJSONArray("attendees") ?: unknown()
            val own = (0 until attendees.length()).mapNotNull { attendees.optJSONObject(it) }.singleOrNull { it.opt("self") == true }
            if (own?.opt("responseStatus") != "declined") unknown()
            return expected
        }
        if (event.title != expected.title || event.startEpochMs != expected.startEpochMs ||
            event.storedEndMs != expected.storedEndMs || event.isAllDay != expected.isAllDay ||
            event.description != expected.description || event.location != expected.location
        ) unknown()
        return event.copy(
            id = if (this == CREATE) event.id else expected.id,
            calendarName = expected.calendarName,
            conferenceUrl = event.conferenceUrl ?: expected.conferenceUrl,
        )
    }
}
