package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.alphacompute.alphaphone.signal.SignalDeviceSync;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.LaunchFrame;
import android.app.Application;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentPluginSignalTest {

    private static final Session TEST_SESSION = new Session(42L, "owner-test");

    private static AgentSocketClient singleReplyClient(int status, String replyJson) {
        return new AgentSocketClient(socket -> new AgentSocketClient.Link() {
            private volatile ByteArrayInputStream replyStream;

            @Override public OutputStream output() {
                return new OutputStream() {
                    private final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();

                    @Override public void write(int b) {
                        buf.write(b);
                        if (b == '\n') handleLine();
                    }

                    @Override public void write(byte[] b, int off, int len) {
                        buf.write(b, off, len);
                        for (int i = off; i < off + len; i++) {
                            if (b[i] == '\n') {
                                handleLine();
                                break;
                            }
                        }
                    }

                    private void handleLine() {
                        if (replyStream != null) return;
                        try {
                            JSONObject req = new JSONObject(buf.toString(StandardCharsets.UTF_8).trim());
                            JSONObject result = new JSONObject()
                                .put("status", status)
                                .put("headers", new JSONObject())
                                .put("body", replyJson);
                            String ndjson = new JSONObject()
                                .put("id", req.getString("id"))
                                .put("ok", true)
                                .put("result", result) + "\n";
                            replyStream = new ByteArrayInputStream(ndjson.getBytes(StandardCharsets.UTF_8));
                        } catch (Exception failed) {
                            throw new RuntimeException(failed);
                        }
                    }
                };
            }

            @Override public InputStream input() {
                return new InputStream() {
                    @Override public int read() throws IOException {
                        byte[] one = new byte[1];
                        int n = read(one, 0, 1);
                        return n < 0 ? -1 : one[0] & 0xff;
                    }

                    @Override public int read(byte[] b, int off, int len) {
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
        }, System::nanoTime);
    }

    @Test
    public void signalSyncInterceptsPostAndHandlesRateLimit() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        AlphaAgentPlugin plugin = new AlphaAgentPlugin(() -> app, () -> null, (e, d) -> {});
        plugin.signalSessionHook = () -> TEST_SESSION;
        AtomicBoolean rateLimited = new AtomicBoolean(false);
        plugin.signalSyncHook = session -> active -> rateLimited.get()
            ? SignalDeviceSync.Result.BUSY
            : SignalDeviceSync.Result.REQUESTED;

        CountDownLatch okLatch = new CountDownLatch(1);
        AtomicReference<JSObject> okResolved = new AtomicReference<>();
        JSObject syncData = new JSObject().put("id", "sync-1").put("method", "POST").put("path", "/api/signal/account/sync");
        plugin.request(new PluginCall(null, "ElizaAgent", "sync-ok", "request", syncData) {
            @Override public void resolve(JSObject ret) {
                okResolved.set(ret);
                okLatch.countDown();
            }

            @Override public void reject(String msg, String code, Exception ex, JSObject d) {
                okLatch.countDown();
            }
        });
        assertTrue(okLatch.await(5, TimeUnit.SECONDS));
        assertNotNull(okResolved.get());
        assertEquals(200, okResolved.get().getInt("status"));
        assertTrue(okResolved.get().getJSObject("data").getBoolean("requested"));

        rateLimited.set(true);
        CountDownLatch busyLatch = new CountDownLatch(1);
        AtomicReference<JSObject> busyResolved = new AtomicReference<>();
        JSObject busyData = new JSObject().put("id", "sync-2").put("method", "POST").put("path", "/api/signal/account/sync");
        plugin.request(new PluginCall(null, "ElizaAgent", "sync-429", "request", busyData) {
            @Override public void resolve(JSObject ret) {
                busyResolved.set(ret);
                busyLatch.countDown();
            }

            @Override public void reject(String msg, String code, Exception ex, JSObject d) {
                busyLatch.countDown();
            }
        });
        assertTrue(busyLatch.await(5, TimeUnit.SECONDS));
        assertNotNull(busyResolved.get());
        assertEquals(429, busyResolved.get().getInt("status"));
        assertEquals("RATE_LIMITED", busyResolved.get().getJSObject("data").getString("code"));

        AtomicReference<String> streamRejected = new AtomicReference<>();
        plugin.requestStream(new PluginCall(null, "ElizaAgent", "sync-stream", "requestStream", syncData) {
            @Override public void resolve(JSObject ret) {}
            @Override public void reject(String msg, String code, Exception ex, JSObject d) { streamRejected.set(code); }
        });
        assertEquals("RouteRefused", streamRejected.get());
        plugin.handleOnDestroy();
    }

    @Test
    public void signalChatsDecorationAndSignOutWipeGuardRunOnUnaryPluginRequests() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        AgentChannel channel = AgentService.channel();
        ChannelPolicy policy = channel.policy();
        Object originalClient = ReflectionHelpers.getField(channel, "client");
        var originalRendererRoutes = policy.gate(CallerKind.RENDERER).served();
        long epoch = policy.firstOpenable(20L);
        AlphaAgentPlugin plugin = new AlphaAgentPlugin(() -> app, () -> null, (e, d) -> {});
        plugin.signalSessionHook = () -> TEST_SESSION;

        try {
            String rendererRoutes = new JSONArray()
                .put(new JSONObject().put("method", "GET").put("path", "/api/signal/account/chats").put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", "/api/signal/account/sign-out").put("stream", false))
                .toString();
            assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutes));

            // 1. Decorate GET /api/signal/account/chats with thumbnail and uniqueDirectName
            String baseChats = "{\"ok\":true,\"chats\":[{\"chat\":\"aci:11111111-2222-4333-8444-555555555555\",\"title\":\"Maya Chen\"}]}";
            ReflectionHelpers.setField(channel, "client", singleReplyClient(200, baseChats));
            assertTrue(channel.open(epoch, LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("signal-mono-chats.sock")));

            plugin.signalChatListHook = session -> bytes -> {
                try {
                    JSONObject obj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                    JSONObject row = obj.getJSONArray("chats").getJSONObject(0);
                    row.put("nativeUniqueDirectName", true);
                    row.put("nativeContactThumbnail", "/9j/4AAQSkZJRg==");
                    return obj.toString().getBytes(StandardCharsets.UTF_8);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            CountDownLatch chatsLatch = new CountDownLatch(1);
            AtomicReference<JSObject> chatsResolved = new AtomicReference<>();
            AtomicReference<String> chatsRejected = new AtomicReference<>();
            assertTrue(AlphaAgentService.isSignalChatsRoute("GET", "/api/signal/account/chats?filter=all"));
            JSObject chatsCall = new JSObject().put("id", "chats-1").put("method", "GET").put("path", "/api/signal/account/chats");
            plugin.request(new PluginCall(null, "ElizaAgent", "chats", "request", chatsCall) {
                @Override public void resolve(JSObject ret) {
                    chatsResolved.set(ret);
                    chatsLatch.countDown();
                }

                @Override public void reject(String msg, String code, Exception ex, JSObject d) {
                    chatsRejected.set(code);
                    chatsLatch.countDown();
                }
            });
            assertTrue(chatsLatch.await(5, TimeUnit.SECONDS));
            assertNull(chatsRejected.get());
            assertNotNull(chatsResolved.get());
            assertEquals(200, chatsResolved.get().getInt("status"));
            JSONObject firstRow = chatsResolved.get().getJSObject("data").getJSONArray("chats").getJSONObject(0);
            assertTrue(firstRow.getBoolean("nativeUniqueDirectName"));
            assertEquals("/9j/4AAQSkZJRg==", firstRow.getString("nativeContactThumbnail"));

            // 2. Reject unconfirmed sign-out wipe with 409 SIGNAL_UNLINK_UNCONFIRMED
            ReflectionHelpers.setField(channel, "client", singleReplyClient(200, "{\"auth\":{\"stage\":\"SignedOut\"}}"));
            AtomicBoolean wiped = new AtomicBoolean(false);
            plugin.signalWipeHook = session -> wiped::get;

            CountDownLatch signOutBlockedLatch = new CountDownLatch(1);
            AtomicReference<JSObject> signOutBlocked = new AtomicReference<>();
            JSObject signOutCall = new JSObject().put("id", "signout-1").put("method", "POST").put("path", "/api/signal/account/sign-out");
            plugin.request(new PluginCall(null, "ElizaAgent", "signout-blocked", "request", signOutCall) {
                @Override public void resolve(JSObject ret) {
                    signOutBlocked.set(ret);
                    signOutBlockedLatch.countDown();
                }

                @Override public void reject(String msg, String code, Exception ex, JSObject d) {
                    signOutBlockedLatch.countDown();
                }
            });
            assertTrue(signOutBlockedLatch.await(5, TimeUnit.SECONDS));
            assertNotNull(signOutBlocked.get());
            assertEquals(409, signOutBlocked.get().getInt("status"));
            assertEquals("SIGNAL_UNLINK_UNCONFIRMED", signOutBlocked.get().getJSObject("data").getString("code"));

            // 3. Allow confirmed sign-out wipe through with 200
            wiped.set(true);
            ReflectionHelpers.setField(channel, "client", singleReplyClient(200, "{\"auth\":{\"stage\":\"SignedOut\"}}"));
            CountDownLatch signOutOkLatch = new CountDownLatch(1);
            AtomicReference<JSObject> signOutOk = new AtomicReference<>();
            JSObject signOutCall2 = new JSObject().put("id", "signout-2").put("method", "POST").put("path", "/api/signal/account/sign-out");
            plugin.request(new PluginCall(null, "ElizaAgent", "signout-ok", "request", signOutCall2) {
                @Override public void resolve(JSObject ret) {
                    signOutOk.set(ret);
                    signOutOkLatch.countDown();
                }

                @Override public void reject(String msg, String code, Exception ex, JSObject d) {
                    signOutOkLatch.countDown();
                }
            });
            assertTrue(signOutOkLatch.await(5, TimeUnit.SECONDS));
            assertNotNull(signOutOk.get());
            assertEquals(200, signOutOk.get().getInt("status"));
            assertFalse(signOutOk.get().getJSObject("data").has("code"));
        } finally {
            plugin.handleOnDestroy();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", originalClient);
            if (originalRendererRoutes != null) {
                policy.loadRoutes(CallerKind.RENDERER, originalRendererRoutes);
            }
        }
    }
}
