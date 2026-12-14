package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentChannel.Response;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
public final class AlphaCalendarCompletionMailbox {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,255}");
    private static final Pattern MESSAGE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,127}");
    private static final String REDACTED = "[Private information removed]";
    private static final Pattern OWNER = Pattern.compile("[a-f0-9]{64}");
    private static final Object LOCK = new Object();
    private static final Response EMPTY = new Response(204, new byte[0]);
    private static final Entry ABSENT = new Entry("", "", true);
    private static final int MAX_ENTRIES = 256;
    private static final long ACK_RETENTION_MS = 7L * 24 * 60 * 60 * 1000;
    private final File file;
    private final Supplier<Session> current;

    public interface History {
        Response get(String path) throws Exception;
    }

    private record Entry(String messageId, String digest, boolean acknowledged) {}

    private record Origin(String requestId, String conversationId, String inReplyTo) {
        boolean valid() {
            return requestId != null && !requestId.isBlank() && requestId.length() <= 128
                && requestId.equals(requestId.trim()) && !requestId.contains("\0")
                && StandardCharsets.UTF_8.newEncoder().canEncode(requestId)
                && conversationId != null && ID.matcher(conversationId).matches()
                && inReplyTo != null && MESSAGE.matcher(inReplyTo).matches();
        }

        String key(Session session, String caller) {
            return hash(new JSONArray().put(caller).put(session.ownerScope()).put(session.epoch())
                .put(conversationId).put(requestId).put(inReplyTo).toString());
        }
    }

    public AlphaCalendarCompletionMailbox(Context context) {
        this(context, () -> AlphaIpcContract.isInteractiveAndUnlocked(context) ? AlphaAgentService.servingSession(context) : null);
    }

    AlphaCalendarCompletionMailbox(Context context, Supplier<Session> current) {
        this(new File(context.getNoBackupFilesDir(), "calendar-replies.db"), current);
    }

    AlphaCalendarCompletionMailbox(File file, Supplier<Session> current) {
        this.file = file;
        this.current = current;
    }

    public static boolean allowed(String caller) {
        return "ai.alphacompute.native.assistant".equals(caller) || "ai.alphacompute.os.overlay".equals(caller);
    }

    private static boolean valid(Session session, String caller) {
        return allowed(caller) && session != null && session.epoch() > 0 && session.ownerScope() != null
            && OWNER.matcher(session.ownerScope()).matches();
    }

    public boolean remember(Session session, String caller, String requestId, String conversationId,
        String inReplyTo, Response completion) {
        var origin = new Origin(requestId, conversationId, inReplyTo);
        if (!valid(session, caller) || !origin.valid()) return false;
        try {
            var receipt = receipt(origin, completion);
            if (receipt == null) return false;
            String id = receipt.messageId();
            String digest = receipt.digest();
            String key = origin.key(session, caller);
            String scope = hash(session.ownerScope() + ":" + session.epoch());
            return Boolean.TRUE.equals(transaction(session, db -> {
                Entry saved = entry(db, key);
                if (saved != ABSENT) return id.equals(saved.messageId()) && digest.equals(saved.digest());
                db.delete("replies", "scope <> ? OR (ack > 0 AND ack < ?)",
                    new String[] { scope, Long.toString(System.currentTimeMillis() - ACK_RETENTION_MS) });
                if (DatabaseUtils.queryNumEntries(db, "replies", "caller = ?", new String[] { caller }) >= MAX_ENTRIES) return false;
                db.execSQL("INSERT INTO replies(scope,caller,address,message,digest) VALUES(?,?,?,?,?)",
                    new Object[] { scope, caller, key, id, digest });
                return true;
            }));
        } catch (Exception refused) {
            return false;
        }
    }

    Response pull(Session session, String caller, String requestJson, History history) {
        if (!valid(session, caller) || requestJson == null || requestJson.length() > 2048) return null;
        try {
            var request = new JSONObject(requestJson);
            Object epoch = request.opt("epoch");
            boolean ack = request.has("ackMessageId");
            if (request.length() != (ack ? 7 : 6) || !Integer.valueOf(1).equals(request.opt("version"))
                || !(epoch instanceof Long || epoch instanceof Integer) || ((Number) epoch).longValue() != session.epoch()
                || !session.ownerScope().equals(request.opt("ownerScope"))
                || !(request.opt("requestId") instanceof String requestId)
                || !(request.opt("conversationId") instanceof String conversationId)
                || !(request.opt("inReplyTo") instanceof String inReplyTo)) return null;
            var origin = new Origin(requestId, conversationId, inReplyTo);
            if (!origin.valid()) return null;
            if (!file.exists()) return !ack && session.equals(current.get()) ? EMPTY : null;
            String key = origin.key(session, caller);
            Entry saved = transaction(session, db -> {
                Entry row = entry(db, key);
                if (!ack) return row;
                if (row == ABSENT || !row.messageId().equals(request.opt("ackMessageId"))) return null;
                if (!row.acknowledged()) db.execSQL("UPDATE replies SET ack = ? WHERE address = ?",
                    new Object[] { System.currentTimeMillis(), key });
                return ABSENT;
            });
            if (saved == null) return null;
            if (saved.acknowledged()) return EMPTY;
            String text = verifiedText(origin, saved, null, path -> session.equals(current.get()) ? history.get(path) : null);
            if (text == null) return null;
            var reply = new JSONObject().put("version", 1).put("requestId", requestId)
                .put("conversationId", conversationId).put("inReplyTo", inReplyTo)
                .put("messageId", saved.messageId()).put("text", text);
            byte[] bytes = new JSONObject().put("reply", reply).toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > AlphaIpcContract.INLINE_BODY_LIMIT_BYTES) return null;
            Entry live = transaction(session, db -> entry(db, key));
            if (live == null || live == ABSENT) return null;
            if (live.acknowledged()) return EMPTY;
            return saved.equals(live) ? new Response(200, bytes) : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception refused) {
            return null;
        }
    }

    public static String questionDigest(String question) {
        return hash(question);
    }

    public static String residentAnswer(String requestId, String conversationId, String inReplyTo,
        String questionDigest, Response completion, History history) throws Exception {
        var origin = new Origin(requestId, conversationId, inReplyTo);
        if (!origin.valid() || questionDigest == null || questionDigest.isBlank()) return null;
        var saved = receipt(origin, completion);
        return saved == null ? null : verifiedText(origin, saved, questionDigest, history);
    }

    private static Entry receipt(Origin origin, Response completion) throws Exception {
        var envelope = decode(completion, AlphaIpcContract.INLINE_BODY_LIMIT_BYTES);
        if (envelope == null || envelope.length() != 1) return null;
        var reply = envelope.getJSONObject("reply");
        if (reply.length() != 6 || !Integer.valueOf(1).equals(reply.opt("version"))
            || !origin.requestId().equals(reply.opt("requestId")) || !origin.conversationId().equals(reply.opt("conversationId"))
            || !origin.inReplyTo().equals(reply.opt("inReplyTo")) || !(reply.opt("messageId") instanceof String id)
            || !MESSAGE.matcher(id).matches() || origin.inReplyTo().equals(id) || !(reply.opt("text") instanceof String text)
            || REDACTED.equals(text) || text.isBlank() || text.length() > 32768 || text.contains("\0") || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) return null;
        return new Entry(id, hash(text), false);
    }

    private static String verifiedText(Origin origin, Entry saved, String questionDigest, History history) throws Exception {
        String path = "/api/conversations/" + origin.conversationId() + "/messages?around=";
        JSONArray messages = around(history, path + saved.messageId());
        JSONObject answer = row(messages, saved.messageId());
        if (answer == null || !"assistant".equals(answer.opt("role")) || answer.has("clientMessageId") || answer.has("failureKind")
            || answer.has("abortCause") || answer.has("stopReason") || answer.has("cloudCode") || answer.has("untold")
            || !(answer.opt("text") instanceof String text) || REDACTED.equals(text)
            || !StandardCharsets.UTF_8.newEncoder().canEncode(text) || !saved.digest().equals(hash(text))) return null;
        JSONObject user = row(messages, origin.inReplyTo());
        if (user == null) user = row(around(history, path + origin.inReplyTo()), origin.inReplyTo());
        if (user == null || !"user".equals(user.opt("role")) || !origin.requestId().equals(user.opt("clientMessageId"))
            || !(user.opt("text") instanceof String prompt) || prompt.isBlank() || REDACTED.equals(prompt)) return null;
        return questionDigest == null || questionDigest.equals(hash(prompt)) ? text : null;
    }

    private static JSONObject decode(Response response, int max) throws Exception {
        if (response == null || response.status() != 200 || response.body() == null || response.body().length > max) return null;
        return new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response.body())).toString());
    }

    private static JSONArray around(History history, String path) throws Exception {
        JSONObject page = decode(history.get(path), AlphaIpcContract.MAX_PFD_BODY_BYTES);
        if (page == null || page.length() != 1) throw new IllegalArgumentException();
        JSONArray rows = page.getJSONArray("messages");
        if (rows.length() > 201) throw new IllegalArgumentException();
        return rows;
    }

    private static JSONObject row(JSONArray rows, String id) throws Exception {
        JSONObject found = null;
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            if (!id.equals(row.opt("id"))) continue;
            if (found != null) throw new IllegalArgumentException();
            found = row;
        }
        return found;
    }

    private static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Entry entry(SQLiteDatabase db, String key) {
        try (var cursor = db.rawQuery("SELECT message,digest,ack FROM replies WHERE address = ?", new String[] { key })) {
            return cursor.moveToFirst() ? new Entry(cursor.getString(0), cursor.getString(1), cursor.getLong(2) != 0) : ABSENT;
        }
    }

    private <T> T transaction(Session session, Function<SQLiteDatabase, T> action) {
        synchronized (LOCK) {
            if (!session.equals(current.get())) return null;
            try (var db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                db.execSQL("CREATE TABLE IF NOT EXISTS replies(scope TEXT NOT NULL,caller TEXT NOT NULL,"
                    + "address TEXT PRIMARY KEY,message TEXT UNIQUE NOT NULL,digest TEXT NOT NULL,ack INTEGER NOT NULL DEFAULT 0)");
                db.beginTransaction();
                try {
                    T result = action.apply(db);
                    if (result == null || !session.equals(current.get())) return null;
                    db.setTransactionSuccessful();
                    return result;
                } finally {
                    db.endTransaction();
                }
            }
        }
    }
}
