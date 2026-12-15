package ai.alphacompute.ipc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

// spec/app/calendar/sharing.md, "An event the owner named with nothing open is the one event Calendar shows under that title, opened before it is changed or deleted"
public record AlphaCalendarDelete(String name, LocalDate date, LocalTime time, String payload) {
    public static final String URI = "alpha://calendar/delete";

    private static final int MAX_NAME_CHARS = 256;
    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$");
    private static final Pattern REVISION = Pattern.compile("^[a-f0-9]{64}$");

    public static AlphaCalendarDelete parse(String payload) {
        if (payload == null) return null;
        try {
            JSONObject op = new JSONObject(payload);
            if (!"calendar_named".equals(op.opt("type")) || !"delete".equals(op.opt("action"))) return null;
            for (var keys = op.keys(); keys.hasNext();) {
                switch (keys.next()) {
                    case "type", "action", "name", "date", "time" -> {}
                    default -> { return null; }
                }
            }
            if (!(op.opt("name") instanceof String rawName) || rawName.isBlank()
                || rawName.length() > MAX_NAME_CHARS || rawName.contains("\0")) return null;
            LocalDate parsedDate = null;
            if (op.has("date")) {
                if (!(op.opt("date") instanceof String rawDate) || rawDate.length() != 10 || rawDate.contains("\0")) {
                    return null;
                }
                parsedDate = LocalDate.parse(rawDate);
            }
            LocalTime parsedTime = null;
            if (op.has("time")) {
                if (!(op.opt("time") instanceof String rawTime) || rawTime.length() != 5 || rawTime.contains("\0")) {
                    return null;
                }
                parsedTime = LocalTime.parse(rawTime);
            }
            JSONObject canonical = new JSONObject()
                .put("type", "calendar_named")
                .put("action", "delete")
                .put("name", rawName);
            if (parsedDate != null) canonical.put("date", parsedDate.toString());
            if (parsedTime != null) {
                canonical.put("time", String.format(Locale.ROOT, "%02d:%02d", parsedTime.getHour(), parsedTime.getMinute()));
            }
            return new AlphaCalendarDelete(rawName, parsedDate, parsedTime, canonical.toString());
        } catch (JSONException | DateTimeException invalid) {
            return null;
        }
    }

    public String noMatchResult() {
        try {
            return new JSONObject()
                .put("version", 1)
                .put("kind", "calendar_named")
                .put("action", "delete")
                .put("name", name)
                .put("basis", "no-match")
                .toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public String ownerChosenResult(String sourceId, String sourceRevision, String eventId, String revision) {
        if (!isValidIdentifier(sourceId) || !isValidRevision(sourceRevision)
            || !isValidIdentifier(eventId) || !isValidRevision(revision)) {
            return null;
        }
        try {
            JSONObject target = new JSONObject()
                .put("sourceId", sourceId)
                .put("sourceRevision", sourceRevision)
                .put("eventId", eventId)
                .put("revision", revision);
            JSONObject operation = new JSONObject()
                .put("type", "calendar_delete")
                .put("target", target);
            JSONObject record = new JSONObject()
                .put("version", 1)
                .put("kind", "calendar_delete")
                .put("sourceId", sourceId)
                .put("eventId", eventId)
                .put("revision", revision);
            return new JSONObject()
                .put("version", 1)
                .put("kind", "calendar_named")
                .put("action", "delete")
                .put("name", name)
                .put("basis", "owner-chosen")
                .put("operation", operation)
                .put("record", record)
                .toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Validates a CalendarNamedResult wire receipt matching this delete request. */
    public JSONObject checkedResult(String resultJson) {
        if (resultJson == null) return null;
        try {
            JSONObject result = new JSONObject(resultJson);
            if (!Integer.valueOf(1).equals(result.opt("version"))
                || !"calendar_named".equals(result.opt("kind"))
                || !"delete".equals(result.opt("action"))
                || !name.equals(result.opt("name"))
                || !(result.opt("basis") instanceof String basis)) {
                return null;
            }
            if ("no-match".equals(basis)) {
                return result.length() == 5 ? result : null;
            }
            if (!"owner-chosen".equals(basis) || result.length() != 7) return null;
            JSONObject operation = result.optJSONObject("operation");
            JSONObject record = result.optJSONObject("record");
            if (operation == null || record == null || operation.length() != 2 || record.length() != 5) return null;
            if (!"calendar_delete".equals(operation.opt("type"))) return null;
            JSONObject target = operation.optJSONObject("target");
            if (target == null || target.length() != 4) return null;
            if (!(target.opt("sourceId") instanceof String sourceId) || !isValidIdentifier(sourceId)
                || !(target.opt("sourceRevision") instanceof String sourceRevision) || !isValidRevision(sourceRevision)
                || !(target.opt("eventId") instanceof String eventId) || !isValidIdentifier(eventId)
                || !(target.opt("revision") instanceof String revision) || !isValidRevision(revision)) {
                return null;
            }
            if (!Integer.valueOf(1).equals(record.opt("version"))
                || !"calendar_delete".equals(record.opt("kind"))
                || !sourceId.equals(record.opt("sourceId"))
                || !eventId.equals(record.opt("eventId"))
                || !revision.equals(record.opt("revision"))) {
                return null;
            }
            return result;
        } catch (JSONException invalid) {
            return null;
        }
    }

    public static boolean isValidIdentifier(String value) {
        return value != null && IDENTIFIER.matcher(value).matches();
    }

    public static boolean isValidRevision(String value) {
        return value != null && REVISION.matcher(value).matches();
    }

    public static String safeIdentifier(String prefix, String raw) {
        if (raw != null && isValidIdentifier(raw)) return raw;
        String safePrefix = (prefix != null && IDENTIFIER.matcher(prefix).matches()) ? prefix : "id";
        String digest = sha256Hex(raw == null ? "" : raw).substring(0, 32);
        String candidate = safePrefix + ":" + digest;
        return candidate.length() <= 128 ? candidate : candidate.substring(0, 128);
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
