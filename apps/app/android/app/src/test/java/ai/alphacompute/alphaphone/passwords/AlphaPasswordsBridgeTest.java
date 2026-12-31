// spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"
package ai.alphacompute.alphaphone.passwords;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaPasswordsBridgeTest {
    private Application app;
    private AlphaPasswordsBridge bridge;

    private record HttpResponse(int status, JSONObject json, String headers) {}

    private static final class FakeRedactorBackend implements AlphaPasswordsBridge.RedactorBackend {
        volatile String lastText;

        @Override
        public JSONObject redact(String text) throws JSONException {
            lastText = text;
            if (text.contains("vault-secret-99")) {
                return new JSONObject()
                    .put("ok", true)
                    .put("redacted", text.replace("vault-secret-99", "__ELIZA_SECRET_1__"))
                    .put("replacementCount", 1)
                    .put("matches", new JSONArray());
            }
            return new JSONObject()
                .put("ok", true)
                .put("redacted", text)
                .put("replacementCount", 0)
                .put("matches", new JSONArray());
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaPasswordsBridge.stopIfRunning();
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.stop();
            bridge = null;
        }
        AlphaPasswordsBridge.stopIfRunning();
    }

    @Test
    public void enforcesLoopbackHardeningAuthHostOriginAndRetiresCleanly() throws Exception {
        FakeRedactorBackend backend = new FakeRedactorBackend();
        AtomicBoolean live = new AtomicBoolean(true);
        bridge = new AlphaPasswordsBridge(text -> {
            JSONObject result = backend.redact(text);
            if ("retire".equals(text)) live.set(false);
            return result;
        }, live::get);
        AlphaPasswordsBridge.Session session = bridge.startSession();
        assertEquals(64, session.bearerToken().length());

        String body = new JSONObject().put("text", "use vault-secret-99 now").toString();

        HttpResponse originBlocked = sendPost(session, "/redact", body, "Origin: https://evil.example\r\n");
        assertEquals(403, originBlocked.status());
        assertEquals("ORIGIN_REFUSED", originBlocked.json().getString("code"));

        HttpResponse hostBlocked = sendRaw(
            session.port(),
            "POST /redact HTTP/1.1\r\n"
                + "Host: evil.example:" + session.port() + "\r\n"
                + "Authorization: Bearer " + session.bearerToken() + "\r\n"
                + "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n"
                + body
        );
        assertEquals(403, hostBlocked.status());
        assertEquals("HOST_REFUSED", hostBlocked.json().getString("code"));

        HttpResponse unauth = sendRaw(
            session.port(),
            "POST /redact HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + session.port() + "\r\n"
                + "Authorization: Bearer wrong\r\n"
                + "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n"
                + body
        );
        assertEquals(401, unauth.status());
        assertEquals("UNAUTHORIZED", unauth.json().getString("code"));

        HttpResponse ok = sendPost(session, "/redact", body, "");
        assertEquals(200, ok.status());
        assertEquals("use __ELIZA_SECRET_1__ now", ok.json().getString("redacted"));
        assertEquals(1, ok.json().getInt("replacementCount"));
        assertEquals("use vault-secret-99 now", backend.lastText);

        JSONArray texts = new JSONArray().put("vault-").put("secret-99").put("use vault-secret-99 now");
        while (texts.length() < 256) texts.put("");
        HttpResponse batch = sendPost(session, "/redact", new JSONObject().put("texts", texts).toString(), "");
        assertEquals(200, batch.status());
        assertTrue(batch.json().getBoolean("ok"));
        JSONArray results = batch.json().getJSONArray("results");
        assertEquals(256, results.length());
        assertEquals("vault-", results.getJSONObject(0).getString("redacted"));
        assertEquals("secret-99", results.getJSONObject(1).getString("redacted"));
        JSONObject redacted = results.getJSONObject(2);
        assertTrue(redacted.getBoolean("ok"));
        assertEquals(ok.json().getString("redacted"), redacted.getString("redacted"));
        assertEquals(1, redacted.getInt("replacementCount"));
        assertEquals(0, redacted.getJSONArray("matches").length());
        assertEquals("", results.getJSONObject(255).getString("redacted"));

        HttpResponse single = sendPost(session, "/redact", "{\"texts\":[\"one\"]}", "");
        assertEquals("one", single.json().getJSONArray("results").getJSONObject(0).getString("redacted"));
        for (String invalid : new String[] {
            "{\"texts\":[]}",
            "{\"texts\":\"vault-secret-99\"}",
            "{\"texts\":[\"vault-secret-99\",null]}",
            "{\"text\":\"vault-secret-99\",\"texts\":[\"other\"]}",
            new JSONObject().put("texts", texts.put("overflow")).toString()
        }) {
            HttpResponse rejected = sendPost(session, "/redact", invalid, "");
            assertEquals(400, rejected.status());
            assertFalse(rejected.json().toString().contains("vault-secret-99"));
            assertEquals("one", backend.lastText);
        }

        HttpResponse interrupted = sendPost(session, "/redact", "{\"texts\":[\"retire\",\"next\"]}", "");
        assertEquals(503, interrupted.status());
        assertFalse(interrupted.json().has("results"));
        assertEquals("retire", backend.lastText);
        HttpResponse retired = sendPost(session, "/redact", body, "");
        assertEquals(503, retired.status());
        assertEquals("RETIRED", retired.json().getString("code"));
    }

    @Test
    public void injectsAndRetiresLaunchEnvironment() {
        Map<String, String> env = new LinkedHashMap<>();
        AtomicBoolean live = new AtomicBoolean(true);
        assertTrue(AlphaPasswordsBridge.injectEnvironment(app, env, live::get));
        String url = env.get(AlphaPasswordsBridge.ENV_BRIDGE_URL);
        String token = env.get(AlphaPasswordsBridge.ENV_BRIDGE_TOKEN);
        assertNotNull(url);
        assertNotNull(token);
        assertTrue(url.startsWith("http://127.0.0.1:"));
        assertEquals(64, token.length());
        live.set(false);
        AlphaPasswordsBridge.retireIfStale();
        assertFalse(AlphaPasswordsBridge.injectEnvironment(app, env, live::get));
        assertTrue(env.isEmpty());
    }

    @Test
    public void reusesSocketOnKeepAliveAndClosesWhenRetired() throws Exception {
        FakeRedactorBackend backend = new FakeRedactorBackend();
        AtomicBoolean live = new AtomicBoolean(true);
        bridge = new AlphaPasswordsBridge(backend, live::get);
        AlphaPasswordsBridge.Session session = bridge.startSession();
        try (Socket socket = new Socket("127.0.0.1", session.port())) {
            socket.setSoTimeout(5_000);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();

            HttpResponse first = exchangeKeepAlive(out, in, session, new JSONObject().put("text", "plain hello").toString());
            assertEquals(200, first.status());
            assertTrue(first.headers().contains("\r\nKeep-Alive: timeout=3\r\n"));
            assertEquals("plain hello", first.json().getString("redacted"));

            JSONArray texts = new JSONArray().put("vault-secret-99").put("plain");
            HttpResponse batch = exchangeKeepAlive(out, in, session, new JSONObject().put("texts", texts).toString());
            assertEquals(200, batch.status());
            JSONArray results = batch.json().getJSONArray("results");
            assertEquals("__ELIZA_SECRET_1__", results.getJSONObject(0).getString("redacted"));
            assertEquals("plain", results.getJSONObject(1).getString("redacted"));

            HttpResponse second = exchangeKeepAlive(out, in, session, new JSONObject().put("text", "use vault-secret-99 now").toString());
            assertEquals(200, second.status());
            assertEquals("use __ELIZA_SECRET_1__ now", second.json().getString("redacted"));

            // Concurrent second connection must not starve behind idle keep-alive socket #1.
            HttpResponse concurrent = sendPost(session, "/redact", new JSONObject().put("text", "concurrent call").toString(), "");
            assertEquals(200, concurrent.status());
            assertEquals("concurrent call", concurrent.json().getString("redacted"));

            live.set(false);
            HttpResponse retired = exchangeKeepAlive(out, in, session, new JSONObject().put("text", "after retire").toString());
            assertEquals(503, retired.status());
            assertEquals("RETIRED", retired.json().getString("code"));
            assertFalse(retired.headers().contains("\r\nKeep-Alive:"));
            assertEquals(-1, in.read());
        }
    }

    @Test
    public void rejectsSmuggledHeadersDuplicateLengthAndTransferEncoding() throws Exception {
        FakeRedactorBackend backend = new FakeRedactorBackend();
        AtomicBoolean live = new AtomicBoolean(true);
        bridge = new AlphaPasswordsBridge(backend, live::get);
        AlphaPasswordsBridge.Session session = bridge.startSession();
        String body = new JSONObject().put("text", "hello").toString();

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 31; i++) {
            many.append("X-Pad-").append(i).append(": 1\r\n");
        }
        HttpResponse tooMany = sendPost(session, "/redact", body, many.toString());
        assertEquals(431, tooMany.status());
        assertEquals("TOO_MANY_HEADERS", tooMany.json().getString("code"));

        HttpResponse dupLen = sendPost(session, "/redact", body, "Content-Length: " + body.length() + "\r\n");
        assertEquals(400, dupLen.status());
        assertEquals("DUPLICATE_CONTENT_LENGTH", dupLen.json().getString("code"));

        HttpResponse te = sendPost(session, "/redact", body, "Transfer-Encoding: chunked\r\n");
        assertEquals(400, te.status());
        assertEquals("UNSUPPORTED_ENCODING", te.json().getString("code"));
    }

    private static HttpResponse exchangeKeepAlive(
        OutputStream out,
        InputStream in,
        AlphaPasswordsBridge.Session session,
        String body
    ) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String raw = "POST /redact HTTP/1.1\r\n"
            + "Host: 127.0.0.1:" + session.port() + "\r\n"
            + "Authorization: Bearer " + session.bearerToken() + "\r\n"
            + "Connection: keep-alive\r\n"
            + "Content-Length: " + bytes.length + "\r\n\r\n"
            + body;
        out.write(raw.getBytes(StandardCharsets.UTF_8));
        out.flush();
        ByteArrayOutputStream headBuf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            headBuf.write(b);
            byte[] cur = headBuf.toByteArray();
            int len = cur.length;
            if (len >= 4 && cur[len - 4] == '\r' && cur[len - 3] == '\n' && cur[len - 2] == '\r' && cur[len - 1] == '\n') {
                break;
            }
        }
        String head = headBuf.toString(StandardCharsets.US_ASCII.name());
        String[] lines = head.split("\r\n");
        int status = Integer.parseInt(lines[0].split(" ")[1]);
        int contentLength = 0;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0 && "content-length".equalsIgnoreCase(lines[i].substring(0, colon).trim())) {
                contentLength = Integer.parseInt(lines[i].substring(colon + 1).trim());
            }
        }
        byte[] respBody = new byte[contentLength];
        int offset = 0;
        while (offset < contentLength) {
            int n = in.read(respBody, offset, contentLength - offset);
            assertTrue(n > 0);
            offset += n;
        }
        return new HttpResponse(status, new JSONObject(new String(respBody, StandardCharsets.UTF_8)), head);
    }

    private static HttpResponse sendPost(
        AlphaPasswordsBridge.Session session,
        String target,
        String body,
        String extraHeaders
    ) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String raw = "POST " + target + " HTTP/1.1\r\n"
            + "Host: 127.0.0.1:" + session.port() + "\r\n"
            + "Authorization: Bearer " + session.bearerToken() + "\r\n"
            + extraHeaders
            + "Content-Length: " + bytes.length + "\r\n\r\n"
            + body;
        return sendRaw(session.port(), raw);
    }

    private static HttpResponse sendRaw(int port, String rawRequest) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5_000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4_096];
            int n;
            while ((n = in.read(chunk)) >= 0) {
                buf.write(chunk, 0, n);
            }
            String full = buf.toString(StandardCharsets.UTF_8.name());
            int sep = full.indexOf("\r\n\r\n");
            assertTrue(sep > 0);
            String head = full.substring(0, sep);
            String body = full.substring(sep + 4);
            int status = Integer.parseInt(head.split("\r\n")[0].split(" ")[1]);
            return new HttpResponse(status, new JSONObject(body), head);
        }
    }
}
