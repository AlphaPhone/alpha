package ai.alphacompute.ipc;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

public final class ScheduledMessagesWire {
    public static final String MESSAGES = "ai.alphacompute.messages";
    public static final String SERVICE = "ai.alphacompute.suiteapp.SuiteScheduledMessagesReaderService";
    public static final long TIMEOUT_MS = 10_000;
    private static final long MAX_WINDOW_MS = 26 * 60 * 60 * 1000L;
    private static final int MAX_BODY_BYTES = 16_384;
    private static final Pattern POSITIVE_ROW = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Unavailable INVALID = new Unavailable(Reason.PROVIDER_UNAVAILABLE);
    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(work -> {
        Thread thread = new Thread(work, "alpha-scheduled-messages-deadline");
        thread.setDaemon(true);
        return thread;
    });

    public record Window(long startAt, long endAt) {
        public boolean valid() {
            return startAt >= 0 && endAt > startAt && endAt - startAt <= MAX_WINDOW_MS &&
                endAt <= System.currentTimeMillis();
        }

        public boolean contains(long date) {
            return date >= startAt && date < endAt;
        }
    }

    public enum Reason { SCOPE_ENDED, PERMISSION_DENIED, PROVIDER_UNAVAILABLE }
    public sealed interface Result permits Read, Unavailable {}
    public record Unavailable(Reason reason) implements Result {}
    public record Read(List<Text> texts, boolean partial) implements Result {
        public Read { texts = Collections.unmodifiableList(new ArrayList<>(texts)); }
    }
    public record Text(String id, String threadId, String kind, String direction, long date, String body,
                       int attachments) {}

    private ScheduledMessagesWire() {}

    public static boolean current(long deadline) {
        long now = SystemClock.elapsedRealtime();
        return deadline > now && deadline - now <= TIMEOUT_MS;
    }

    public static ScheduledFuture<?> expire(long deadline, Runnable work) {
        return DEADLINES.schedule(work, Math.max(0, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
    }

    public static boolean exactCaller(Context context, int uid, String expected) {
        if (uid < 0) return false;
        PackageManager packages = context.getPackageManager();
        try {
            String[] names = packages.getPackagesForUid(uid);
            return names != null && names.length == 1 && expected.equals(names[0]) &&
                packages.getApplicationInfo(expected, 0).uid == uid &&
                packages.checkSignatures(context.getPackageName(), expected) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | SecurityException unknown) {
            return false;
        }
    }

    public static int packageUid(Context context, String name) {
        try {
            return context.getPackageManager().getApplicationInfo(name, 0).uid;
        } catch (PackageManager.NameNotFoundException | SecurityException unknown) {
            return -1;
        }
    }

    public static String encode(Result result) {
        try {
            if (result instanceof Unavailable unavailable) {
                return new JSONObject().put("reason", unavailable.reason().name()).toString();
            }
            Read read = (Read) result;
            JSONArray texts = new JSONArray();
            int bytes = 64;
            boolean partial = read.partial();
            for (Text text : read.texts()) {
                JSONObject row = new JSONObject().put("id", text.id()).put("threadId", text.threadId())
                    .put("kind", text.kind()).put("direction", text.direction()).put("date", text.date())
                    .put("body", text.body()).put("attachments", text.attachments());
                bytes += row.toString().getBytes(StandardCharsets.UTF_8).length + 1;
                if (bytes > MAX_BODY_BYTES) {
                    partial = true;
                    break;
                }
                texts.put(row);
            }
            return new JSONObject().put("texts", texts).put("partial", partial).toString();
        } catch (JSONException invalid) {
            return "{\"reason\":\"PROVIDER_UNAVAILABLE\"}";
        }
    }

    public static Result decode(String encoded, Window window) {
        if (encoded == null || encoded.length() > MAX_BODY_BYTES ||
            encoded.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            return INVALID;
        }
        try {
            JSONTokener payload = new JSONTokener(encoded);
            JSONObject envelope = new JSONObject(payload);
            if (payload.nextClean() != '\0') return INVALID;
            if (envelope.length() == 1 && envelope.opt("reason") instanceof String reason) {
                return new Unavailable(Reason.valueOf(reason));
            }
            if (envelope.length() != 2 || !(envelope.opt("partial") instanceof Boolean partial) ||
                !(envelope.opt("texts") instanceof JSONArray rows)) {
                return INVALID;
            }
            List<Text> texts = new ArrayList<>(rows.length());
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row.length() != 7 || !(row.opt("id") instanceof String id) ||
                    !(row.opt("threadId") instanceof String thread) || !(row.opt("kind") instanceof String kind) ||
                    !(row.opt("direction") instanceof String direction) || !(row.opt("body") instanceof String body) ||
                    !(row.opt("attachments") instanceof Integer attachments) ||
                    !validId(thread, "thread:") || !validMessageId(id, kind) ||
                    !("INCOMING".equals(direction) || "OUTGOING".equals(direction)) ||
                    body.length() > 500 || attachments < 0) {
                    return INVALID;
                }
                Object timestamp = row.opt("date");
                long date = timestamp instanceof Integer value ? value.longValue()
                    : timestamp instanceof Long value ? value : -1;
                if (!window.contains(date)) return INVALID;
                texts.add(new Text(id, thread, kind, direction, date, body, attachments));
            }
            return new Read(texts, partial);
        } catch (JSONException | IllegalArgumentException invalid) {
            return INVALID;
        }
    }

    private static boolean validMessageId(String id, String kind) {
        return switch (kind) {
            case "SMS" -> validId(id, "sms:");
            case "MMS" -> validId(id, "mms:");
            default -> false;
        };
    }

    private static boolean validId(String id, String prefix) {
        return id.startsWith(prefix) && POSITIVE_ROW.matcher(id.substring(prefix.length())).matches();
    }
}
