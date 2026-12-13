package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.alphacompute.alphaphone.ipc.AlphaCalendarCompletionMailbox.History;
import ai.eliza.os.agent.AgentChannel.Response;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaCalendarCompletionMailboxTest {
    private static final Session OWNER = new Session(17L, "a".repeat(64));
    private static final String APP = "ai.alphacompute.native.assistant";
    private static final String OVERLAY = "ai.alphacompute.os.overlay";
    private static final String TEXT = "Two events match the Orchid budget meeting.";
    private static final History NEVER = path -> { throw new AssertionError("unexpected history read"); };
    private final AtomicReference<Session> current = new AtomicReference<>(OWNER);
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private File file;
    private AlphaCalendarCompletionMailbox mailbox;

    @Before public void setUp() {
        file = new File(folder.getRoot(), "calendar.db");
        mailbox = new AlphaCalendarCompletionMailbox(file, current::get);
    }

    private static JSONObject address() throws Exception {
        return new JSONObject().put("version", 1).put("conversationId", "room-A")
            .put("inReplyTo", "question-A").put("requestId", "client-A");
    }

    private static JSONObject reply() throws Exception {
        return address().put("messageId", "answer-A").put("text", TEXT);
    }

    private static JSONObject request() throws Exception {
        return address().put("ownerScope", OWNER.ownerScope()).put("epoch", OWNER.epoch());
    }

    private static JSONObject user() throws Exception {
        return new JSONObject().put("id", "question-A").put("role", "user").put("clientMessageId", "client-A")
            .put("timestamp", 10L).put("text", "Move the Orchid meeting to eleven.");
    }

    private static JSONObject agent() throws Exception {
        return new JSONObject().put("id", "answer-A").put("role", "assistant").put("text", TEXT).put("timestamp", 11L);
    }

    private static Response json(JSONObject body) {
        return new Response(200, body.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Response history(JSONObject... rows) throws Exception {
        JSONArray messages = new JSONArray();
        for (var row : rows) messages.put(row);
        return json(new JSONObject().put("messages", messages));
    }

    private boolean register(JSONObject value) throws Exception {
        return mailbox.remember(OWNER, APP, "client-A", "room-A", "question-A", json(new JSONObject().put("reply", value)));
    }

    @Test public void confirmedReplyIsRereadOnlyByItsOriginAndAckIsDurable() throws Exception {
        assertEquals(204, mailbox.pull(OWNER, APP, request().toString(), NEVER).status());
        assertTrue(register(reply()));
        assertTrue(register(reply()));
        assertFalse(register(reply().put("messageId", "different")));
        assertFalse(register(reply().put("text", "changed")));
        String stored = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        for (String hidden : List.of(TEXT, "question-A", "room-A", "client-A", OWNER.ownerScope())) {
            assertFalse(stored.contains(hidden));
        }
        mailbox = new AlphaCalendarCompletionMailbox(file, current::get);
        String get = request().toString();
        History history = path -> {
            assertEquals("/api/conversations/room-A/messages?around=answer-A", path);
            return history(user(), agent(), agent().put("id", "unrelated").put("text", "not for this chat"));
        };
        for (int read = 0; read < 2; read++) {
            Response pulled = mailbox.pull(OWNER, APP, get, history);
            assertEquals(200, pulled.status());
            var body = new JSONObject(new String(pulled.body(), StandardCharsets.UTF_8));
            assertEquals(1, body.length());
            var result = body.getJSONObject("reply");
            assertEquals(6, result.length());
            for (var fields = reply().keys(); fields.hasNext();) {
                String field = fields.next();
                assertEquals(reply().get(field), result.get(field));
            }
        }
        assertNull(mailbox.pull(OWNER, APP, request().put("ackMessageId", "other").toString(), NEVER));
        String ack = request().put("ackMessageId", "answer-A").toString();
        assertEquals(204, mailbox.pull(OWNER, APP, ack, NEVER).status());
        mailbox = new AlphaCalendarCompletionMailbox(file, current::get);
        assertTrue(register(reply()));
        assertEquals(204, mailbox.pull(OWNER, APP, ack, NEVER).status());
        assertEquals(204, mailbox.pull(OWNER, APP, get, NEVER).status());
    }

    @Test public void callerCannotIntroduceAReplyOrPullAcrossAddressBoundaries() throws Exception {
        var valid = json(new JSONObject().put("reply", reply()));
        assertFalse(mailbox.remember(OWNER, APP, "client-A", "room-A", "question-A", new Response(409, valid.body())));
        assertFalse(mailbox.remember(OWNER, "other", "client-A", "room-A", "question-A", valid));
        for (String field : List.of("requestId", "conversationId", "inReplyTo", "version", "extra")) {
            assertFalse(register(reply().put(field, "x")));
        }
        for (String id : List.of("", "question-A", "../room-B", "id?test")) assertFalse(register(reply().put("messageId", id)));
        for (String text : List.of(" ", "\0", "z".repeat(32769))) assertFalse(register(reply().put("text", text)));
        assertTrue(register(reply()));
        String get = request().toString();
        assertEquals(204, mailbox.pull(OWNER, OVERLAY, get, NEVER).status());
        assertNull(mailbox.pull(OWNER, "other", get, NEVER));
        assertNull(mailbox.pull(OWNER, APP, request().put("messageId", "answer-A").toString(), NEVER));
        assertNull(mailbox.pull(OWNER, APP, request().put("epoch", "17").toString(), NEVER));
        for (String field : List.of("requestId", "conversationId", "inReplyTo")) {
            assertEquals(204, mailbox.pull(OWNER, APP, request().put(field, "different").toString(), NEVER).status());
        }
        for (Session next : List.of(new Session(17L, "b".repeat(64)), new Session(18L, OWNER.ownerScope()))) {
            current.set(next);
            assertFalse(register(reply()));
            assertNull(mailbox.pull(OWNER, APP, get, NEVER));
            assertNull(mailbox.pull(next, APP, get, NEVER));
            var changed = request().put("ownerScope", next.ownerScope()).put("epoch", next.epoch());
            assertEquals(204, mailbox.pull(next, APP, changed.toString(), NEVER).status());
        }
    }

    @Test public void wrongHistoryOrRetirementDuringTheReadCannotDeliverAnyText() throws Exception {
        assertTrue(register(reply()));
        String get = request().toString();
        for (Response rejected : List.of(history(user(), agent().put("role", "user")), history(user(), agent().put("failureKind", "failed")),
            history(user(), agent().put("text", "different")), history(user(), agent(), agent()), history(user()),
            history(user().put("clientMessageId", "different"), agent()), history(agent()), new Response(404, null))) {
            assertNull(mailbox.pull(OWNER, APP, get, path -> rejected));
        }
        assertEquals(200, mailbox.pull(OWNER, APP, get, path ->
            path.endsWith("around=answer-A") ? history(agent()) : history(user())).status());
        assertNull(mailbox.pull(OWNER, APP, get, path -> {
            current.set(null);
            return history(user(), agent());
        }));
        current.set(OWNER);
        assertEquals(204, mailbox.pull(OWNER, APP, get, path -> {
            String ack = request().put("ackMessageId", "answer-A").toString();
            assertEquals(204, mailbox.pull(OWNER, APP, ack, NEVER).status());
            return history(user(), agent());
        }).status());
    }

    @Test public void retainedSendKeyCannotResurfaceAnAnswerToARedactedQuestion() throws Exception {
        String redacted = "[Private information removed]";
        assertFalse(register(reply().put("text", redacted)));
        assertTrue(register(reply()));
        String query = request().toString();
        assertNull(mailbox.pull(OWNER, APP, query, path -> history(user().put("text", redacted), agent())));
        assertNull(mailbox.pull(OWNER, APP, query, path ->
            path.endsWith("around=answer-A") ? history(agent()) : history(user().put("text", redacted))));
        assertNull(mailbox.pull(OWNER, APP, query, path -> history(user(), agent().put("text", redacted))));
        assertNull(mailbox.pull(OWNER, APP, query, path -> history(user(), agent().put("clientMessageId", "client-A"))));
        for (String id : List.of("question:invalid", "x".repeat(129))) {
            var envelope = json(new JSONObject().put("reply", reply().put("inReplyTo", id).put("messageId", "answer-B")));
            assertFalse(mailbox.remember(OWNER, APP, "client-A", "room-A", id, envelope));
            assertNull(mailbox.pull(OWNER, APP, request().put("inReplyTo", id).toString(), NEVER));
        }
    }

    @Test public void retentionIsBoundedWithoutEvictingAnUnacknowledgedReply() throws Exception {
        assertTrue(register(reply()));
        try (var db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            db.beginTransaction();
            try {
                for (int i = 1; i < 256; i++) {
                    db.execSQL("INSERT INTO replies(scope,caller,address,message,digest,ack)"
                        + " SELECT scope,caller,?,?,digest,? FROM replies WHERE message = 'answer-A'",
                        new Object[] { "key-" + i, "answer-" + i, System.currentTimeMillis() });
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        var next = json(new JSONObject().put("reply", reply().put("messageId", "answer-B").put("requestId", "client-B")));
        assertFalse(mailbox.remember(OWNER, APP, "client-B", "room-A", "question-A", next));
        assertTrue(register(reply()));
        assertEquals(200, mailbox.pull(OWNER, APP, request().toString(), ignored -> history(user(), agent())).status());
        try (var db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            db.execSQL("UPDATE replies SET ack = 1 WHERE message = 'answer-1'");
        }
        assertTrue(mailbox.remember(OWNER, APP, "client-B", "room-A", "question-A", next));
        assertEquals(200, mailbox.pull(OWNER, APP, request().toString(), ignored -> history(user(), agent())).status());
        assertFalse(mailbox.remember(OWNER, OVERLAY, "client-B", "room-A", "question-A", next));
        var renewed = new Session(18L, OWNER.ownerScope());
        current.set(renewed);
        assertTrue(mailbox.remember(renewed, APP, "client-B", "room-A", "question-A", next));
    }
}
