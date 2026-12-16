package ai.alphacompute.alphaphone.linux;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import android.Manifest;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.BatteryManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.util.ReflectionHelpers;

/**
 * Verifies default-off lifecycle, loopback host/origin/bearer security, non-interactive permission
 * enforcement, and live Android Core capability routes in {@link AlphaLinuxLoopbackBridge}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaLinuxLoopbackBridgeTest {
    private Application app;
    private AlphaLinuxLoopbackBridge bridge;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        setDeviceLocked(false);
        setNotificationPermission(false);
        clearActiveContext();
        clearLiveAccessibility();
        bridge = new AlphaLinuxLoopbackBridge(AlphaLinuxLoopbackBridge.androidCapabilities(app));
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.stop();
        }
        AlphaLinuxLoopbackBridge.stopIfRunning();
        clearActiveContext();
        clearLiveAccessibility();
        setDeviceLocked(false);
    }

    @Test
    public void bridgeIsDefaultOffAndRotatesBearerTokenOnLoopback() throws Exception {
        assertFalse(bridge.isRunning());
        assertEquals(0, bridge.port());
        assertNull(bridge.baseUrl());
        assertNull(bridge.bearerToken());

        int port = bridge.start();
        assertTrue(bridge.isRunning());
        assertTrue(port > 0);
        assertEquals("http://127.0.0.1:" + port, bridge.baseUrl());
        String firstToken = bridge.bearerToken();
        assertNotNull(firstToken);
        assertEquals(64, firstToken.length());

        RawHttpReply okFirst = sendRaw(port, buildRequest("GET", "/v1/version", "127.0.0.1:" + port, "Bearer " + firstToken, null, null));
        assertEquals(200, okFirst.status);
        JSONObject versionJson = new JSONObject(okFirst.body);
        assertTrue(versionJson.getBoolean("ok"));
        assertEquals("v1", versionJson.getString("apiVersion"));
        assertEquals(port, versionJson.getInt("bridgePort"));

        String rotatedToken = bridge.rotateToken();
        assertNotEquals(firstToken, rotatedToken);
        assertEquals(64, rotatedToken.length());

        RawHttpReply staleRejected = sendRaw(port, buildRequest("GET", "/v1/version", "127.0.0.1:" + port, "Bearer " + firstToken, null, null));
        assertEquals(401, staleRejected.status);
        assertEquals("UNAUTHORIZED", new JSONObject(staleRejected.body).getString("code"));

        RawHttpReply okRotated = sendRaw(port, buildRequest("GET", "/v1/version", "localhost:" + port, "Bearer " + rotatedToken, null, null));
        assertEquals(200, okRotated.status);

        bridge.stop();
        assertFalse(bridge.isRunning());
        assertEquals(0, bridge.port());
        assertNull(bridge.bearerToken());
        assertNull(bridge.baseUrl());
    }

    @Test
    public void rotatedBearerCannotReceiveAnInFlightScreenReply() throws Exception {
        bridge = new AlphaLinuxLoopbackBridge(new AlphaLinuxLoopbackBridge.HostCapabilities() {
            @Override public AlphaLinuxLoopbackBridge.HttpResponse version(int port) { throw new AssertionError(); }
            @Override public AlphaLinuxLoopbackBridge.HttpResponse battery() { throw new AssertionError(); }
            @Override public AlphaLinuxLoopbackBridge.HttpResponse share(String text, String title) { throw new AssertionError(); }
            @Override public AlphaLinuxLoopbackBridge.HttpResponse notify(String title, String body, String tag) { throw new AssertionError(); }
            @Override public AlphaLinuxLoopbackBridge.HttpResponse screen() throws org.json.JSONException {
                bridge.rotateToken();
                return AlphaLinuxLoopbackBridge.HttpResponse.ok(new JSONObject().put("snapshot", "private"));
            }
        });
        var session = bridge.startSession();
        var result = sendRaw(session.port(), buildRequest("GET", "/v1/screen", "127.0.0.1:" + session.port(),
            "Bearer " + session.bearerToken(), null, null));
        assertEquals(401, result.status);
        assertFalse(result.body.contains("private"));
    }

    @Test
    public void residentReplacementAndClockRollbackRetireScreenSnapshots() throws Exception {
        String pkg = "ai.alphacompute.os.notes";
        publishActiveContext(pkg, "notes", "/notes/42", "{}", false);
        ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "foregroundRegisteredPackage", pkg);
        ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "foregroundRegisteredView", "notes");
        assertNotNull(AlphaContextRegistryService.currentActiveContextJson());
        AlphaContextRegistryService.clearResident();
        assertNull(AlphaContextRegistryService.currentActiveContextJson());
        assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
        assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredView());
        publishActiveContext(pkg, "notes", "/notes/42", "{}", false, System.currentTimeMillis() + 60_000L);
        assertNull(AlphaContextRegistryService.currentActiveContextJson());
    }

    @Test
    public void bridgeRejectsMissingAuthOriginHeadersBadHostsAndOversizedBodies() throws Exception {
        int port = bridge.start();
        String token = bridge.bearerToken();
        String auth = "Bearer " + token;
        String host = "127.0.0.1:" + port;

        RawHttpReply noAuth = sendRaw(port, buildRequest("GET", "/v1/version", host, null, null, null));
        assertEquals(401, noAuth.status);
        assertEquals("UNAUTHORIZED", new JSONObject(noAuth.body).getString("code"));

        RawHttpReply wrongAuth = sendRaw(port, buildRequest("GET", "/v1/version", host, "Bearer " + "0".repeat(64), null, null));
        assertEquals(401, wrongAuth.status);

        RawHttpReply originPresent = sendRaw(port, buildRequest("GET", "/v1/version", host, auth, "http://127.0.0.1:" + port, null));
        assertEquals(403, originPresent.status);
        assertEquals("ORIGIN_FORBIDDEN", new JSONObject(originPresent.body).getString("code"));

        RawHttpReply emptyOrigin = sendRaw(port, buildRequest("GET", "/v1/version", host, auth, "", null));
        assertEquals(403, emptyOrigin.status);
        assertEquals("ORIGIN_FORBIDDEN", new JSONObject(emptyOrigin.body).getString("code"));

        RawHttpReply evilHost = sendRaw(port, buildRequest("GET", "/v1/version", "evil.example:" + port, auth, null, null));
        assertEquals(403, evilHost.status);
        assertEquals("INVALID_HOST", new JSONObject(evilHost.body).getString("code"));

        RawHttpReply wrongPortHost = sendRaw(port, buildRequest("GET", "/v1/version", "127.0.0.1:1", auth, null, null));
        assertEquals(403, wrongPortHost.status);
        assertEquals("INVALID_HOST", new JSONObject(wrongPortHost.body).getString("code"));

        RawHttpReply portlessHost = sendRaw(port, buildRequest("GET", "/v1/version", "127.0.0.1", auth, null, null));
        assertEquals(403, portlessHost.status);
        assertEquals("INVALID_HOST", new JSONObject(portlessHost.body).getString("code"));

        RawHttpReply portlessLocalhost = sendRaw(port, buildRequest("GET", "/v1/version", "localhost", auth, null, null));
        assertEquals(403, portlessLocalhost.status);
        assertEquals("INVALID_HOST", new JSONObject(portlessLocalhost.body).getString("code"));

        assertTrue(AlphaLinuxLoopbackBridge.isValidLoopbackHost("127.0.0.1", 80));
        assertTrue(AlphaLinuxLoopbackBridge.isValidLoopbackHost("localhost", 80));
        assertTrue(AlphaLinuxLoopbackBridge.isValidLoopbackHost("127.0.0.1:80", 80));
        assertFalse(AlphaLinuxLoopbackBridge.isValidLoopbackHost("127.0.0.1", 8080));
        assertFalse(AlphaLinuxLoopbackBridge.isValidLoopbackHost("localhost", 8080));
        assertTrue(AlphaLinuxLoopbackBridge.isValidLoopbackHost("127.0.0.1:8080", 8080));
        assertTrue(AlphaLinuxLoopbackBridge.isValidLoopbackHost("localhost:8080", 8080));
        assertFalse(AlphaLinuxLoopbackBridge.isValidLoopbackHost("127.0.0.1:8081", 8080));
        assertFalse(AlphaLinuxLoopbackBridge.isValidLoopbackHost("127.0.0.1:80", 0));

        String duplicateHostReq = "GET /v1/version HTTP/1.1\r\nHost: " + host + "\r\nHost: evil.example\r\nAuthorization: " + auth + "\r\n\r\n";
        RawHttpReply dupHost = sendRaw(port, duplicateHostReq);
        assertEquals(400, dupHost.status);

        String chunkedReq = "POST /v1/share HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: " + auth + "\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n";
        RawHttpReply chunked = sendRaw(port, chunkedReq);
        assertEquals(400, chunked.status);

        String oversizedReq = "POST /v1/share HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: " + auth + "\r\nContent-Length: 70000\r\n\r\n";
        RawHttpReply oversized = sendRaw(port, oversizedReq);
        assertEquals(413, oversized.status);
        assertEquals("PAYLOAD_TOO_LARGE", new JSONObject(oversized.body).getString("code"));

        RawHttpReply badMethod = sendRaw(port, buildRequest("DELETE", "/v1/version", host, auth, null, null));
        assertEquals(405, badMethod.status);

        RawHttpReply unknownPath = sendRaw(port, buildRequest("GET", "/v1/unknown", host, auth, null, null));
        assertEquals(404, unknownPath.status);
    }

    @Test
    public void batteryNotifyShareAndScreenEnforcePermissionsAndReturnLiveJson() throws Exception {
        Intent batteryIntent = new Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_LEVEL, 84)
            .putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
            .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_USB);
        app.sendStickyBroadcast(batteryIntent);

        int port = bridge.start();
        String auth = "Bearer " + bridge.bearerToken();
        String host = "127.0.0.1:" + port;

        RawHttpReply batteryReply = sendRaw(port, buildRequest("GET", "/v1/battery", host, auth, null, null));
        assertEquals(200, batteryReply.status);
        JSONObject batteryJson = new JSONObject(batteryReply.body);
        assertTrue(batteryJson.getBoolean("ok"));
        assertTrue(batteryJson.getBoolean("available"));
        assertEquals(84, batteryJson.getInt("batteryPercent"));
        assertTrue(batteryJson.getBoolean("charging"));
        assertTrue(batteryJson.getBoolean("plugged"));
        batteryIntent.putExtra(BatteryManager.EXTRA_LEVEL, 100)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_FULL);
        app.sendStickyBroadcast(batteryIntent);
        RawHttpReply full = sendRaw(port, buildRequest("GET", "/v1/battery", host, auth, null, null));
        assertEquals(200, full.status);
        JSONObject fullBattery = new JSONObject(full.body);
        assertEquals(100, fullBattery.getInt("batteryPercent"));
        assertTrue(fullBattery.getBoolean("charging"));

        String notifyPayload = new JSONObject().put("title", "Build complete").put("body", "Debian task finished").toString();
        RawHttpReply notifyDenied = sendRaw(port, buildRequest("POST", "/v1/notify", host, auth, null, notifyPayload));
        assertEquals(403, notifyDenied.status);
        assertEquals("PERMISSION_DENIED", new JSONObject(notifyDenied.body).getString("code"));
        NotificationManager notificationManager = app.getSystemService(NotificationManager.class);
        ShadowNotificationManager shadowNotifications = Shadows.shadowOf(notificationManager);
        assertEquals(0, shadowNotifications.size());

        setNotificationPermission(true);
        RawHttpReply notifyAllowed = sendRaw(port, buildRequest("POST", "/v1/notify", host, auth, null, notifyPayload));
        assertEquals(200, notifyAllowed.status);
        JSONObject notifyJson = new JSONObject(notifyAllowed.body);
        assertTrue(notifyJson.getBoolean("ok"));
        assertTrue(notifyJson.getBoolean("posted"));
        assertEquals(AlphaLinuxLoopbackBridge.NOTIFY_CHANNEL_ID, notifyJson.getString("channel"));
        assertEquals(1, shadowNotifications.size());

        setDeviceLocked(true);
        String sharePayload = new JSONObject().put("text", "Hello from Debian").put("title", "Note").toString();
        RawHttpReply shareLocked = sendRaw(port, buildRequest("POST", "/v1/share", host, auth, null, sharePayload));
        assertEquals(403, shareLocked.status);
        assertEquals("DEVICE_LOCKED", new JSONObject(shareLocked.body).getString("code"));

        RawHttpReply screenLocked = sendRaw(port, buildRequest("GET", "/v1/screen", host, auth, null, null));
        assertEquals(403, screenLocked.status);
        assertEquals("DEVICE_LOCKED", new JSONObject(screenLocked.body).getString("code"));

        setDeviceLocked(false);
        RawHttpReply shareOpened = sendRaw(port, buildRequest("POST", "/v1/share", host, auth, null, sharePayload));
        assertEquals(200, shareOpened.status);
        assertEquals("opened", new JSONObject(shareOpened.body).getString("status"));
        Intent started = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(started);
        assertEquals(Intent.ACTION_CHOOSER, started.getAction());
        Intent innerSend = started.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        assertNotNull(innerSend);
        assertEquals(Intent.ACTION_SEND, innerSend.getAction());
        assertEquals("Hello from Debian", innerSend.getStringExtra(Intent.EXTRA_TEXT));

        RawHttpReply screenUnavailable = sendRaw(port, buildRequest("GET", "/v1/screen", host, auth, null, null));
        assertEquals(403, screenUnavailable.status);
        assertEquals("PERMISSION_DENIED", new JSONObject(screenUnavailable.body).getString("code"));

        publishActiveContext("ai.alphacompute.os.notes", "notes", "/notes/42", "{\"title\":\"Todo\"}", false);
        RawHttpReply screenClear = sendRaw(port, buildRequest("GET", "/v1/screen", host, auth, null, null));
        assertEquals(200, screenClear.status);
        JSONObject screenClearJson = new JSONObject(screenClear.body);
        assertTrue(screenClearJson.getBoolean("ok"));
        JSONObject ctxClear = screenClearJson.getJSONObject("activeContext");
        assertEquals("notes", ctxClear.getString("view"));
        assertFalse(ctxClear.getBoolean("sensitive"));
        assertEquals("Todo", ctxClear.getJSONObject("snapshot").getString("title"));

        publishActiveContext("ai.alphacompute.os.notes", "notes", "/notes/secret", "{\"title\":\"Vault\"}", true);
        RawHttpReply screenSensitive = sendRaw(port, buildRequest("GET", "/v1/screen", host, auth, null, null));
        assertEquals(200, screenSensitive.status);
        JSONObject ctxSensitive = new JSONObject(screenSensitive.body).getJSONObject("activeContext");
        assertTrue(ctxSensitive.getBoolean("sensitive"));
        assertFalse(ctxSensitive.has("route"));
        assertFalse(ctxSensitive.has("snapshot"));

        String blockedPkg = AlphaControlPolicy.BLOCKED_PACKAGES.iterator().next();
        publishActiveContext(blockedPkg, "settings", "/security/pin", "{\"pin\":\"1234\"}", false);
        RawHttpReply screenBlocked = sendRaw(port, buildRequest("GET", "/v1/screen", host, auth, null, null));
        assertEquals(200, screenBlocked.status);
        JSONObject screenBlockedJson = new JSONObject(screenBlocked.body);
        assertTrue(screenBlockedJson.getBoolean("protectedScreen"));
        assertFalse(screenBlockedJson.has("activeContext"));

        publishActiveContext("ai.alphacompute.os.notes", "notes", "/notes/42", "{\"title\":\"Todo\"}", false);
        installLiveAccessibilityForeground(blockedPkg, "com.android.settings.ChooseLockGeneric");
        RawHttpReply screenBlockedFg = sendRaw(port, buildRequest("GET", "/v1/screen", host, auth, null, null));
        assertEquals(200, screenBlockedFg.status);
        JSONObject screenBlockedFgJson = new JSONObject(screenBlockedFg.body);
        assertTrue(screenBlockedFgJson.getBoolean("accessibilityConnected"));
        assertTrue(screenBlockedFgJson.getBoolean("protectedScreen"));
        assertTrue(screenBlockedFgJson.isNull("foregroundPackage"));
        assertTrue(screenBlockedFgJson.isNull("foregroundActivity"));
        assertFalse(screenBlockedFgJson.has("activeContext"));
    }

    @Test
    public void brokerLifecycleSeamRestrictsControlToSettingsAndServesBundledCliAsset() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertFalse(AlphaAgentBrokerService.isLinuxBridgeControlAllowed(policy, "ai.alphacompute.os.notes"));
        assertFalse(AlphaAgentBrokerService.isLinuxBridgeControlAllowed(policy, "com.evil.app"));
        assertFalse(AlphaAgentBrokerService.isLinuxBridgeControlAllowed(policy, null));
        assertTrue(AlphaAgentBrokerService.isLinuxBridgeControlAllowed(policy, "ai.alphacompute.os.settings"));

        boolean rejectedNotes = false;
        try {
            AlphaAgentBrokerService.executeLinuxBridgeCommand(app, policy, "ai.alphacompute.os.notes", "linuxBridgeStart");
        } catch (SecurityException expected) {
            rejectedNotes = true;
        }
        assertTrue(rejectedNotes);

        JSONObject rotateWhileStopped = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(app, policy, "ai.alphacompute.os.settings", "linuxBridgeRotateToken")
        );
        assertFalse(rotateWhileStopped.getBoolean("ok"));
        assertEquals("NOT_RUNNING", rotateWhileStopped.getString("code"));

        Path cliAssetsDir = Path.of("../alpha-control/src/main/assets").toAbsolutePath().normalize();
        AlphaLinuxLoopbackBridge.AssetOpener bundledCliOpener =
            name -> Files.newInputStream(cliAssetsDir.resolve(name));

        JSONObject initialStatus = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(
                app,
                policy,
                "ai.alphacompute.os.settings",
                "linuxBridgeStatus",
                bundledCliOpener
            )
        );
        assertTrue(initialStatus.getBoolean("ok"));
        assertFalse(initialStatus.getBoolean("running"));
        assertFalse(initialStatus.has("bearerToken"));
        assertEquals("alpha-cli.sh", initialStatus.getString("cliAsset"));
        assertTrue(initialStatus.getBoolean("cliAvailable"));

        JSONObject started = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(app, policy, "ai.alphacompute.os.settings", "linuxBridgeStart")
        );
        assertTrue(started.getBoolean("ok"));
        assertTrue(started.getBoolean("running"));
        int bound = started.getInt("port");
        String token = started.getString("bearerToken");
        assertTrue(bound > 0);
        assertEquals("http://127.0.0.1:" + bound, started.getString("baseUrl"));
        assertEquals(64, token.length());

        JSONObject runningStatus = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(app, policy, "ai.alphacompute.os.settings", "linuxBridgeStatus")
        );
        assertTrue(runningStatus.getBoolean("ok"));
        assertTrue(runningStatus.getBoolean("running"));
        assertEquals(bound, runningStatus.getInt("port"));
        assertFalse(runningStatus.has("bearerToken"));

        RawHttpReply liveCheck = sendRaw(bound, buildRequest("GET", "/v1/version", "127.0.0.1:" + bound, "Bearer " + token, null, null));
        assertEquals(200, liveCheck.status);

        JSONObject rotated = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(app, policy, "ai.alphacompute.os.settings", "linuxBridgeRotateToken")
        );
        assertTrue(rotated.getBoolean("ok"));
        String rotatedToken = rotated.getString("bearerToken");
        assertNotEquals(token, rotatedToken);

        RawHttpReply staleCheck = sendRaw(bound, buildRequest("GET", "/v1/version", "127.0.0.1:" + bound, "Bearer " + token, null, null));
        assertEquals(401, staleCheck.status);
        RawHttpReply rotatedCheck = sendRaw(bound, buildRequest("GET", "/v1/version", "127.0.0.1:" + bound, "Bearer " + rotatedToken, null, null));
        assertEquals(200, rotatedCheck.status);

        JSONObject cliReply = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(
                app,
                policy,
                "ai.alphacompute.os.settings",
                "linuxBridgeCliScript",
                bundledCliOpener
            )
        );
        assertTrue(cliReply.getBoolean("ok"));
        assertEquals("alpha-cli.sh", cliReply.getString("asset"));
        String expectedScript = new String(
            Files.readAllBytes(cliAssetsDir.resolve("alpha-cli.sh")),
            StandardCharsets.UTF_8
        );
        assertEquals(expectedScript, cliReply.getString("script"));

        JSONObject missingCliReply = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(
                app, policy, "ai.alphacompute.os.settings", "linuxBridgeCliScript",
                name -> { throw new IOException("Missing fixture asset: " + name); }
            )
        );
        assertFalse(missingCliReply.getBoolean("ok"));
        assertEquals("BRIDGE_IO_ERROR", missingCliReply.getString("code"));

        JSONObject stopped = new JSONObject(
            AlphaAgentBrokerService.executeLinuxBridgeCommand(app, policy, "ai.alphacompute.os.settings", "linuxBridgeStop")
        );
        assertTrue(stopped.getBoolean("ok"));
        assertFalse(stopped.getBoolean("running"));
        assertEquals(0, stopped.getInt("port"));
    }

    private void setDeviceLocked(boolean locked) {
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        if (keyguard != null) {
            Shadows.shadowOf(keyguard).setIsDeviceLocked(locked);
        }
    }

    private void setNotificationPermission(boolean granted) {
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        if (manager != null) {
            Shadows.shadowOf(manager).setNotificationsEnabled(granted);
        }
        if (granted) {
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void publishActiveContext(String pkg, String view, String route, String snapshotJson, boolean sensitive)
        throws Exception {
        publishActiveContext(pkg, view, route, snapshotJson, sensitive, System.currentTimeMillis());
    }

    private void publishActiveContext(String pkg, String view, String route, String snapshotJson, boolean sensitive, long now)
        throws Exception {
        Class<?> recordClass = Class.forName(AlphaContextRegistryService.class.getName() + "$ActiveContext");
        Object active = ReflectionHelpers.callConstructor(
            recordClass,
            ReflectionHelpers.ClassParameter.from(String.class, pkg),
            ReflectionHelpers.ClassParameter.from(String.class, view),
            ReflectionHelpers.ClassParameter.from(String.class, route),
            ReflectionHelpers.ClassParameter.from(String.class, snapshotJson),
            ReflectionHelpers.ClassParameter.from(boolean.class, sensitive),
            ReflectionHelpers.ClassParameter.from(long.class, now),
            ReflectionHelpers.ClassParameter.from(long.class, now + 60_000L)
        );
        ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", active);
    }

    private void clearActiveContext() {
        ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", null);
    }

    @SuppressWarnings("unchecked")
    private void installLiveAccessibilityForeground(String pkg, String activity) {
        AlphaAccessibilityService service = new AlphaAccessibilityService();
        ReflectionHelpers.setField(service, "activePackage", pkg);
        ReflectionHelpers.setField(service, "activeActivity", activity);
        AtomicReference<AlphaAccessibilityService> liveRef =
            (AtomicReference<AlphaAccessibilityService>) ReflectionHelpers.getStaticField(AlphaAccessibilityService.class, "LIVE");
        liveRef.set(service);
    }

    @SuppressWarnings("unchecked")
    private void clearLiveAccessibility() {
        AtomicReference<AlphaAccessibilityService> liveRef =
            (AtomicReference<AlphaAccessibilityService>) ReflectionHelpers.getStaticField(AlphaAccessibilityService.class, "LIVE");
        liveRef.set(null);
    }

    private static String buildRequest(
        String method,
        String path,
        String host,
        String authorization,
        String origin,
        String body
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        if (host != null) sb.append("Host: ").append(host).append("\r\n");
        if (authorization != null) sb.append("Authorization: ").append(authorization).append("\r\n");
        if (origin != null) sb.append("Origin: ").append(origin).append("\r\n");
        byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (body != null) {
            sb.append("Content-Type: application/json\r\n");
            sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        }
        sb.append("\r\n");
        if (body != null) sb.append(body);
        return sb.toString();
    }

    private record RawHttpReply(int status, Map<String, String> headers, String body) {}

    private static RawHttpReply sendRaw(int port, String rawRequest) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5_000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                all.write(buf, 0, n);
            }
            String text = all.toString(StandardCharsets.UTF_8);
            int split = text.indexOf("\r\n\r\n");
            assertTrue("Missing HTTP header terminator: " + text, split > 0);
            String[] headLines = text.substring(0, split).split("\r\n");
            int status = Integer.parseInt(headLines[0].split(" ")[1]);
            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < headLines.length; i++) {
                int idx = headLines[i].indexOf(':');
                if (idx > 0) {
                    headers.put(headLines[i].substring(0, idx).trim().toLowerCase(), headLines[i].substring(idx + 1).trim());
                }
            }
            return new RawHttpReply(status, headers, text.substring(split + 4));
        }
    }
}
