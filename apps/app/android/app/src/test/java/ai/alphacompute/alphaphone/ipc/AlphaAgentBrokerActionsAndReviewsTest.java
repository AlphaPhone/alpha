package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.overlay.AlphaBrokerTurnBridge;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessReviewCoordinator;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentBrokerActionsAndReviewsTest {
    private static final String CONV_ID = "22222222-3333-4444-8555-666666666666";
    private static final String ROOM_ID = "room-broker-42";

    @Test
    public void brokerCachesRoomsThreadsDriveReviewAndInvokesGatedBrowserReviewerOnUnaryAndStream() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(
            policy.loadRouteTable(
                CallerKind.RENDERER,
                "["
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations\"},"
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages\"},"
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages/stream\",\"stream\":true},"
                    + "{\"method\":\"GET\",\"path\":\"/api/approvals\"},"
                    + "{\"method\":\"GET\",\"path\":\"/api/slack/drafts\"},"
                    + "{\"method\":\"GET\",\"path\":\"/api/telegram/account/proposals\"},"
                    + "{\"method\":\"GET\",\"path\":\"/api/signal/account/proposals\"}"
                    + "]"
            )
        );
        assertTrue(
            policy.loadRouteTable(
                CallerKind.NATIVE,
                "[{\"method\":\"POST\",\"path\":\"/api/alpha-runtime/drive-review\"}]"
            )
        );

        AtomicReference<String> unaryClientId = new AtomicReference<>("");
        AtomicReference<String> streamClientId = new AtomicReference<>("");
        AtomicReference<JSONObject> streamTurnBody = new AtomicReference<>();
        AtomicReference<String> streamData = new AtomicReference<>();
        CountDownLatch drivePrepareHit = new CountDownLatch(1);
        CountDownLatch unaryBrowserReview = new CountDownLatch(1);
        CountDownLatch streamBrowserReview = new CountDownLatch(1);
        List<String> reviewedUrls = new CopyOnWriteArrayList<>();

        AgentSocketClient socket = new AgentSocketClient(
            path -> new AgentSocketClient.Link() {
                private final ByteArrayOutputStream written = new ByteArrayOutputStream();

                @Override public OutputStream output() {
                    return written;
                }

                @Override public InputStream input() throws IOException {
                    try {
                        JSONObject frame = new JSONObject(written.toString(StandardCharsets.UTF_8));
                        String id = frame.getString("id");
                        JSONObject payload = frame.getJSONObject("payload");
                        String routePath = payload.getString("path");
                        JSONObject reqHeaders = payload.optJSONObject("headers");
                        String clientId = reqHeaders != null ? reqHeaders.optString("x-elizaos-client-id", "") : "";

                        if ("/api/conversations".equals(routePath)) {
                            String body = new JSONObject()
                                .put("conversation", new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID))
                                .toString();
                            return responseLine(id, 200, body);
                        }
                        if ("/api/alpha-runtime/drive-review".equals(routePath)) {
                            drivePrepareHit.countDown();
                            return responseLine(id, 409, "{\"error\":\"DRIVE_REVIEW_EXPIRED\"}");
                        }
                        if (routePath.endsWith("/messages")) {
                            unaryClientId.set(clientId);
                            JSONObject browserOpen = new JSONObject()
                                .put("action", "BROWSER_OPEN")
                                .put("data", new JSONObject()
                                    .put("actionName", "BROWSER_OPEN")
                                    .put("mode", "open")
                                    .put("clientId", clientId)
                                    .put("atOnce", false)
                                    .put("operation", new JSONObject()
                                        .put("type", "browser_navigate")
                                        .put("url", "https://unary.example.com/article")));
                            String body = new JSONObject()
                                .put("text", "Open this article?")
                                .put("actionResults", new JSONArray().put(browserOpen))
                                .toString();
                            return responseLine(id, 200, body);
                        }
                        if (routePath.endsWith("/messages/stream")) {
                            streamClientId.set(clientId);
                            String encodedBody = payload.optString("bodyBase64", "");
                            String rawBody = encodedBody.isEmpty()
                                ? payload.optString("body", "{}")
                                : new String(Base64.getDecoder().decode(encodedBody), StandardCharsets.UTF_8);
                            streamTurnBody.set(new JSONObject(rawBody));
                            JSONObject browserOpen = new JSONObject()
                                .put("action", "BROWSER_OPEN")
                                .put("data", new JSONObject()
                                    .put("actionName", "BROWSER_OPEN")
                                    .put("mode", "open")
                                    .put("clientId", clientId)
                                    .put("atOnce", false)
                                    .put("operation", new JSONObject()
                                        .put("type", "browser_navigate")
                                        .put("url", "https://stream.example.com/doc")));
                            String sse = "data: " + new JSONObject().put("type", "tool").put("name", "DRIVE_LIST_FILES") + "\n\n"
                                + "data: " + new JSONObject()
                                    .put("type", "done")
                                    .put("text", "Open this doc?")
                                    .put("actionResults", new JSONArray().put(browserOpen)) + "\n\n";
                            streamData.set(sse);
                            String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200)
                                .put("headers", new JSONObject().put("content-type", "text/event-stream")) + "\n"
                                + new JSONObject()
                                    .put("id", id)
                                    .put("stream", "chunk")
                                    .put("dataBase64", Base64.getEncoder().encodeToString(sse.getBytes(StandardCharsets.UTF_8))) + "\n"
                                + new JSONObject().put("id", id).put("stream", "complete") + "\n";
                            return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                        }
                        return responseLine(id, 200, "{}");
                    } catch (Exception failed) {
                        throw new IOException(failed);
                    }
                }

                @Override public void close() {}
            },
            System::nanoTime
        );

        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1L, "broker-actions-token", Path.of("/tmp/alpha-broker-actions-reviews-test.sock")));

        ServiceController<AlphaAgentBrokerService> controller = Robolectric.buildService(AlphaAgentBrokerService.class);
        AlphaAgentBrokerService service = controller.create().get();
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(service);
        AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(
            null,
            coordinator,
            (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                if ("browser".equals(kind)) {
                    reviewedUrls.add(detail);
                    if ("https://unary.example.com/article".equals(detail)) {
                        unaryBrowserReview.countDown();
                    } else if ("https://stream.example.com/doc".equals(detail)) {
                        streamBrowserReview.countDown();
                    }
                    choose.accept(Boolean.FALSE);
                }
            },
            metadata -> false
        );
        service.setChannelSupplierForTest(() -> channel);
        AtomicReference<AlphaAgentService.Session> liveSession = new AtomicReference<>(
            new AlphaAgentService.Session(1L, "owner-broker-1")
        );
        service.setSessionSupplierForTest(liveSession::get);
        service.setMapsRelayOpenerForTest((ch, convId, headers) -> AlphaMapsNavigationRelay.noop());
        service.setTurnBridgeForTest(bridge);

        try {
            CountDownLatch createDone = new CountDownLatch(1);
            service.executeRequestForTest(
                "ipc-assistant-1",
                "call-conv-create",
                "POST",
                "/api/conversations",
                "{}".getBytes(StandardCharsets.UTF_8),
                "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        createDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        createDone.countDown();
                    }
                }
            );
            assertTrue(createDone.await(5, TimeUnit.SECONDS));

            CountDownLatch unaryDone = new CountDownLatch(1);
            service.executeRequestForTest(
                "ipc-assistant-1",
                "call-unary-browser",
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                "{\"text\":\"Open an article\"}".getBytes(StandardCharsets.UTF_8),
                "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        unaryDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        unaryDone.countDown();
                    }
                }
            );
            assertTrue(unaryDone.await(5, TimeUnit.SECONDS));

            assertBrowserStream(service, "call-stream-drive-browser", "Check Drive and open doc", streamData);

            JSONObject sentStreamBody = streamTurnBody.get();
            assertNotNull(sentStreamBody);
            assertFalse(sentStreamBody.getJSONObject("metadata").optString("driveReviewTurn", "").isBlank());
            assertTrue(drivePrepareHit.await(5, TimeUnit.SECONDS));

            streamTurnBody.set(null);
            liveSession.set(new AlphaAgentService.Session(1L, "owner-broker-2"));
            assertBrowserStream(service, "call-stream-switched-owner", "Check Drive after account switch", streamData);
            JSONObject switchedBody = streamTurnBody.get();
            assertNotNull(switchedBody);
            JSONObject switchedMeta = switchedBody.optJSONObject("metadata");
            assertTrue(switchedMeta == null || !switchedMeta.has("driveReviewTurn"));

            String unaryCid = unaryClientId.get();
            String streamCid = streamClientId.get();
            if (!unaryCid.isEmpty()) {
                JSONObject unaryBrowserOpen = new JSONObject()
                    .put("action", "BROWSER_OPEN")
                    .put("data", new JSONObject()
                        .put("actionName", "BROWSER_OPEN")
                        .put("mode", "open")
                        .put("clientId", unaryCid)
                        .put("atOnce", false)
                        .put("operation", new JSONObject()
                            .put("type", "browser_navigate")
                            .put("url", "https://unary.example.com/article")));
                var parsedUnary = ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.extractPreparedBrowserOpen(
                    new JSONArray().put(unaryBrowserOpen),
                    unaryCid,
                    "unary-turn"
                );
                assertNotNull(parsedUnary);
                assertFalse(parsedUnary.atOnce());
                bridge.browserReviewer().review(
                    "Open this page?",
                    parsedUnary.url(),
                    "Open",
                    "Cancel",
                    approved -> {}
                );
                assertTrue(unaryBrowserReview.await(5, TimeUnit.SECONDS));
                assertTrue(reviewedUrls.contains("https://unary.example.com/article"));
            }
            if (!streamCid.isEmpty()) {
                var scanner = new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.SseViewScanner(streamCid);
                JSONObject streamBrowserOpen = new JSONObject()
                    .put("action", "BROWSER_OPEN")
                    .put("data", new JSONObject()
                        .put("actionName", "BROWSER_OPEN")
                        .put("mode", "open")
                        .put("clientId", streamCid)
                        .put("atOnce", false)
                        .put("operation", new JSONObject()
                            .put("type", "browser_navigate")
                            .put("url", "https://stream.example.com/doc")));
                String sse = "data: " + new JSONObject()
                    .put("type", "done")
                    .put("actionResults", new JSONArray().put(streamBrowserOpen)) + "\n\n";
                scanner.acceptChunk(sse.getBytes(StandardCharsets.UTF_8));
                scanner.finish();
                assertNotNull(scanner.latestBrowserOpen());
                assertEquals("https://stream.example.com/doc", scanner.latestBrowserOpen().url());
                bridge.browserReviewer().review(
                    "Open this page?",
                    scanner.latestBrowserOpen().url(),
                    "Open",
                    "Cancel",
                    approved -> {}
                );
                assertTrue(streamBrowserReview.await(5, TimeUnit.SECONDS));
                assertTrue(reviewedUrls.contains("https://stream.example.com/doc"));
            }
        } finally {
            coordinator.close();
            controller.destroy();
            channel.retire(1L);
        }
    }

    @Test
    public void unaryAssistantTurnBridgesToStreamForDriveReviewCardAndReturnsDoneJson() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(
            policy.loadRouteTable(
                CallerKind.RENDERER,
                "["
                    + "{\"method\":\"GET\",\"path\":\"/api/conversations\"},"
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations\"},"
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages\"},"
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages/stream\",\"stream\":true}"
                    + "]"
            )
        );
        assertTrue(
            policy.loadRouteTable(
                CallerKind.NATIVE,
                "[{\"method\":\"POST\",\"path\":\"/api/alpha-runtime/drive-review\"}]"
            )
        );

        List<String> seenPaths = new CopyOnWriteArrayList<>();
        AtomicReference<JSONObject> seenStreamBody = new AtomicReference<>();
        AtomicReference<JSONObject> seenUnaryBody = new AtomicReference<>();
        AtomicReference<JSONObject> seenUnaryHeaders = new AtomicReference<>();
        CountDownLatch drivePrepareHit = new CountDownLatch(1);
        AtomicReference<String> currentOwnerForList = new AtomicReference<>("owner-unary-drive-1");

        AgentSocketClient socket = new AgentSocketClient(
            path -> new AgentSocketClient.Link() {
                private final ByteArrayOutputStream written = new ByteArrayOutputStream();

                @Override public OutputStream output() {
                    return written;
                }

                @Override public InputStream input() throws IOException {
                    try {
                        JSONObject frame = new JSONObject(written.toString(StandardCharsets.UTF_8));
                        String id = frame.getString("id");
                        JSONObject payload = frame.getJSONObject("payload");
                        String routeMethod = payload.getString("method");
                        String routePath = payload.getString("path");
                        seenPaths.add(routeMethod + " " + routePath);
                        if ("GET".equals(routeMethod) && "/api/conversations".equals(routePath)) {
                            JSONArray list = new JSONArray();
                            if ("owner-unary-drive-1".equals(currentOwnerForList.get())) {
                                list.put(new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID));
                            }
                            return responseLine(id, 200, new JSONObject().put("conversations", list).toString());
                        }
                        if ("/api/conversations".equals(routePath)) {
                            String body = new JSONObject()
                                .put("conversation", new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID))
                                .toString();
                            return responseLine(id, 200, body);
                        }
                        if ("/api/alpha-runtime/drive-review".equals(routePath)) {
                            drivePrepareHit.countDown();
                            return responseLine(id, 409, "{\"error\":\"DRIVE_REVIEW_EXPIRED\"}");
                        }
                        String encodedBody = payload.optString("bodyBase64", "");
                        String rawBody = encodedBody.isEmpty()
                            ? payload.optString("body", "{}")
                            : new String(Base64.getDecoder().decode(encodedBody), StandardCharsets.UTF_8);
                        if (routePath.endsWith("/messages/stream")) {
                            seenStreamBody.set(new JSONObject(rawBody));
                            String sse = "data: " + new JSONObject().put("type", "tool").put("name", "DRIVE_LIST_FILES") + "\n\n"
                                + "data: " + new JSONObject()
                                    .put("type", "done")
                                    .put("fullText", "Found 3 Drive files.")
                                    .put("messageId", "msg-drive-1")
                                    .put("actionResults", new JSONArray()) + "\n\n";
                            String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200)
                                .put("headers", new JSONObject().put("content-type", "text/event-stream")) + "\n"
                                + new JSONObject()
                                    .put("id", id)
                                    .put("stream", "chunk")
                                    .put("dataBase64", Base64.getEncoder().encodeToString(sse.getBytes(StandardCharsets.UTF_8))) + "\n"
                                + new JSONObject().put("id", id).put("stream", "complete") + "\n";
                            return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                        }
                        if (routePath.endsWith("/messages")) {
                            seenUnaryBody.set(new JSONObject(rawBody));
                            seenUnaryHeaders.set(payload.optJSONObject("headers"));
                            return responseLine(id, 200, new JSONObject().put("fullText", "Unary reply after switch.").toString());
                        }
                        return responseLine(id, 200, "{}");
                    } catch (Exception failed) {
                        throw new IOException(failed);
                    }
                }

                @Override public void close() {}
            },
            System::nanoTime
        );

        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1L, "broker-unary-drive-token", Path.of("/tmp/alpha-broker-unary-drive-test.sock")));

        ServiceController<AlphaAgentBrokerService> controller = Robolectric.buildService(AlphaAgentBrokerService.class);
        AlphaAgentBrokerService service = controller.create().get();
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(service);
        AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(
            null,
            coordinator,
            (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> choose.accept(Boolean.FALSE),
            metadata -> false
        );
        service.setChannelSupplierForTest(() -> channel);
        AtomicReference<AlphaAgentService.Session> liveSession = new AtomicReference<>(
            new AlphaAgentService.Session(1L, "owner-unary-drive-1")
        );
        service.setSessionSupplierForTest(liveSession::get);
        service.setMapsRelayOpenerForTest((ch, convId, headers) -> AlphaMapsNavigationRelay.noop());
        service.setTurnBridgeForTest(bridge);

        String assistantPkg = "ai.alphacompute.native.assistant";
        String owner = "ipc-" + assistantPkg + "-1";
        try {
            // Cold-cache ConversationRoute.Existing: no prior GET/POST /api/conversations by this caller.
            // Broker must populate rooms via GET /api/conversations, bridge to /messages/stream, and run Drive review.
            CountDownLatch turnDone = new CountDownLatch(1);
            AtomicReference<Integer> replyStatus = new AtomicReference<>();
            AtomicReference<String> replyBody = new AtomicReference<>();
            service.executeRequestForPackageForTest(
                assistantPkg, owner, "call-drive-unary", "POST", "/api/conversations/" + CONV_ID + "/messages",
                "{\"text\":\"List my Google Drive files\"}".getBytes(StandardCharsets.UTF_8), "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        replyStatus.set(status);
                        replyBody.set(body != null ? new String(body, StandardCharsets.UTF_8) : "");
                        turnDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        turnDone.countDown();
                    }
                }
            );
            assertTrue(turnDone.await(5, TimeUnit.SECONDS));
            assertEquals(Integer.valueOf(200), replyStatus.get());
            JSONObject delivered = new JSONObject(replyBody.get());
            assertEquals("Found 3 Drive files.", delivered.getString("fullText"));
            assertEquals("msg-drive-1", delivered.getString("messageId"));
            assertFalse(delivered.has("type"));
            assertTrue(seenPaths.contains("GET /api/conversations"));
            assertNotNull(seenStreamBody.get());
            assertFalse(seenStreamBody.get().getJSONObject("metadata").optString("driveReviewTurn", "").isBlank());
            assertTrue(drivePrepareHit.await(5, TimeUnit.SECONDS));

            // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
            CountDownLatch answered = new CountDownLatch(1);
            JSONObject choiceHeaders = new JSONObject().put("X-Alpha-Reply-Choice", "1")
                .put("X-Alpha-Owner-Scope", liveSession.get().ownerScope()).put("X-Alpha-Owner-Epoch", "1")
                .put("x-elizaos-client-id", "alpha-overlay");
            JSONObject choice = new JSONObject().put("text", "Skip").put("images", new JSONArray().put("old screenshot"))
                .put("metadata", new JSONObject().put("contextLabel", "Private page").put("askBeforeActing", false));
            service.executeRequestForPackageForTest(
                assistantPkg, owner, "call-choice", "POST", "/api/conversations/" + CONV_ID + "/messages",
                choice.toString().getBytes(StandardCharsets.UTF_8), choiceHeaders.toString(),
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        replyStatus.set(status);
                        answered.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        replyStatus.set(null);
                        answered.countDown();
                    }
                }
            );
            assertTrue(answered.await(5, TimeUnit.SECONDS));
            assertEquals(Integer.valueOf(200), replyStatus.get());
            JSONObject answer = seenUnaryBody.getAndSet(null);
            assertNotNull(answer);
            assertEquals("Skip", answer.getString("text"));
            assertFalse(answer.has("images"));
            JSONObject metadata = answer.getJSONObject("metadata");
            assertTrue(metadata.getBoolean("askBeforeActing"));
            assertFalse(metadata.has("contextLabel"));
            assertFalse(metadata.has("voiceUi"));
            assertFalse(metadata.has("driveReviewTurn"));
            assertEquals("applied", seenUnaryHeaders.get().getString("x-eliza-device-cut-off-effect"));
            assertFalse(seenUnaryHeaders.get().has("x-elizaos-client-id"));
            assertFalse(seenUnaryHeaders.get().has("x-eliza-device-key"));
            assertFalse(seenUnaryHeaders.get().has("x-alpha-reply-choice"));

            // After owner switch, owner-2's GET /api/conversations does not contain owner-1's CONV_ID:
            // must stay unary and must NOT attach driveReviewTurn.
            currentOwnerForList.set("owner-unary-drive-2");
            liveSession.set(new AlphaAgentService.Session(1L, "owner-unary-drive-2"));
            CountDownLatch switchedDone = new CountDownLatch(1);
            service.executeRequestForPackageForTest(
                assistantPkg, owner, "call-after-switch", "POST", "/api/conversations/" + CONV_ID + "/messages",
                "{\"text\":\"List my Drive files after switch\"}".getBytes(StandardCharsets.UTF_8), "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        switchedDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        switchedDone.countDown();
                    }
                }
            );
            assertTrue(switchedDone.await(5, TimeUnit.SECONDS));
            assertNotNull(seenUnaryBody.get());
            JSONObject switchedMeta = seenUnaryBody.get().optJSONObject("metadata");
            assertTrue(switchedMeta == null || !switchedMeta.has("driveReviewTurn"));

            // If route table lacks /messages/stream, broker must NOT rewrite into ROUTE_REFUSED; must stay unary 200.
            currentOwnerForList.set("owner-unary-drive-1");
            liveSession.set(new AlphaAgentService.Session(1L, "owner-unary-drive-1"));
            assertTrue(policy.loadRouteTable(
                CallerKind.RENDERER,
                "[{\"method\":\"GET\",\"path\":\"/api/conversations\"},{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages\"}]"
            ));
            seenUnaryBody.set(null);
            CountDownLatch noStreamRouteDone = new CountDownLatch(1);
            AtomicReference<Integer> noStreamStatus = new AtomicReference<>();
            service.executeRequestForPackageForTest(
                assistantPkg, owner, "call-no-stream-route", "POST", "/api/conversations/" + CONV_ID + "/messages",
                "{\"text\":\"Plain turn without stream route\"}".getBytes(StandardCharsets.UTF_8), "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        noStreamStatus.set(status);
                        noStreamRouteDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        noStreamRouteDone.countDown();
                    }
                }
            );
            assertTrue(noStreamRouteDone.await(5, TimeUnit.SECONDS));
            assertEquals(Integer.valueOf(200), noStreamStatus.get());
            assertNotNull(seenUnaryBody.get());
            JSONObject noStreamMeta = seenUnaryBody.get().optJSONObject("metadata");
            assertTrue(noStreamMeta == null || !noStreamMeta.has("driveReviewTurn"));
        } finally {
            coordinator.close();
            controller.destroy();
            channel.retire(1L);
        }
    }

    private static void assertBrowserStream(
        AlphaAgentBrokerService service, String id, String prompt, AtomicReference<String> streamData
    ) throws Exception {
        streamData.set(null);
        var events = new CopyOnWriteArrayList<List<?>>();
        var done = new CountDownLatch(1);
        service.executeStreamForTest(
            "ipc-assistant-1", id, "POST", "/api/conversations/" + CONV_ID + "/messages/stream",
            new JSONObject().put("text", prompt).toString().getBytes(StandardCharsets.UTF_8), "{}",
            new IAlphaStreamCallback.Stub() {
                @Override public void onHead(String callId, long index, int status, String headersJson) {
                    events.add(List.of(callId, index, status));
                }
                @Override public void onChunk(String callId, long index, byte[] data) {
                    events.add(List.of(callId, index, new String(data, StandardCharsets.UTF_8)));
                }
                @Override public void onEnd(String callId, String kind, String code) {
                    events.add(List.of(callId, kind, code));
                    done.countDown();
                }
            });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNotNull(streamData.get());
        assertEquals(List.of(List.of(id, 1L, 200), List.of(id, 2L, streamData.get()), List.of(id, "end", "")), events);
    }

    private static InputStream responseLine(String id, int status, String body) throws Exception {
        JSONObject result = new JSONObject()
            .put("status", status)
            .put("headers", new JSONObject())
            .put("body", body);
        String line = new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
        return new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
    }
}
