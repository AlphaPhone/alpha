// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarDayEvent;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarEditLocalOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarEditResult;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.MatchedCalendarInstance;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

final class AlphaCalendarEdit {
    private AlphaCalendarEdit() {}

    private static final Set<String> TARGET = Set.of("title", "date", "time");
    private static final Set<String> CHANGE = Set.of("title", "date", "time", "durationMinutes", "location", "description");

    static boolean isRecurring(String rrule, String rdate, String originalId, String originalSyncId) {
        return hasText(rrule) || hasText(rdate) || hasText(originalId) || hasText(originalSyncId);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    static boolean validFields(JSONObject event, JSONObject change) {
        if (event.length() == 0 || change.length() == 0) return false;
        return valid(event, TARGET) && valid(change, CHANGE);
    }

    private static boolean valid(JSONObject fields, Set<String> allowed) {
        for (var keys = fields.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!allowed.contains(key)) return false;
            Object value = fields.opt(key);
            if ("durationMinutes".equals(key)) {
                if (!(value instanceof Integer minutes) || minutes < 1 || minutes > 532_800) return false;
                continue;
            }
            if (!(value instanceof String text)) return false;
            boolean notes = key.equals("description");
            int limit = notes ? 16_000 : key.equals("location") ? 2_000 : 500;
            if (text.isBlank() && !(text.isEmpty() && (notes || key.equals("location")))) return false;
            String safe = notes ? AlphaHeadlessDeviceActionClient.sanitizeSafeBody(text, limit)
                : AlphaHeadlessDeviceActionClient.sanitizeSafeText(text, limit);
            if (!text.equals(safe)) return false;
        }
        return true;
    }

    static final class Candidates {
        private final CalendarEditLocalOperation edit;
        private final ZoneId zone;
        private final int limit;
        private final List<MatchedCalendarInstance> matches = new ArrayList<>();
        private LocalDate day;
        private boolean exact;

        Candidates(CalendarEditLocalOperation edit, ZoneId zone, int limit) {
            this.edit = edit;
            this.zone = zone;
            this.limit = limit;
        }

        void consider(MatchedCalendarInstance candidate) {
            CalendarDayEvent event = candidate.event();
            var start = Instant.parse(event.startIso()).atZone(event.allDay() ? ZoneOffset.UTC : zone);
            var date = start.toLocalDate();
            if (edit.eventDate() != null && !date.toString().equals(edit.eventDate())) return;
            if (edit.eventTime() != null && (event.allDay()
                || !LocalTime.parse(edit.eventTime()).equals(start.toLocalTime().withSecond(0).withNano(0)))) return;
            String title = edit.eventTitle();
            boolean same = title == null || title.equalsIgnoreCase(event.title());
            if (!same && !event.title().toLowerCase(Locale.ROOT).contains(title.toLowerCase(Locale.ROOT))) return;
            if (day != null && date.isAfter(day)) return;
            if (day == null || date.isBefore(day) || (same && !exact)) {
                matches.clear();
                day = date;
                exact = same;
            }
            if (same == exact && matches.size() < limit) matches.add(candidate);
        }

        List<MatchedCalendarInstance> matches() {
            return List.copyOf(matches);
        }
    }

    static String payload(MatchedCalendarInstance match, CalendarEditLocalOperation edit) {
        if (!match.writable() || match.event().allDay() || match.eventId() < 1) return null;
        try {
            var changes = new JSONObject()
                .put("date", edit.changeDate()).put("time", edit.changeTime())
                .put("durationMinutes", edit.changeDurationMinutes())
                .put("title", edit.changeTitle()).put("location", edit.changeLocation())
                .put("description", edit.changeDescription());
            if (changes.length() == 0 || !valid(changes, CHANGE)) return null;
            String payload = new JSONObject().put("operation", "edit-draft")
                .put("eventId", Long.toString(match.eventId()))
                .put("original", AlphaHeadlessDeviceActionClient.toDayEventJson(match.event()))
                .put("changes", changes).toString();
            return payload.getBytes(StandardCharsets.UTF_8).length <= 32_768 ? payload : null;
        } catch (JSONException invalid) {
            return null;
        }
    }

