package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowKeyguardManager;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaBrokerTurnBridgeTest {
    private static final String CONV_ID = "11111111-2222-4333-8444-555555555555";
    private static final String ROOM_ID = "room-drive-1";
    private static final String TEST_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String TEST_AGENT_ID = "agent-broker-1";
    private static final String TEST_ENROLLMENT_ID = "enroll-broker-1";

    private record RecordedReview(
        String reviewId,
        String kind,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        Consumer<Boolean> choose
    ) {}

    private static AgentChannel channelWithRoutes(
        String rendererRoutesJson,
        String nativeRoutesJson,
        java.util.function.BiFunction<String, JSONObject, JSONObject> handler
    ) {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(CallerKind.RENDERER, rendererRoutesJson));
        if (nativeRoutesJson != null) {
            assertTrue(policy.loadRouteTable(CallerKind.NATIVE, nativeRoutesJson));
        }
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
                        JSONObject res = handler.apply(routePath, payload);
                        int status = res != null ? res.optInt("status", 200) : 404;
                        String body = res != null ? res.optString("body", "{}") : "{}";
                        JSONObject result = new JSONObject()
                            .put("status", status)
                            .put("headers", new JSONObject())
                            .put("body", body);
                        String line = new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
                        return new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
                    } catch (Exception failed) {
                        throw new IOException(failed);
                    }
                }

                @Override public void close() {}
            },
            System::nanoTime
        );
        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1L, "broker-turn-bridge-token", Path.of("/tmp/alpha-broker-turn-bridge-test.sock")));
        return channel;
    }

    @Test
    public void unaryTurnAttachesDeviceHeadersPollsProposalsPresentsEmailDraftAndReviews() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        List<String> launchedComposeTo = new CopyOnWriteArrayList<>();
        List<RecordedReview> shownReviews = new CopyOnWriteArrayList<>();
        CountDownLatch emailShown = new CountDownLatch(1);
        CountDownLatch slackShown = new CountDownLatch(1);
        CountDownLatch smsShown = new CountDownLatch(1);

        String rendererRoutes = "["
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/capabilities\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/context\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/register\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/proposals\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/claim\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/result\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/approvals\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/slack/drafts\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/telegram/account/proposals\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/signal/account/proposals\"}"
            + "]";

        AgentChannel channel = channelWithRoutes(rendererRoutes, null, (routePath, payload) -> {
            try {
                if (routePath.equals("/api/client-devices/capabilities")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", "identity-broker-1")
                        .put("deviceActions", new JSONObject()
                            .put("protocol", 1)
                            .put("capabilities", new JSONArray()
                                .put("sms.compose.v1")
                                .put("sms.compose.v2")
                                .put("calendar.draft.v1")
                                .put("phone.dial.v1")))
                        .toString());
                }
                if (routePath.equals("/api/client-devices/context")) {
                    return new JSONObject().put("status", 401).put("body", "{\"error\":\"device_unauthorized\"}");
                }
                if (routePath.equals("/api/client-devices/register")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("installationId", TEST_AGENT_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID)
                        .toString());
                }
                if (routePath.startsWith("/api/client-devices/proposals")) {
                    JSONObject smsOp = new JSONObject()
                        .put("type", "sms_compose")
                        .put("target", new JSONObject().put("kind", "contact").put("query", "Alex"))
                        .put("body", "Running 5 minutes late")
                        .put("draft", true);
                    JSONObject proposal = new JSONObject()
                        .put("id", "prop-sms-1")
                        .put("digest", "a".repeat(64))
                        .put("state", "pending")
                        .put("expiresAt", "2099-01-01T00:00:00Z")
                        .put("payload", new JSONObject()
                            .put("action", "device_action")
                            .put("version", 1)
                            .put("installationId", TEST_AGENT_ID)
                            .put("enrollmentId", TEST_ENROLLMENT_ID)
                            .put("requestMessageId", "msg-1")
                            .put("operation", smsOp));
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("proposals", new JSONArray().put(proposal))
                        .toString());
                }
                if (routePath.startsWith("/api/approvals")) {
                    return new JSONObject().put("status", 200).put("body", "{\"approvals\":[]}");
                }
                if (routePath.equals("/api/slack/drafts")) {
                    JSONObject draft = new JSONObject()
                        .put("id", "slack-draft-1")
                        .put("channel", "C123")
                        .put("destination", "#general")
                        .put("text", "Team sync at 3pm");
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("drafts", new JSONArray().put(draft))
                        .toString());
                }
                if (routePath.equals("/api/telegram/account/proposals")
                    || routePath.equals("/api/signal/account/proposals")) {
                    return new JSONObject().put("status", 200).put("body", "{}");
                }
                return new JSONObject().put("status", 200).put("body", "{}");
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        });

        AlphaHeadlessDeviceActionClient deviceClient = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex", "+15550101234", false),
            new AlphaHeadlessDeviceActionClient.ComposeLauncher() {
                @Override public boolean isMessagesInstalled() {
                    return true;
                }

                @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                    return true;
                }
            },
            exec
        );
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true,
            query -> null,
            (to, cc, subject, body) -> {
                launchedComposeTo.addAll(to);
                return true;
            },
            exec
        );
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = new AlphaHeadlessReviewCoordinator.ReviewPresenter() {
            @Override public void showReview(
                String reviewId,
                String kind,
                String title,
                String detail,
                String approveLabel,
                String cancelLabel,
                Consumer<Boolean> choose
            ) {
                shownReviews.add(new RecordedReview(reviewId, kind, title, detail, approveLabel, cancelLabel, choose));
                if ("email".equals(kind)) {
                    choose.accept(Boolean.TRUE);
                    emailShown.countDown();
                } else if ("slack".equals(kind)) {
                    slackShown.countDown();
                } else if ("device_action".equals(kind)) {
                    smsShown.countDown();
                }
            }
        };

        try {
            AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(
                deviceClient,
                coordinator,
                presenter,
                metadata -> false
            );
            byte[] turnBody = new JSONObject()
                .put("text", "Text +15550101234 and email alex@example.com")
                .toString()
                .getBytes(StandardCharsets.UTF_8);

            try (AlphaBrokerTurnBridge.PreparedTurn prepared = bridge.prepareTurn(
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                turnBody,
                Map.of(),
                "alpha-headless-client-1",
                false,
                () -> true
            )) {
                assertEquals(TEST_AGENT_ID, prepared.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_ID));
                assertEquals(TEST_KEY, prepared.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_KEY));
                String caps = String.valueOf(prepared.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                assertTrue(caps.contains("sms.compose.v1"));
                assertEquals("alpha-headless-client-1", prepared.headers().get("x-elizaos-client-id"));

                JSONObject outgoing = new JSONObject(new String(prepared.body(), StandardCharsets.UTF_8));
                JSONObject meta = outgoing.optJSONObject("metadata");
                assertTrue(meta == null || !meta.has("driveReviewTurn"));

                JSONObject emailResult = new JSONObject()
                    .put("action", "INBOX_COMPOSE_EMAIL")
                    .put("data", new JSONObject()
                        .put("values", new JSONObject()
                            .put("mode", "local-compose")
                            .put("targetId", "inbox")
                            .put("emailDraft", new JSONObject()
                                .put("to", new JSONArray().put("alex@example.com"))
                                .put("subject", "Status")
                                .put("body", "Checking in"))));
                byte[] replyBytes = new JSONObject()
                    .put("messageId", "msg-1")
                    .put("text", "Prepared your messages.")
                    .put("actionResults", new JSONArray().put(emailResult))
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);

                prepared.onTurnComplete(channel, replyBytes, () -> true);
                assertTrue(emailShown.await(5, TimeUnit.SECONDS));
                assertTrue(slackShown.await(5, TimeUnit.SECONDS));
                assertTrue(smsShown.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("alex@example.com"), launchedComposeTo);
            }

            byte[] followUpBody = new JSONObject()
                .put("text", "Approve that Slack draft")
                .toString()
                .getBytes(StandardCharsets.UTF_8);
            try (AlphaBrokerTurnBridge.PreparedTurn second = bridge.prepareTurn(
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                followUpBody,
                Map.of(),
                "alpha-headless-client-2",
                false,
                () -> true
            )) {
                JSONObject secondPayload = new JSONObject(new String(second.body(), StandardCharsets.UTF_8));
                JSONArray pendingReviews = secondPayload.getJSONObject("metadata").getJSONArray("pendingReviews");
                assertTrue(pendingReviews.length() >= 1);
            }

            AlphaBrokerTurnBridge sensitiveBridge = new AlphaBrokerTurnBridge(
                deviceClient,
                coordinator,
                presenter,
                metadata -> true
            );
            try (AlphaBrokerTurnBridge.PreparedTurn sensitiveTurn = sensitiveBridge.prepareTurn(
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                followUpBody,
                Map.of(),
                "alpha-headless-client-3",
                false,
                () -> true
            )) {
                JSONObject sensitivePayload = new JSONObject(new String(sensitiveTurn.body(), StandardCharsets.UTF_8));
                JSONObject sensitiveMeta = sensitivePayload.optJSONObject("metadata");
                assertTrue(sensitiveMeta == null || !sensitiveMeta.has("pendingReviews"));
            }
        } finally {
            coordinator.close();
            deviceClient.close();
            exec.shutdownNow();
        }
    }

    @Test
    public void streamedTurnCachesRoomAttachesDriveReviewTurnAndForwardsSsePrepare() throws Exception {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        CountDownLatch prepareCalled = new CountDownLatch(1);
        AtomicReference<JSONObject> preparePayload = new AtomicReference<>();

        String rendererRoutes = "[{\"method\":\"GET\",\"path\":\"/api/status\"}]";
        String nativeRoutes = "[{\"method\":\"POST\",\"path\":\"/api/alpha-runtime/drive-review\"}]";
        AgentChannel channel = channelWithRoutes(rendererRoutes, nativeRoutes, (routePath, payload) -> {
            if ("/api/alpha-runtime/drive-review".equals(routePath)) {
                try {
                    String encoded = payload.optString("bodyBase64", "");
                    String decoded = encoded.isEmpty()
                        ? payload.optString("body", "{}")
                        : new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
                    preparePayload.set(new JSONObject(decoded));
                } catch (Exception ignored) {
                }
                prepareCalled.countDown();
            }
            try {
                return new JSONObject().put("status", 409).put("body", "{\"error\":\"DRIVE_REVIEW_EXPIRED\"}");
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        });

        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true,
            query -> null,
            (to, cc, subject, body) -> false,
            exec
        );
        AtomicBoolean browserReviewerInvoked = new AtomicBoolean(false);
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
            if ("browser".equals(kind)) {
                browserReviewerInvoked.set(true);
                choose.accept(Boolean.TRUE);
            }
        };

        try {
            AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(
                null,
                coordinator,
                presenter,
                metadata -> false
            );
            byte[] convReply = new JSONObject()
                .put("conversation", new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID))
                .toString()
                .getBytes(StandardCharsets.UTF_8);
            bridge.recordConversationRooms(convReply);
            assertEquals(ROOM_ID, bridge.cachedRoomId(CONV_ID));

            byte[] turnBody = new JSONObject()
                .put("text", "List my Drive files")
                .toString()
                .getBytes(StandardCharsets.UTF_8);

            try (AlphaBrokerTurnBridge.PreparedTurn streamed = bridge.prepareTurn(
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages/stream",
                turnBody,
                Map.of(),
                "alpha-headless-drive-1",
                true,
                () -> true
            )) {
                JSONObject outgoing = new JSONObject(new String(streamed.body(), StandardCharsets.UTF_8));
                String driveTurn = outgoing.getJSONObject("metadata").getString("driveReviewTurn");
                assertFalse(driveTurn.isBlank());

                String sse = "data: " + new JSONObject()
                    .put("type", "tool")
                    .put("name", "DRIVE_LIST_FILES") + "\n\n";
                streamed.onSseChunk(sse.getBytes(StandardCharsets.UTF_8));
                assertTrue(prepareCalled.await(5, TimeUnit.SECONDS));
                JSONObject sent = preparePayload.get();
                assertNotNull(sent);
                assertEquals("prepare", sent.getString("phase"));
                assertEquals("DRIVE_LIST_FILES", sent.getString("action"));
                assertEquals(driveTurn, sent.getString("turn"));
                assertEquals(ROOM_ID, sent.getString("room"));

                AlphaHeadlessViewOpenHandler.BrowserOpenReviewer reviewer = streamed.browserReviewer();
                assertNotNull(reviewer);
                List<Boolean> decisions = new ArrayList<>();
                reviewer.review("Open this page?", "https://example.com", "Open", "Cancel", decisions::add);
                assertTrue(browserReviewerInvoked.get());
                assertEquals(List.of(Boolean.TRUE), decisions);
            }
        } finally {
            coordinator.close();
            exec.shutdownNow();
        }
    }

    @Test
    public void standaloneReviewCardDismissesOnProtectedSurfaceLockScreenAndHostDisconnect() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        Application app = RuntimeEnvironment.getApplication();
        ShadowKeyguardManager keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        ServiceController<AlphaAccessibilityService> serviceController =
            Robolectric.buildService(AlphaAccessibilityService.class).create();
        AlphaAccessibilityService accessibilityService = serviceController.get();
        Constructor<AlphaFloatingOverlayController> ctor =
            AlphaFloatingOverlayController.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        AlphaFloatingOverlayController overlay = ctor.newInstance(app);
        try {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            overlay.onAccessibilityConnected(accessibilityService);
            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, false);
            ShadowLooper.idleMainLooper();

            AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = overlay.externalReviewPresenter();

            List<Boolean> sensitiveOutcome = new ArrayList<>();
            presenter.showReview(
                "rev-sensitive-1",
                "slack",
                "Send Slack message?",
                "Team sync at 3pm",
                "Send",
                "Cancel",
                sensitiveOutcome::add
            );
            ShadowLooper.idleMainLooper();
            assertTrue(overlay.hasStandaloneReviewWindowForTest());

            overlay.onForegroundWindowChanged("ai.alphacompute.native.wallet", "WalletActivity", true, false);
            ShadowLooper.idleMainLooper();
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, sensitiveOutcome.size());
            assertEquals(null, sensitiveOutcome.get(0));

            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, false);
            ShadowLooper.idleMainLooper();

            List<Boolean> lockOutcome = new ArrayList<>();
            presenter.showReview(
                "rev-lock-1",
                "email",
                "Open email draft?",
                "To: alex@example.com",
                "Open",
                "Cancel",
                lockOutcome::add
            );
            ShadowLooper.idleMainLooper();
            assertTrue(overlay.hasStandaloneReviewWindowForTest());

            keyguard.setKeyguardLocked(true);
            overlay.applyVisibilityState();
            ShadowLooper.idleMainLooper();
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, lockOutcome.size());
            assertEquals(null, lockOutcome.get(0));

            List<Boolean> blockedWhileLocked = new ArrayList<>();
            presenter.showReview(
                "rev-lock-2",
                "email",
                "Open email draft?",
                "Should not show on lock screen",
                "Open",
                "Cancel",
                blockedWhileLocked::add
            );
            ShadowLooper.idleMainLooper();
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, blockedWhileLocked.size());
            assertEquals(null, blockedWhileLocked.get(0));

            keyguard.setKeyguardLocked(false);
            overlay.applyVisibilityState();
            ShadowLooper.idleMainLooper();

            List<Boolean> disconnectOutcome = new ArrayList<>();
            presenter.showReview(
                "rev-disconnect-1",
                "browser",
                "Open this page?",
                "https://example.com/report",
                "Open",
                "Cancel",
                disconnectOutcome::add
            );
            ShadowLooper.idleMainLooper();
            assertTrue(overlay.hasStandaloneReviewWindowForTest());

            overlay.onAccessibilityDisconnected();
            ShadowLooper.idleMainLooper();
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, disconnectOutcome.size());
            assertEquals(null, disconnectOutcome.get(0));
        } finally {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            overlay.onAccessibilityDisconnected();
            ShadowLooper.idleMainLooper();
            serviceController.destroy();
        }
    }
}
