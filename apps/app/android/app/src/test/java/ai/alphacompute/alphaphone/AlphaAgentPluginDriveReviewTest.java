package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlertDialog;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.Looper;
import android.os.PowerManager;
import android.view.WindowManager;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.LaunchFrame;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowKeyguardManager;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentPluginDriveReviewTest {
    private static final String CONV_ID = "11111111-2222-4333-8444-555555555555";
    private static final String ROOM_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
    private static final String SPOOFED_TURN = "99999999-8888-4777-8666-555555555555";
    private static final String STREAM_PATH = "/api/conversations/" + CONV_ID + "/messages/stream";
    private static final String UNARY_PATH = "/api/conversations/" + CONV_ID + "/messages";
    private static final String DRIVE_REVIEW_PATH = "/api/alpha-runtime/drive-review";

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        KeyguardManager km = app.getSystemService(KeyguardManager.class);
        if (km != null) {
            ShadowKeyguardManager shadowKm = Shadows.shadowOf(km);
            shadowKm.setIsDeviceLocked(false);
            shadowKm.setInRestrictedInputMode(false);
        }
        PowerManager pm = app.getSystemService(PowerManager.class);
        if (pm != null) {
            Shadows.shadowOf(pm).setIsInteractive(true);
        }
    }

    private static final class HostedPlugin {
        final List<JSObject> streamDataEvents = new CopyOnWriteArrayList<>();
        final List<JSObject> streamEndEvents = new CopyOnWriteArrayList<>();
        final AlphaAgentPlugin plugin;

        HostedPlugin(Context context, AppCompatActivity activity) {
            this.plugin = new AlphaAgentPlugin(() -> context, () -> activity, (eventName, data) -> {
                if ("streamData".equals(eventName)) streamDataEvents.add(data);
                else if ("streamEnd".equals(eventName)) streamEndEvents.add(data);
            });
        }
    }

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(digest.length * 2);
        for (byte b : digest) out.append(String.format("%02x", b));
        return out.toString();
    }

    private static final class RecordingSocketClient {
        final List<JSONObject> requests = new CopyOnWriteArrayList<>();
        final CountDownLatch streamStarted = new CountDownLatch(1);
        final CountDownLatch prepareCalled = new CountDownLatch(1);
        final CountDownLatch decideCalled = new CountDownLatch(1);
        final CountDownLatch releaseStream = new CountDownLatch(1);
        final AtomicReference<JSONObject> streamBody = new AtomicReference<>();
        final AtomicReference<JSONObject> prepareBody = new AtomicReference<>();
        final AtomicReference<JSONObject> decideBody = new AtomicReference<>();
        volatile String cardAction = "DRIVE_LIST_FILES";
        volatile boolean includeDriveStep = true;
        volatile boolean failConversationsListing = false;
        volatile int conversationsLookupCount = 0;
        volatile int conversationsListSize = 1;
        volatile int targetConversationIndex = 0;

        AgentSocketClient client() {
            return new AgentSocketClient(socket -> {
                ByteArrayOutputStream written = new ByteArrayOutputStream();
                return new AgentSocketClient.Link() {
                    private volatile ByteArrayInputStream replyStream;

                    @Override public OutputStream output() {
                        return new OutputStream() {
                            @Override public void write(int b) {
                                written.write(b);
                                if (b == '\n') prepareReply();
                            }

                            @Override public void write(byte[] b, int off, int len) {
                                written.write(b, off, len);
                                for (int i = off; i < off + len; i++) {
                                    if (b[i] == '\n') {
                                        prepareReply();
                                        break;
                                    }
                                }
                            }
                        };
                    }

                    private void prepareReply() {
                        if (replyStream != null) return;
                        try {
                            String line = written.toString(StandardCharsets.UTF_8).trim();
                            JSONObject frame = new JSONObject(line);
                            String frameId = frame.getString("id");
                            JSONObject payload = frame.getJSONObject("payload");
                            requests.add(payload);
                            String path = payload.optString("path", "");
                            JSONObject parsedBody = decodeBody(payload);
                            StringBuilder ndjson = new StringBuilder();
                            if ("/api/conversations".equals(path)) {
                                String method = payload.optString("method", "GET");
                                if ("POST".equalsIgnoreCase(method)) {
                                    JSONObject created = new JSONObject().put("conversation",
                                        new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID));
                                    ndjson.append(unaryOk(frameId, 201, created.toString())).append('\n');
                                } else {
                                    conversationsLookupCount++;
                                    if (failConversationsListing) {
                                        ndjson.append(unaryOk(frameId, 500, "{\"error\":\"unavailable\"}")).append('\n');
                                    } else {
                                        JSONArray conversations = new JSONArray();
                                        int total = Math.max(1, conversationsListSize);
                                        int targetIdx = Math.max(0, Math.min(total - 1, targetConversationIndex));
                                        for (int i = 0; i < total; i++) {
                                            if (i == targetIdx) {
                                                conversations.put(new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID));
                                            } else {
                                                conversations.put(new JSONObject()
                                                    .put("id", String.format("00000000-0000-4000-8000-%012d", i + 1))
                                                    .put("roomId", String.format("aaaaaaaa-0000-4000-8000-%012d", i + 1)));
                                            }
                                        }
                                        JSONObject list = new JSONObject().put("conversations", conversations);
                                        ndjson.append(unaryOk(frameId, 200, list.toString())).append('\n');
                                    }
                                }
                            } else if (DRIVE_REVIEW_PATH.equals(path)) {
                                String phase = parsedBody.optString("phase", "");
                                if ("prepare".equals(phase)) {
                                    prepareBody.set(parsedBody);
                                    JSONObject card = new JSONObject()
                                        .put("id", UUID.randomUUID().toString())
                                        .put("turn", parsedBody.getString("turn"))
                                        .put("room", parsedBody.getString("room"))
                                        .put("action", parsedBody.getString("action"))
                                        .put("account", "owner@example.test")
                                        .put("expiresAt", System.currentTimeMillis() + 45_000L)
                                        .put("parameters", new JSONObject().put("accountId", "conn-1"));
                                    String rawCard = card.toString();
                                    String digest = sha256Hex(rawCard);
                                    JSONObject resp = new JSONObject().put("card", rawCard).put("digest", digest);
                                    ndjson.append(unaryOk(frameId, 200, resp.toString())).append('\n');
                                    prepareCalled.countDown();
                                } else if ("decide".equals(phase)) {
                                    decideBody.set(parsedBody);
                                    ndjson.append(unaryOk(frameId, 200, "{\"settled\":true}")).append('\n');
                                    decideCalled.countDown();
                                    releaseStream.countDown();
                                }
                            } else if (STREAM_PATH.equals(path)) {
                                streamBody.set(parsedBody);
                                streamStarted.countDown();
                                ByteArrayOutputStream frames = new ByteArrayOutputStream();
                                writeFrame(frames, new JSONObject()
                                    .put("id", frameId)
                                    .put("stream", "response")
                                    .put("status", 200)
                                    .put("headers", new JSONObject().put("content-type", "text/event-stream")));
                                if (includeDriveStep) {
                                    String stepSse = "data: " + new JSONObject()
                                        .put("type", "steps")
                                        .put("steps", new JSONArray().put(new JSONObject()
                                            .put("name", cardAction)
                                            .put("label", "Listing Drive files")
                                            .put("status", "running"))) + "\n\n";
                                    writeFrame(frames, new JSONObject()
                                        .put("id", frameId)
                                        .put("stream", "chunk")
                                        .put("dataBase64", encode(stepSse)));
                                }
                                byte[] firstPart = frames.toByteArray();
                                ByteArrayOutputStream tail = new ByteArrayOutputStream();
                                String doneSse = "data: " + new JSONObject()
                                    .put("type", "done")
                                    .put("text", "Here are your Drive files.") + "\n\n";
                                writeFrame(tail, new JSONObject()
                                    .put("id", frameId)
                                    .put("stream", "chunk")
                                    .put("dataBase64", encode(doneSse)));
                                writeFrame(tail, new JSONObject().put("id", frameId).put("stream", "complete"));
                                byte[] secondPart = tail.toByteArray();
                                replyStream = new ByteArrayInputStream(firstPart) {
                                    private boolean switched;

                                    @Override public synchronized int read(byte[] b, int off, int len) {
                                        int n = super.read(b, off, len);
                                        if (n != -1) return n;
                                        if (!switched) {
                                            switched = true;
                                            try {
                                                releaseStream.await(5, TimeUnit.SECONDS);
                                            } catch (InterruptedException interrupted) {
                                                Thread.currentThread().interrupt();
                                                return -1;
                                            }
                                            this.buf = secondPart;
                                            this.pos = 0;
                                            this.count = secondPart.length;
                                            return super.read(b, off, len);
                                        }
                                        return -1;
                                    }
                                };
                                return;
                            } else {
                                streamBody.set(parsedBody);
                                ndjson.append(unaryOk(frameId, 200, "{\"ok\":true}")).append('\n');
                            }
                            replyStream = new ByteArrayInputStream(ndjson.toString().getBytes(StandardCharsets.UTF_8));
                        } catch (Exception failed) {
                            throw new RuntimeException(failed);
                        }
                    }

                    @Override public InputStream input() {
                        return new InputStream() {
                            @Override public int read() throws IOException {
                                byte[] one = new byte[1];
                                int n = read(one, 0, 1);
                                return n < 0 ? -1 : one[0] & 0xff;
                            }

                            @Override public int read(byte[] b, int off, int len) throws IOException {
                                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                                while (replyStream == null) {
                                    if (System.nanoTime() > deadline) return -1;
                                    try {
                                        Thread.sleep(5);
                                    } catch (InterruptedException interrupted) {
                                        Thread.currentThread().interrupt();
                                        return -1;
                                    }
                                }
                                return replyStream.read(b, off, len);
                            }
                        };
                    }

                    @Override public void close() {}
                };
            }, System::nanoTime);
        }

        private static String unaryOk(String frameId, int status, String body) throws Exception {
            JSONObject result = new JSONObject()
                .put("status", status)
                .put("headers", new JSONObject())
                .put("body", body);
            return new JSONObject().put("id", frameId).put("ok", true).put("result", result).toString();
        }

        private static void writeFrame(ByteArrayOutputStream out, JSONObject frame) throws IOException {
            out.write((frame.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        }

        private static String encode(String text) {
            return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        }

        private static JSONObject decodeBody(JSONObject req) throws Exception {
            String b64 = req.optString("bodyBase64", "");
            if (b64.isEmpty()) return new JSONObject();
            String decoded = new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
            return decoded.trim().startsWith("{") ? new JSONObject(decoded) : new JSONObject();
        }
    }

    private static AlertDialog awaitAlertDialog() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog latest = ShadowAlertDialog.getLatestAlertDialog();
            if (latest != null && latest.isShowing()) return latest;
            Thread.sleep(10);
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test
    public void monolithicWebChatStreamInjectsDriveReviewTurnShowsSecureNativeDialogAndApprovesOverNativeRoute() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(10L);
        RecordingSocketClient fake = new RecordingSocketClient();
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages").put("stream", false))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-mono.sock")));

            AtomicReference<JSObject> resolved = new AtomicReference<>();
            AtomicReference<String> rejected = new AtomicReference<>();
            JSObject data = new JSObject()
                .put("id", "stream-drive-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject()
                    .put("text", "List my Google Drive files")
                    .put("metadata", new JSONObject().put("driveReviewTurn", SPOOFED_TURN)));

            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", data) {
                @Override public void resolve(JSObject ret) { resolved.set(ret); }
                @Override public void reject(String msg, String code, Exception ex, JSObject d) { rejected.set(code); }
            });

            assertNull("Expected requestStream not to reject: " + rejected.get(), rejected.get());
            assertNotNull(resolved.get());
            assertTrue("Expected stream request to reach agent", fake.streamStarted.await(5, TimeUnit.SECONDS));

            JSONObject sentStreamBody = fake.streamBody.get();
            assertNotNull(sentStreamBody);
            JSONObject sentMeta = sentStreamBody.optJSONObject("metadata");
            assertNotNull("Expected metadata on outgoing stream turn", sentMeta);
            String injectedTurn = sentMeta.optString("driveReviewTurn", "");
            assertFalse("Expected fresh driveReviewTurn UUID", injectedTurn.isBlank());
            assertNotEquals("Must strip web-supplied driveReviewTurn", SPOOFED_TURN, injectedTurn);

            assertTrue("Expected native prepare call on /api/alpha-runtime/drive-review", fake.prepareCalled.await(5, TimeUnit.SECONDS));
            JSONObject prepared = fake.prepareBody.get();
            assertEquals("prepare", prepared.getString("phase"));
            assertEquals("DRIVE_LIST_FILES", prepared.getString("action"));
            assertEquals(injectedTurn, prepared.getString("turn"));
            assertEquals(ROOM_ID, prepared.getString("room"));

            AlertDialog dialog = awaitAlertDialog();
            assertNotNull("Expected phone-verified native AlertDialog to show", dialog);
            assertTrue(dialog.isShowing());
            assertTrue("Expected FLAG_SECURE on Drive review dialog",
                (dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
            var approveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            assertNotNull(approveBtn);
            assertTrue("Expected tapjacking protection on Approve button", approveBtn.getFilterTouchesWhenObscured());

            approveBtn.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertTrue("Expected native decide call after explicit Approve tap", fake.decideCalled.await(5, TimeUnit.SECONDS));
            JSONObject decided = fake.decideBody.get();
            assertEquals("decide", decided.getString("phase"));
            assertEquals("DRIVE_LIST_FILES", decided.getString("action"));
            assertEquals(injectedTurn, decided.getString("turn"));
            assertEquals(ROOM_ID, decided.getString("room"));
            assertTrue(decided.getBoolean("approved"));
            assertFalse(decided.getString("digest").isBlank());

            long endDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (host.streamEndEvents.isEmpty() && System.nanoTime() < endDeadline) {
                Thread.sleep(10);
            }
            assertFalse("Expected streamData frames forwarded to WebView", host.streamDataEvents.isEmpty());
            assertEquals(1, host.streamEndEvents.size());
            assertEquals("end", host.streamEndEvents.get(0).getString("kind"));
        } finally {
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.pause().stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void sensitiveTurnAndLockedDeviceStripSpoofedDriveReviewTurnAndNeverOfferCard() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(20L);
        RecordingSocketClient fake = new RecordingSocketClient();
        fake.includeDriveStep = false;
        fake.releaseStream.countDown();
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-sensitive.sock")));

            JSObject data = new JSObject()
                .put("id", "stream-sensitive-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject()
                    .put("text", "List my Drive files")
                    .put("metadata", new JSONObject()
                        .put("driveReviewTurn", SPOOFED_TURN)
                        .put("observation", new JSONObject().put("sensitive", true))));

            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", data) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue(fake.streamStarted.await(5, TimeUnit.SECONDS));
            JSONObject sentMeta = fake.streamBody.get().optJSONObject("metadata");
            assertTrue("Sensitive turn must never carry driveReviewTurn", sentMeta == null || !sentMeta.has("driveReviewTurn"));
            assertFalse("Sensitive turn must never call drive-review prepare", fake.prepareCalled.await(150, TimeUnit.MILLISECONDS));

            // Locked device must also strip spoofed driveReviewTurn and never offer a Drive card
            KeyguardManager km = app.getSystemService(KeyguardManager.class);
            assertNotNull(km);
            Shadows.shadowOf(km).setIsDeviceLocked(true);
            fake.streamBody.set(null);
            JSObject lockedData = new JSObject()
                .put("id", "stream-locked-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject()
                    .put("text", "List my Drive files")
                    .put("metadata", new JSONObject().put("driveReviewTurn", SPOOFED_TURN)));
            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", lockedData) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });
            long lockedDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (fake.streamBody.get() == null && System.nanoTime() < lockedDeadline) Thread.sleep(10);
            assertNotNull(fake.streamBody.get());
            JSONObject lockedMeta = fake.streamBody.get().optJSONObject("metadata");
            assertTrue("Locked device turn must never carry driveReviewTurn", lockedMeta == null || !lockedMeta.has("driveReviewTurn"));
            assertFalse("Locked device must never call drive-review prepare", fake.prepareCalled.await(150, TimeUnit.MILLISECONDS));
        } finally {
            plugin.handleOnDestroy();
            controller.pause().stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void abortingStreamOrPausingActivityWithdrawsAndDismissesDriveReviewDialog() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(30L);
        RecordingSocketClient fake = new RecordingSocketClient();
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-abort.sock")));

            JSObject data = new JSObject()
                .put("id", "stream-abort-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject().put("text", "List my Google Drive files"));

            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", data) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue(fake.prepareCalled.await(5, TimeUnit.SECONDS));
            AlertDialog dialog = awaitAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());

            AtomicReference<JSObject> abortResult = new AtomicReference<>();
            plugin.abort(new PluginCall(null, "ElizaAgent", "test", "abort", new JSObject().put("id", "stream-abort-1")) {
                @Override public void resolve(JSObject ret) { abortResult.set(ret); }
            });
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertNotNull(abortResult.get());
            assertTrue(abortResult.get().getBoolean("aborted"));
            assertFalse("Aborting stream must immediately dismiss Drive dialog", dialog.isShowing());
            assertFalse("Abort must not approve Drive action", fake.decideCalled.await(150, TimeUnit.MILLISECONDS));
        } finally {
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.pause().stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void declineAndActivityPauseWithdrawWithoutApprovingAndLockedDeviceStripsTurn() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(40L);
        RecordingSocketClient fake = new RecordingSocketClient();
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages").put("stream", false))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-decline.sock")));

            JSObject streamCall = new JSObject()
                .put("id", "stream-decline-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject().put("text", "Read my Google Doc"));

            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", streamCall) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue(fake.prepareCalled.await(5, TimeUnit.SECONDS));
            AlertDialog dialog = awaitAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());

            // Pausing the foreground activity while a review card is up must dismiss & decline (never approve)
            controller.pause();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse("Pausing activity must dismiss Drive review dialog", dialog.isShowing());
            assertFalse("Pausing activity must not send approved=true", fake.decideBody.get() != null && fake.decideBody.get().optBoolean("approved", false));

            // Unary conversation request must strip any spoofed driveReviewTurn
            CountDownLatch unaryDone = new CountDownLatch(1);
            JSObject unaryCall = new JSObject()
                .put("id", "unary-1")
                .put("method", "POST")
                .put("path", UNARY_PATH)
                .put("body", new JSObject()
                    .put("text", "Hello")
                    .put("metadata", new JSONObject().put("driveReviewTurn", SPOOFED_TURN)));
            plugin.request(new PluginCall(null, "ElizaAgent", "test", "request", unaryCall) {
                @Override public void resolve(JSObject ret) { unaryDone.countDown(); }
                @Override public void reject(String msg, String code, Exception ex, JSObject d) { unaryDone.countDown(); }
            });
            assertTrue(unaryDone.await(5, TimeUnit.SECONDS));
            JSONObject unaryMeta = fake.streamBody.get().optJSONObject("metadata");
            assertTrue("Unary turn must strip spoofed driveReviewTurn", unaryMeta == null || !unaryMeta.has("driveReviewTurn"));
        } finally {
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void conversationRequestsPopulateRoomCacheAndAvoidColdLookup() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(50L);
        RecordingSocketClient fake = new RecordingSocketClient();
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-cache.sock")));

            // POST /api/conversations through AlphaAgentPlugin.request() must seed the Drive room cache
            CountDownLatch createdDone = new CountDownLatch(1);
            JSObject createCall = new JSObject()
                .put("id", "create-conv-1")
                .put("method", "POST")
                .put("path", "/api/conversations")
                .put("body", new JSObject().put("title", "Ask Alpha"));
            plugin.request(new PluginCall(null, "ElizaAgent", "test", "request", createCall) {
                @Override public void resolve(JSObject ret) { createdDone.countDown(); }
                @Override public void reject(String msg, String code, Exception ex, JSObject d) { createdDone.countDown(); }
            });
            assertTrue(createdDone.await(5, TimeUnit.SECONDS));

            // Fail any cold GET /api/conversations lookup; cached room must still enable Drive review
            fake.failConversationsListing = true;

            JSObject streamCall = new JSObject()
                .put("id", "stream-cached-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject().put("text", "List my Google Drive files"));
            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", streamCall) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue("Expected stream to reach agent using cached room", fake.streamStarted.await(5, TimeUnit.SECONDS));
            assertEquals("Cached room must avoid cold GET /api/conversations lookup", 0, fake.conversationsLookupCount);
            JSONObject sentMeta = fake.streamBody.get().optJSONObject("metadata");
            assertNotNull("Expected metadata on stream turn", sentMeta);
            assertFalse("Expected injected driveReviewTurn from cached room", sentMeta.optString("driveReviewTurn", "").isBlank());
            assertTrue("Expected native Drive review prepare call", fake.prepareCalled.await(5, TimeUnit.SECONDS));
            AlertDialog dialog = awaitAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
        } finally {
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void staleSensitiveNativeContextDoesNotBlockResumedMonolithicLauncherDriveReview() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(60L);
        RecordingSocketClient fake = new RecordingSocketClient();
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            // Simulate a stale sensitive context left in AlphaContextRegistryService by a backgrounded native app
            Class<?> recordClass = Class.forName(AlphaContextRegistryService.class.getName() + "$ActiveContext");
            long now = System.currentTimeMillis();
            Object staleSensitive = ReflectionHelpers.callConstructor(
                recordClass,
                ReflectionHelpers.ClassParameter.from(String.class, "ai.alphacompute.native.browser"),
                ReflectionHelpers.ClassParameter.from(String.class, "browser"),
                ReflectionHelpers.ClassParameter.from(String.class, "/browser/private"),
                ReflectionHelpers.ClassParameter.from(String.class, "{\"private\":\"true\"}"),
                ReflectionHelpers.ClassParameter.from(boolean.class, true),
                ReflectionHelpers.ClassParameter.from(long.class, now),
                ReflectionHelpers.ClassParameter.from(long.class, now + 60_000L)
            );
            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", staleSensitive);

            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-stale-ctx.sock")));

            JSObject streamCall = new JSObject()
                .put("id", "stream-stale-ctx-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject()
                    .put("text", "List my Google Drive files")
                    .put("metadata", new JSONObject().put("observation", new JSONObject()
                        .put("view", "home")
                        .put("sensitive", false))));
            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", streamCall) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue(fake.streamStarted.await(5, TimeUnit.SECONDS));
            JSONObject sentMeta = fake.streamBody.get().optJSONObject("metadata");
            assertNotNull("Expected metadata on stream turn", sentMeta);
            assertFalse("Stale native context must not block resumed monolithic launcher Drive review",
                sentMeta.optString("driveReviewTurn", "").isBlank());
            assertTrue("Expected native Drive review prepare call", fake.prepareCalled.await(5, TimeUnit.SECONDS));
            AlertDialog dialog = awaitAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
        } finally {
            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", null);
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void monolithicLauncherDriveReviewRetainsNewestConversationWhenListingExceedsCacheCap() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(60L);
        RecordingSocketClient fake = new RecordingSocketClient();
        fake.conversationsListSize = 90;
        fake.targetConversationIndex = 0;
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-over-cap-newest.sock")));

            // Simulate Ask Alpha listing 90 conversations (most-recently-updated first, active chat at index 0)
            CountDownLatch listed = new CountDownLatch(1);
            JSObject listCall = new JSObject()
                .put("id", "list-over-cap-1")
                .put("method", "GET")
                .put("path", "/api/conversations");
            plugin.request(new PluginCall(null, "ElizaAgent", "test", "request", listCall) {
                @Override public void resolve(JSObject ret) { listed.countDown(); }
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });
            assertTrue(listed.await(5, TimeUnit.SECONDS));
            assertEquals(1, fake.conversationsLookupCount);

            // Fail any fallback GET /api/conversations lookup; newest conversation must stay cached
            fake.failConversationsListing = true;
            JSObject streamCall = new JSObject()
                .put("id", "stream-over-cap-newest-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject().put("text", "List my Google Drive files"));
            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", streamCall) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue(fake.streamStarted.await(5, TimeUnit.SECONDS));
            assertEquals("Newest conversation must stay cached without fallback lookup", 1, fake.conversationsLookupCount);
            JSONObject sentMeta = fake.streamBody.get().optJSONObject("metadata");
            assertNotNull("Expected metadata on stream turn", sentMeta);
            assertFalse("Expected injected driveReviewTurn when >64 conversations exist",
                sentMeta.optString("driveReviewTurn", "").isBlank());
            assertTrue("Expected native Drive review prepare call", fake.prepareCalled.await(5, TimeUnit.SECONDS));
            assertEquals(ROOM_ID, fake.prepareBody.get().optString("room"));
            AlertDialog dialog = awaitAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
        } finally {
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }

    @Test
    public void monolithicLauncherDriveReviewResolvesOlderConversationBeyondCacheCap() throws Exception {
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        var originalNativeRoutes = policy.gate(CallerKind.NATIVE).served();
        long epoch = policy.firstOpenable(60L);
        RecordingSocketClient fake = new RecordingSocketClient();
        fake.conversationsListSize = 90;
        fake.targetConversationIndex = 80;
        ActivityController<AppCompatActivity> controller = Robolectric.buildActivity(AppCompatActivity.class).create().start().resume().visible();
        AppCompatActivity activity = controller.get();
        HostedPlugin host = new HostedPlugin(app, activity);
        AlphaAgentPlugin plugin = host.plugin;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/conversations").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                .toString();
            String nativeRoutes = new JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", DRIVE_REVIEW_PATH).put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutes));
            ReflectionHelpers.setField(channel, "client", fake.client());
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("drive-over-cap-older.sock")));

            // Cold stream turn targeting an older conversation at index 80 (beyond the 64-entry LRU cap)
            JSObject streamCall = new JSObject()
                .put("id", "stream-over-cap-older-1")
                .put("method", "POST")
                .put("path", STREAM_PATH)
                .put("body", new JSObject().put("text", "List my Google Drive files"));
            plugin.requestStream(new PluginCall(null, "ElizaAgent", "test", "requestStream", streamCall) {
                @Override public void resolve(JSObject ret) {}
                @Override public void reject(String msg, String code, Exception ex, JSObject d) {}
            });

            assertTrue(fake.streamStarted.await(5, TimeUnit.SECONDS));
            JSONObject sentMeta = fake.streamBody.get().optJSONObject("metadata");
            assertNotNull("Expected metadata on stream turn", sentMeta);
            assertFalse("Expected injected driveReviewTurn for older conversation beyond cache cap",
                sentMeta.optString("driveReviewTurn", "").isBlank());
            assertTrue("Expected native Drive review prepare call", fake.prepareCalled.await(5, TimeUnit.SECONDS));
            assertEquals(ROOM_ID, fake.prepareBody.get().optString("room"));
            AlertDialog dialog = awaitAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
        } finally {
            fake.releaseStream.countDown();
            plugin.handleOnDestroy();
            controller.stop().destroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            policy.loadRoutes(CallerKind.NATIVE, originalNativeRoutes);
        }
    }
}
