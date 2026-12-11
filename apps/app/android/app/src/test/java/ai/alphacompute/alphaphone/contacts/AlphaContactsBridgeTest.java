package ai.alphacompute.alphaphone.contacts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.ContactsContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaContactsBridgeTest {
    private Application app;
    private AlphaContactsBridge bridge;

    private record HttpResponse(int status, JSONObject json) {}

    public static final class FakeContactsProvider extends ContentProvider {
        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
            if (ContactsContract.Contacts.CONTENT_URI.equals(uri)) {
                MatrixCursor c = new MatrixCursor(new String[] {
                    ContactsContract.Contacts._ID,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    ContactsContract.Contacts.STARRED,
                });
                c.addRow(new Object[] { "10", "Jordan Bradshaw", 0 });
                c.addRow(new Object[] { "20", "Shaw Walters", 1 });
                return c;
            }
            if (ContactsContract.CommonDataKinds.Phone.CONTENT_URI.equals(uri)) {
                MatrixCursor c = new MatrixCursor(new String[] {
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                });
                c.addRow(new Object[] { "10", "+1 415 555 0100", ContactsContract.CommonDataKinds.Phone.TYPE_WORK, "" });
                c.addRow(new Object[] { "20", "+1 415 555 0199", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "" });
                c.addRow(new Object[] { "20", "(415) 555-0199", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "" });
                return c;
            }
            if (ContactsContract.CommonDataKinds.Email.CONTENT_URI.equals(uri)) {
                MatrixCursor c = new MatrixCursor(new String[] {
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                    ContactsContract.CommonDataKinds.Email.TYPE,
                    ContactsContract.CommonDataKinds.Email.LABEL,
                });
                c.addRow(new Object[] { "10", "jordan@example.com", ContactsContract.CommonDataKinds.Email.TYPE_WORK, "" });
                c.addRow(new Object[] { "20", "shaw@example.com", ContactsContract.CommonDataKinds.Email.TYPE_WORK, "" });
                c.addRow(new Object[] { "20", "SHAW@EXAMPLE.COM", ContactsContract.CommonDataKinds.Email.TYPE_WORK, "" });
                return c;
            }
            if (ContactsContract.Data.CONTENT_URI.equals(uri)) {
                MatrixCursor c = new MatrixCursor(new String[] {
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Organization.COMPANY,
                    ContactsContract.CommonDataKinds.Organization.TITLE,
                });
                c.addRow(new Object[] { "20", "Eliza Research", "Founder" });
                return c;
            }
            return new MatrixCursor(projection == null ? new String[0] : projection);
        }

        @Override
        public String getType(Uri uri) {
            return null;
        }

        @Override
        public Uri insert(Uri uri, ContentValues values) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeContactsBackend implements AlphaContactsBridge.ContactsBackend {
        boolean permissionGranted = true;
        String lastQuery;
        int lastLimit;

        @Override
        public JSONObject status() throws JSONException {
            return new JSONObject()
                .put("ok", true)
                .put("available", true)
                .put("permissionGranted", permissionGranted);
        }

        @Override
        public JSONObject search(String query, int limit) throws AlphaContactsBridge.BridgeException, JSONException {
            if (!permissionGranted) {
                throw new AlphaContactsBridge.BridgeException(
                    403,
                    "Forbidden",
                    "PERMISSION_DENIED",
                    "READ_CONTACTS permission is not granted."
                );
            }
            lastQuery = query;
            lastLimit = limit;
            JSONArray contacts = new JSONArray()
                .put(
                    new JSONObject()
                        .put("id", "sys-1")
                        .put("displayName", "Shaw Walters")
                        .put("phones", new JSONArray().put(new JSONObject().put("number", "+1 415 555 0199").put("label", "Mobile")))
                        .put("emails", new JSONArray().put(new JSONObject().put("address", "shaw@example.com").put("label", "Work")))
                        .put("company", "Eliza Research")
                        .put("jobTitle", "Founder")
                        .put("isFavorite", true)
                );
            return new JSONObject()
                .put("ok", true)
                .put("query", query)
                .put("totalScanned", 12)
                .put("contacts", contacts);
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaContactsBridge.stopIfRunning();
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.stop();
            bridge = null;
        }
        AlphaContactsBridge.stopIfRunning();
    }

    @Test
    public void enforcesLoopbackHardeningAuthHostOriginAndGetOnly() throws Exception {
        FakeContactsBackend backend = new FakeContactsBackend();
        bridge = new AlphaContactsBridge(backend);
        AlphaContactsBridge.Session session = bridge.startSession();
        assertTrue(bridge.isRunning());
        assertEquals(64, session.bearerToken().length());

        HttpResponse originBlocked = sendRaw(
            session.port(),
            "GET /status HTTP/1.1\r\n" +
            "Host: 127.0.0.1:" + session.port() + "\r\n" +
            "Authorization: Bearer " + session.bearerToken() + "\r\n" +
            "Origin: https://evil.example\r\n\r\n"
        );
        assertEquals(403, originBlocked.status());
        assertEquals("ORIGIN_FORBIDDEN", originBlocked.json().getString("code"));

        HttpResponse hostBlocked = sendRaw(
            session.port(),
            "GET /status HTTP/1.1\r\n" +
            "Host: evil.example:" + session.port() + "\r\n" +
            "Authorization: Bearer " + session.bearerToken() + "\r\n\r\n"
        );
        assertEquals(403, hostBlocked.status());
        assertEquals("INVALID_HOST", hostBlocked.json().getString("code"));

        HttpResponse unauth = sendRaw(
            session.port(),
            "GET /status HTTP/1.1\r\n" +
            "Host: 127.0.0.1:" + session.port() + "\r\n" +
            "Authorization: Bearer wrong-token\r\n\r\n"
        );
        assertEquals(401, unauth.status());
        assertEquals("UNAUTHORIZED", unauth.json().getString("code"));

        HttpResponse postBlocked = sendRaw(
            session.port(),
            "POST /search?q=Shaw HTTP/1.1\r\n" +
            "Host: 127.0.0.1:" + session.port() + "\r\n" +
            "Authorization: Bearer " + session.bearerToken() + "\r\n" +
            "Content-Length: 0\r\n\r\n"
        );
        assertEquals(405, postBlocked.status());
        assertEquals("METHOD_NOT_ALLOWED", postBlocked.json().getString("code"));

        HttpResponse missingQuery = sendGet(session, "/search");
        assertEquals(400, missingQuery.status());
        assertEquals("INVALID_ARGUMENT", missingQuery.json().getString("code"));

        HttpResponse notFound = sendGet(session, "/unknown");
        assertEquals(404, notFound.status());
        assertEquals("NOT_FOUND", notFound.json().getString("code"));
    }

    @Test
    public void servesStatusAndSearchAndPropagatesPermissionDenied() throws Exception {
        FakeContactsBackend backend = new FakeContactsBackend();
        bridge = new AlphaContactsBridge(backend);
        AlphaContactsBridge.Session session = bridge.startSession();

        HttpResponse status = sendGet(session, "/status");
        assertEquals(200, status.status());
        assertTrue(status.json().getBoolean("ok"));
        assertTrue(status.json().getBoolean("permissionGranted"));

        String encoded = URLEncoder.encode("Shaw Walters", StandardCharsets.UTF_8.name());
        HttpResponse search = sendGet(session, "/search?q=" + encoded + "&limit=15");
        assertEquals(200, search.status());
        assertEquals("Shaw Walters", backend.lastQuery);
        assertEquals(15, backend.lastLimit);
        JSONArray contacts = search.json().getJSONArray("contacts");
        assertEquals(1, contacts.length());
        assertEquals("Shaw Walters", contacts.getJSONObject(0).getString("displayName"));

        backend.permissionGranted = false;
        HttpResponse denied = sendGet(session, "/search?q=Shaw");
        assertEquals(403, denied.status());
        assertEquals("PERMISSION_DENIED", denied.json().getString("code"));
    }

    @Test
    public void androidBackendFailsClosedWithoutReadContactsPermissionAndInjectsEnv() throws Exception {
        Map<String, String> env = new LinkedHashMap<>();
        assertTrue(AlphaContactsBridge.injectEnvironment(app, env, () -> true));
        String url = env.get(AlphaContactsBridge.ENV_BRIDGE_URL);
        String token = env.get(AlphaContactsBridge.ENV_BRIDGE_TOKEN);
        assertNotNull(url);
        assertNotNull(token);
        assertTrue(url.startsWith("http://127.0.0.1:"));
        int port = Integer.parseInt(url.substring("http://127.0.0.1:".length()));
        AlphaContactsBridge.Session session = new AlphaContactsBridge.Session(port, url, token);

        HttpResponse status = sendGet(session, "/status");
        assertEquals(200, status.status());
        assertTrue(status.json().getBoolean("available"));
        assertFalse(status.json().getBoolean("permissionGranted"));

        HttpResponse search = sendGet(session, "/search?q=Shaw");
        assertEquals(403, search.status());
        assertEquals("PERMISSION_DENIED", search.json().getString("code"));

        var live = new AtomicBoolean(true);
        assertTrue(AlphaContactsBridge.injectEnvironment(app, env, live::get));
        assertFalse(token.equals(env.get(AlphaContactsBridge.ENV_BRIDGE_TOKEN)));
        live.set(false);
        AlphaContactsBridge.retireIfStale();
        assertFalse(AlphaContactsBridge.injectEnvironment(app, env, live::get));
        assertTrue(env.isEmpty());
    }

    @Test
    public void retiredLaunchCannotReadOrReceiveContactResults() throws Exception {
        var backend = new FakeContactsBackend();
        var checks = new AtomicInteger();
        bridge = new AlphaContactsBridge(backend, () -> checks.incrementAndGet() == 1);
        var session = bridge.startSession();
        var late = sendGet(session, "/search?q=Shaw");
        assertEquals("Shaw", backend.lastQuery);
        assertEquals(401, late.status());
        assertEquals("SESSION_RETIRED", late.json().getString("code"));
        assertFalse(late.json().has("contacts"));
        assertEquals(401, sendGet(session, "/search?q=Other").status());
        assertEquals("Shaw", backend.lastQuery);
    }

    @Test
    public void androidBackendQueriesContactsContractRanksWholeWordAheadOfSubstringAndDeduplicatesPhones() throws Exception {
        ProviderInfo info = new ProviderInfo();
        info.authority = ContactsContract.AUTHORITY;
        Robolectric.buildContentProvider(FakeContactsProvider.class).create(info);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);

        Map<String, String> env = new LinkedHashMap<>();
        assertTrue(AlphaContactsBridge.injectEnvironment(app, env, () -> true));
        String url = env.get(AlphaContactsBridge.ENV_BRIDGE_URL);
        String token = env.get(AlphaContactsBridge.ENV_BRIDGE_TOKEN);
        assertNotNull(url);
        assertNotNull(token);
        int port = Integer.parseInt(url.substring("http://127.0.0.1:".length()));
        AlphaContactsBridge.Session session = new AlphaContactsBridge.Session(port, url, token);

        HttpResponse status = sendGet(session, "/status");
        assertEquals(200, status.status());
        assertTrue(status.json().getBoolean("permissionGranted"));

        HttpResponse topOne = sendGet(session, "/search?q=Shaw&limit=1");
        assertEquals(200, topOne.status());
        JSONArray contacts = topOne.json().getJSONArray("contacts");
        assertEquals(1, contacts.length());
        JSONObject shaw = contacts.getJSONObject(0);
        assertEquals("sys-20", shaw.getString("id"));
        assertEquals("Shaw Walters", shaw.getString("displayName"));
        assertEquals(1, shaw.getJSONArray("phones").length());
        assertEquals("+1 415 555 0199", shaw.getJSONArray("phones").getJSONObject(0).getString("number"));
        assertEquals("Mobile", shaw.getJSONArray("phones").getJSONObject(0).getString("label"));
        assertEquals(1, shaw.getJSONArray("emails").length());
        assertEquals("shaw@example.com", shaw.getJSONArray("emails").getJSONObject(0).getString("address"));
        assertEquals("Eliza Research", shaw.getString("company"));
        assertEquals("Founder", shaw.getString("jobTitle"));
        assertTrue(shaw.getBoolean("isFavorite"));

        HttpResponse fullWidth = sendGet(session, "/search?q=%EF%BC%B3%EF%BD%88%EF%BD%81%EF%BD%97&limit=1");
        assertEquals(200, fullWidth.status());
        assertEquals("sys-20", fullWidth.json().getJSONArray("contacts").getJSONObject(0).getString("id"));

        HttpResponse byDigits = sendGet(session, "/search?q=4155550199&limit=5");
        assertEquals(200, byDigits.status());
        JSONArray digitContacts = byDigits.json().getJSONArray("contacts");
        assertEquals(1, digitContacts.length());
        assertEquals("Shaw Walters", digitContacts.getJSONObject(0).getString("displayName"));
    }

    private static HttpResponse sendGet(AlphaContactsBridge.Session session, String target) throws Exception {
        String raw =
            "GET " + target + " HTTP/1.1\r\n" +
            "Host: 127.0.0.1:" + session.port() + "\r\n" +
            "Authorization: Bearer " + session.bearerToken() + "\r\n\r\n";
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
            String statusLine = head.split("\r\n")[0];
            int status = Integer.parseInt(statusLine.split(" ")[1]);
            return new HttpResponse(status, new JSONObject(body));
        } catch (IOException error) {
            throw error;
        }
    }
}