    static CalendarDayEvent expected(CalendarDayEvent original, CalendarEditLocalOperation edit, ZoneId zone) {
        if (original.allDay()) return null;
        try {
            Instant begin = Instant.parse(original.startIso());
            Instant end = Instant.parse(original.endIso());
            if (!begin.isBefore(end) || begin.toEpochMilli() % 60_000 != 0 || end.toEpochMilli() % 60_000 != 0) return null;
            var before = begin.atZone(zone);
            var date = edit.changeDate() == null ? before.toLocalDate() : LocalDate.parse(edit.changeDate());
            var time = edit.changeTime() == null ? before.toLocalTime() : LocalTime.parse(edit.changeTime());
            var local = date.atTime(time);
            var offsets = zone.getRules().getValidOffsets(local);
            if (offsets.size() != 1) return null;
            var start = local.toInstant(offsets.get(0));
            var duration = edit.changeDurationMinutes() == null ? Duration.between(begin, end)
                : Duration.ofMinutes(edit.changeDurationMinutes());
            if (duration.isNegative() || duration.isZero() || duration.compareTo(Duration.ofDays(370)) > 0) return null;
            return new CalendarDayEvent(edit.changeTitle() == null ? original.title() : edit.changeTitle(),
                AlphaHeadlessDeviceActionClient.formatIsoMillisUtc(start.toEpochMilli()),
                AlphaHeadlessDeviceActionClient.formatIsoMillisUtc(start.plus(duration).toEpochMilli()), false);
        } catch (DateTimeException | ArithmeticException invalid) {
            return null;
        }
    }

    /** A failed launch cannot supply event data. Only Core's original, scoped query may establish ambiguity. */
    static CalendarEditResult afterLaunch(MatchedCalendarInstance original, CalendarDayEvent expected, ZoneId zone,
            ActionOpenReceipt reply, BooleanSupplier current, Supplier<Candidates> reread) {
        var result = confirmed(original, expected, zone, reply);
        if (reply == null || reply.switched() || reply.resultJson() != null ||
            !"CalendarAmbiguous".equals(reply.errorCode()) || expected == null || !original.writable()) return result;
        try {
            if (!current.getAsBoolean()) return result;
            var fresh = reread.get();
            if (fresh == null || !current.getAsBoolean()) return result;
            var matches = fresh.matches();
            if (!matches.contains(original) || matches.size() < 2) return result;
            var ids = new java.util.HashSet<Long>();
            var events = new ArrayList<CalendarDayEvent>(matches.size());
            for (var row : matches) {
                if (row.eventId() <= 0 || !ids.add(row.eventId())) return result;
                events.add(row.event());
            }
            return new CalendarEditResult("several", zone.getId(), List.copyOf(events), null);
        } catch (RuntimeException unavailable) {
            return result;
        }
    }

    static CalendarEditResult confirmed(MatchedCalendarInstance match, CalendarDayEvent expected, ZoneId zone,
            ActionOpenReceipt reply) {
        if (reply == null) return null;
        String clock = zone.getId();
        CalendarEditResult unknown = new CalendarEditResult("unconfirmed", clock, List.of(), null);
        if (!reply.switched()) {
            if (reply.resultJson() != null || reply.errorCode() == null) return unknown;
            return switch (reply.errorCode()) {
                case "CalendarDraftOpen" -> new CalendarEditResult("draft-open", clock, List.of(), null);
                case "CalendarReadOnly" -> new CalendarEditResult("read-only", clock, List.of(match.event()), null);
                case "CalendarNoMatch" -> new CalendarEditResult("no-match", clock, List.of(), null);
                case "CalendarPermissionRequired" -> new CalendarEditResult("permission-required", clock, List.of(), null);
                case "RouteRefused", "Unauthorized", "TooLarge" -> null;
                default -> unknown;
            };
        }
        if (reply.errorCode() != null || reply.resultJson() == null || expected == null) return unknown;
        try {
            var result = new JSONObject(reply.resultJson());
            var shown = result.optJSONObject("shown");
            if (result.length() != 4 || !"calendar".equals(result.opt("view"))
                || !"edit-draft".equals(result.opt("action")) || !Long.toString(match.eventId()).equals(result.opt("eventId"))
                || shown == null || shown.length() != 4 || !Boolean.FALSE.equals(shown.opt("allDay"))
                || !expected.title().equals(shown.opt("title")) || !expected.startIso().equals(shown.opt("start"))
                || !expected.endIso().equals(shown.opt("end"))) return unknown;
            return new CalendarEditResult("opened", clock, List.of(match.event()), expected);
        } catch (JSONException invalid) {
            return unknown;
        }
    }
}
