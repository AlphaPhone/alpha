package ai.alphacompute.ipc;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"
public record AlphaCalendarAvailability(String start, String end, String timeZone) {
    public static final String URI = "alpha://calendar/availability";

    private static final DateTimeFormatter UTC_MILLIS = new DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT);

    private static Instant timestamp(String raw) {
        Instant instant = Instant.parse(raw);
        if (raw.length() != 24 || !UTC_MILLIS.format(instant).equals(raw)) throw new DateTimeException("Expected UTC milliseconds");
        return instant;
    }

    public static AlphaCalendarAvailability parse(String payload) {
        if (payload == null) return null;
        try {
            JSONObject op = new JSONObject(payload);
            if (op.length() != 4 || !"calendar_availability".equals(op.opt("type"))
                || !(op.opt("start") instanceof String from) || !(op.opt("end") instanceof String to)
                || !(op.opt("timeZone") instanceof String zone) || !ZoneId.getAvailableZoneIds().contains(zone)) return null;
            Instant first = timestamp(from), last = timestamp(to);
            if (first.isBefore(Instant.EPOCH) || !last.isAfter(first) || Duration.between(first, last).compareTo(Duration.ofDays(7)) > 0) return null;
            return new AlphaCalendarAvailability(from, to, zone);
        } catch (DateTimeException | JSONException invalid) {
            return null;
        }
    }

    public String payload() throws JSONException {
        return new JSONObject().put("type", "calendar_availability").put("start", start).put("end", end)
            .put("timeZone", timeZone).toString();
    }

    /** Accept only the reviewed wire result, without extra fields, clipping or reordering. */
    public JSONObject checkedAnswer(String payload) {
        if (payload == null) return null;
        try {
            JSONObject result = new JSONObject(payload);
            if (result.length() != 7 || !Integer.valueOf(1).equals(result.opt("version"))
                || !"calendar_availability".equals(result.opt("kind"))
                || !(result.opt("calendarCount") instanceof Integer count) || count < 1 || count > 16
                || !(result.opt("transparentIgnored") instanceof Integer skipped) || skipped < 0 || skipped > 200) return null;
            JSONObject window = result.getJSONObject("window");
            if (window.length() != 3 || !start.equals(window.opt("start")) || !end.equals(window.opt("end"))
                || !timeZone.equals(window.opt("timeZone"))) return null;
            JSONArray busy = result.getJSONArray("busy");
            if (busy.length() > 200 || !(busy.length() == 0 ? "free" : "busy").equals(result.opt("status"))) return null;
            Instant earliest = timestamp(start), last = timestamp(end);
            for (int i = 0; i < busy.length(); i++) {
                JSONObject slot = busy.getJSONObject(i);
                if (slot.length() != 4 || !(slot.opt("start") instanceof String from)
                    || !(slot.opt("end") instanceof String to) || !(slot.opt("allDay") instanceof Boolean)
                    || !(slot.opt("tentative") instanceof Boolean)) return null;
                Instant begins = timestamp(from), ends = timestamp(to);
                if (begins.isBefore(earliest) || !ends.isAfter(begins) || ends.isAfter(last)) return null;
                earliest = begins;
            }
            return result;
        } catch (DateTimeException | JSONException invalid) {
            return null;
        }
    }
}
