package ai.alphacompute.ipc;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import org.json.JSONException;
import org.json.JSONObject;

// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
public record AlphaCalendarEdit(
    String eventTitle, LocalDate eventDate, LocalTime eventTime,
    String changeTitle, LocalDate changeDate, LocalTime changeTime, Integer changeDurationMinutes,
    String changeLocation, String changeDescription, String payload
) {
    public static final String URI = "alpha://calendar/edit";

    public static AlphaCalendarEdit parse(String payload) {
        if (payload == null) return null;
        try {
            JSONObject operation = new JSONObject(payload);
            if (operation.length() != 3 || !"calendar_edit_local".equals(operation.opt("type"))) return null;
            JSONObject event = operation.getJSONObject("event");
            JSONObject change = operation.getJSONObject("change");
            if (!allowed(event, false) || !allowed(change, true) || change.length() == 0) return null;
            Integer duration = null;
            if (change.has("durationMinutes")) {
                Object raw = change.opt("durationMinutes");
                if (!(raw instanceof Number n) || !(n.doubleValue() >= 1 && n.doubleValue() <= 370 * 1440)
                    || n.doubleValue() != n.intValue()) return null;
                duration = n.intValue();
            }
            return new AlphaCalendarEdit(
                text(event, "title", 500), date(event), time(event),
                text(change, "title", 500), date(change), time(change), duration,
                text(change, "location", 2000), text(change, "description", 16000), payload
            );
        } catch (JSONException | IllegalArgumentException | DateTimeException invalid) {
            return null;
        }
    }

    private static boolean allowed(JSONObject values, boolean changes) {
        var keys = values.keys();
        while (keys.hasNext()) {
            switch (keys.next()) {
                case "title", "date", "time" -> {}
                case "location", "description", "durationMinutes" -> { if (!changes) return false; }
                default -> { return false; }
            }
        }
        return true;
    }

    private static String text(JSONObject values, String key, int max) {
        if (!values.has(key)) return null;
        if (!(values.opt(key) instanceof String text) || text.length() > max || text.contains("\0")
            || ("title".equals(key) && text.isBlank())) throw new IllegalArgumentException();
        return text;
    }

    private static LocalDate date(JSONObject values) {
        String date = text(values, "date", 10);
        if (date == null) return null;
        if (date.length() != 10) throw new IllegalArgumentException();
        return LocalDate.parse(date);
    }

    private static LocalTime time(JSONObject values) {
        String time = text(values, "time", 5);
        if (time == null) return null;
        if (time.length() != 5) throw new IllegalArgumentException();
        return LocalTime.parse(time);
    }
}
