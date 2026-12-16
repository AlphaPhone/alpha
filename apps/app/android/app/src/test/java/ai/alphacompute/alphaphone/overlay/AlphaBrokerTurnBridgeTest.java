package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.Context;
import ai.alphacompute.ipc.IAlphaAgentBroker;
import android.os.Binder;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import java.time.Duration;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import java.util.concurrent.atomic.AtomicInteger;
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
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowKeyguardManager;
import org.robolectric.shadows.ShadowSettings;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaBrokerTurnBridgeTest {
    private static final String CALLER_DRIVE_TURN = "11111111-2222-4333-8444-555555555555";

    @Test
    public void retiringAChatTurnUsesSynchronousBinderSoCoreCanIdentifyTheCallingProcess() throws Exception {
        List<String> retired = new ArrayList<>();
        Binder endpoint = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                assertEquals(0, flags & IBinder.FLAG_ONEWAY);
                assertNotNull(reply);
                data.enforceInterface("ai.alphacompute.ipc.IAlphaAgentBroker");
                retired.add(data.readString() + "/" + data.readBoolean());
                reply.writeNoException();
                return true;
            }
        };
        IAlphaAgentBroker broker = IAlphaAgentBroker.Stub.asInterface(endpoint);
        broker.retireChatTurn("first", false);
        assertEquals(List.of("first/false"), retired);
        broker.retireChatTurn("second", true);
        assertEquals(List.of("first/false", "second/true"), retired);
    }

    private static final String CONV_ID = "11111111-2222-4333-8444-555555555555";
    private static final String ROOM_ID = "room-drive-1";
    private static final String TEST_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String TEST_AGENT_ID = "agent-broker-1";
    private static final String TEST_ENROLLMENT_ID = "enroll-broker-1";
    private static final String ASSISTANT_CALLER = "ai.alphacompute.native.assistant";
    private static final AlphaBrokerTurnBridge.TurnScope DEFAULT_SCOPE = new AlphaBrokerTurnBridge.TurnScope(
        ASSISTANT_CALLER,
        new AlphaAgentService.Session(1L, "owner-alpha-1")
    );

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void reviewedCalendarReadsFollowTheCallerAndLiveTurnEvenWithDirectInputDisabled() {
        var visible = new AtomicBoolean(true);
        var sensitive = new AtomicBoolean();
        var bridge = new AlphaBrokerTurnBridge(null, null, null, metadata -> sensitive.get(),
            () -> () -> false, () -> () -> false, caller -> new AlphaHeadlessDeviceActionClient.CalendarReadSource(
                visible::get, () -> AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE.equals(caller)));
        assertNull(bridge.captureCalendarRead(DEFAULT_SCOPE, () -> true));
        for (String caller : List.of(ASSISTANT_CALLER, AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE)) {
            var scope = new AlphaBrokerTurnBridge.TurnScope(caller, DEFAULT_SCOPE.session(), caller, false);
            var turn = bridge.beginChatTurn(scope, "POST", "/api/conversations/" + CONV_ID + "/messages", "current");
            var read = bridge.captureCalendarRead(scope, turn.current());
            assertNotNull(read);
            assertTrue(read.current().getAsBoolean());
            assertEquals(!ASSISTANT_CALLER.equals(caller), read.availability().getAsBoolean());
            sensitive.set(true);
            assertFalse(read.current().getAsBoolean());
            assertNull(bridge.captureCalendarRead(scope, turn.current()));
            sensitive.set(false);
            visible.set(false);
            assertFalse(read.current().getAsBoolean());
            visible.set(true);
            bridge.retireChatTurn(caller, "current", true);
            assertFalse(read.current().getAsBoolean());
            assertNull(bridge.captureCalendarRead(scope, turn.current()));
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void availabilitySurfaceMetadataMarksUnverifiedSurfacesAndStripsSpoofedFlags() throws Exception {
        var payload = new JSONObject().put("text", "Am I free tomorrow?");
        AlphaOverlayChatClient.attachCalendarAvailabilitySurfaceMetadata(payload, null);
        assertTrue(payload.getJSONObject("metadata").getBoolean("calendarAvailabilityUnverified"));

        var unverified = new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> false);
        payload = new JSONObject().put("text", "Am I free?").put("metadata", new JSONObject().put("calendarAvailabilityUnverified", false));
        AlphaOverlayChatClient.attachCalendarAvailabilitySurfaceMetadata(payload, unverified);
        assertTrue(payload.getJSONObject("metadata").getBoolean("calendarAvailabilityUnverified"));

        var verified = new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> true);
        AlphaOverlayChatClient.attachCalendarAvailabilitySurfaceMetadata(payload, verified);
        assertFalse(payload.getJSONObject("metadata").has("calendarAvailabilityUnverified"));

        var throwing = new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> {
            throw new IllegalStateException("unavailable");
        });
        AlphaOverlayChatClient.attachCalendarAvailabilitySurfaceMetadata(payload, throwing);
        assertTrue(payload.getJSONObject("metadata").getBoolean("calendarAvailabilityUnverified"));
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test public void onlyAnOwnerMarkedPlainRequestFromItsOwnClientCanOpenCalendarDirectly() throws Exception {
        for (String caller : List.of(ASSISTANT_CALLER, "ai.alphacompute.os.overlay")) {
            boolean sheet = !caller.equals(ASSISTANT_CALLER);
            var metadata = new JSONObject().put("source", sheet ? "os-overlay" : "native-assistant");
            var payload = new JSONObject().put("metadata", metadata);
            var scope = new AlphaBrokerTurnBridge.TurnScope(caller, DEFAULT_SCOPE.session(), caller, true);
            assertTrue(AlphaBrokerTurnBridge.directCalendarInput(scope, payload));
            assertFalse(AlphaBrokerTurnBridge.directCalendarInput(
                new AlphaBrokerTurnBridge.TurnScope(caller, DEFAULT_SCOPE.session(), caller, false), payload));
            for (String key : List.of("askBeforeActing", "quote", "pendingReviews", "attachments", "reviewedEmail")) {
                metadata.put(key, true);
                assertFalse(AlphaBrokerTurnBridge.directCalendarInput(scope, payload));
                metadata.remove(key);
            }
            assertFalse(AlphaBrokerTurnBridge.directCalendarInput(scope, payload.put("images", new JSONArray())));
            payload.remove("images");
            metadata.put("source", sheet ? "native-assistant" : "os-overlay");
            assertFalse(AlphaBrokerTurnBridge.directCalendarInput(scope, payload));
        }
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test @Config(manifest = Config.NONE, sdk = 35)
    public void calendarKeepsTheReviewWhenTurningAskFirstOffFailedToReachDisk() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        String choices = AlphaIpcContract.KEY_PREFERENCES;
        String off = "{\"askFirst\":false}";
        var request = new AlphaHeadlessDeviceActionClient.CalendarRequest(
            "00000000-1234-4abc-9000-000000000001", CONV_ID, 1L, TEST_AGENT_ID, "owner", TEST_ENROLLMENT_ID, null, null,
            java.util.Set.of("calendar.edit-draft.v1"));
        var session = DEFAULT_SCOPE.session();
        assertNull(AlphaPreferencesProvider.readForCore(app, choices));
        assertTrue(request.addressedTo(session, ASSISTANT_CALLER, true, null).destination().directAllowed());
        assertTrue(AlphaPreferencesProvider.writeForCore(app, choices, "{\"askFirst\":true}"));
        Path file = app.getDataDir().toPath().resolve("shared_prefs/alpha-shared-preferences.xml");
        Path previous = file.resolveSibling("previous-choices.xml");
        Path backup = file.resolveSibling(file.getFileName() + ".bak");
        Files.move(file, previous);
        Files.copy(previous, backup);
        Files.createDirectory(file);
        Path blocked = Files.createFile(file.resolve("blocked"));
        try {
            assertFalse(AlphaPreferencesProvider.writeForCore(app, choices, off));
            assertEquals(off, AlphaPreferencesProvider.readForCore(app, choices));
            var held = request.addressedTo(session, ASSISTANT_CALLER, true, null);
            assertEquals(session, held.destination().session());
            assertFalse(held.destination().directAllowed());
        } finally {
            Files.delete(blocked);
            Files.delete(file);
            Files.delete(backup);
            Files.move(previous, file);
            assertTrue(AlphaPreferencesProvider.writeForCore(app, choices, off));
        }
        assertTrue(request.addressedTo(session, ASSISTANT_CALLER, true, null).destination().directAllowed());
    }

    private record RecordedReview(
        String reviewId,
        String kind,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        Consumer<Boolean> choose
    ) {}

    static AgentChannel channelWithRoutes(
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
    public void issuedDeviceRpcCannotReachAnotherServingEpochOnTheSameChannel() throws Exception {
        var calls = new AtomicInteger();
        String context = AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT;
        var channel = channelWithRoutes("[{\"method\":\"GET\",\"path\":\"" + context + "\"}]", null, (path, payload) -> {
            calls.incrementAndGet();
            return new JSONObject();
        });
        var exec = Executors.newSingleThreadExecutor();
        try {
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null,
                new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                    @Override public boolean isAppInstalled(String key) { return false; }
                    @Override public boolean openComposeDraft(String number, String name, String body) { return false; }
                }, exec);
            var old = client.rpcForChannel(channel, 1L);
            assertNotNull(old.request("GET", context, null, Map.of()).get(5, TimeUnit.SECONDS));
            assertTrue(channel.retire(1L));
            assertTrue(channel.open(2L, "broker-turn-bridge-token-2", Path.of("/tmp/alpha-broker-turn-bridge-test.sock")));
            assertNull(old.request("GET", context, null, Map.of()).get(5, TimeUnit.SECONDS));
            assertNotNull(client.rpcForChannel(channel, 2L).request("GET", context, null, Map.of()).get(5, TimeUnit.SECONDS));
            assertEquals(2, calls.get());
        } finally {
            channel.retire(channel.policy().servingEpoch());
            exec.shutdownNow();
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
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
                DEFAULT_SCOPE,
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

                prepared.onTurnComplete(channel, 200, replyBytes, () -> true);
                assertTrue(emailShown.await(5, TimeUnit.SECONDS));
                assertTrue(slackShown.await(5, TimeUnit.SECONDS));
                assertTrue(smsShown.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("alex@example.com"), launchedComposeTo);
            }

            byte[] followUpBody = new JSONObject()
                .put("text", "Approve that Slack draft")
                .put("metadata", new JSONObject().put("driveReviewTurn", CALLER_DRIVE_TURN))
                .toString()
                .getBytes(StandardCharsets.UTF_8);
            try (AlphaBrokerTurnBridge.PreparedTurn second = bridge.prepareTurn(
                DEFAULT_SCOPE,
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
                DEFAULT_SCOPE,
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
                assertTrue(sensitiveMeta == null || !sensitiveMeta.has("driveReviewTurn"));
            }

            var stale = coordinator.captureSnapshot(false);
            assertTrue(stale.containsId("slack:slack-draft-1"));
            byte[] replay = new JSONObject().put("text", "New conversation")
                .put("metadata", new JSONObject().put("pendingReviews", stale.toJsonArray())
                    .put("driveReviewTurn", CALLER_DRIVE_TURN))
                .toString().getBytes(StandardCharsets.UTF_8);
            try (var other = bridge.prepareTurn(DEFAULT_SCOPE, null, "POST",
                "/api/conversations/22222222-3333-4444-8555-666666666666/messages",
                replay, Map.of(), "alpha-headless-client-4", false, () -> true)) {
                var outgoing = new JSONObject(new String(other.body(), StandardCharsets.UTF_8));
                assertFalse(outgoing.getJSONObject("metadata").has("pendingReviews"));
                assertFalse(outgoing.getJSONObject("metadata").has("driveReviewTurn"));
                assertTrue(coordinator.captureSnapshot(false).isEmpty());
            }
        } finally {
            coordinator.close();
            deviceClient.close();
            exec.shutdownNow();
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void onlyAConfirmedStreamReplyMayDecideAnExistingCard() throws Exception {
        AgentChannel channel = channelWithRoutes("[{\"method\":\"GET\",\"path\":\"/api/approvals\"}]", null,
            (route, payload) -> null);
        List<String> opened = new CopyOnWriteArrayList<>();
        var coordinator = new AlphaHeadlessReviewCoordinator(true, null,
            (to, cc, subject, body) -> opened.addAll(to), null);
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter =
            (id, kind, title, detail, approve, cancel, choose) -> {};
        var bridge = new AlphaBrokerTurnBridge(null, coordinator, presenter, metadata -> false);
        try {
            assertTrue(coordinator.presentEmailDraft(new AlphaHeadlessReviewCoordinator.EmailDraft(
                "draft-1", List.of("alex@example.com"), List.of(), "Status", "Checking in"), presenter));
            var actions = new JSONArray().put(new JSONObject().put("action", "DECIDE_PENDING_REVIEW")
                .put("data", new JSONObject().put("reviewId", "email:draft-1").put("decision", "approve")));
            byte[] request = "{\"text\":\"Approve\"}".getBytes(StandardCharsets.UTF_8);
            try (var unknown = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                "/api/conversations/unbound/messages", request, Map.of(), "assistant", false, () -> true)) {
                assertSame(request, unknown.body());
                assertTrue(unknown.headers().isEmpty());
                assertNull(unknown.browserReviewer());
            }
            for (JSONObject incomplete : List.of(new JSONObject().put("type", "reply_ready"),
                new JSONObject().put("provisional", true), new JSONObject().put("failureKind", "timeout"),
                new JSONObject().put("type", "error"), new JSONObject().put("cutOffEffect", "applied"))) {
                try (var turn = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                    "/api/conversations/" + CONV_ID + "/messages", request, Map.of(), "assistant", false, () -> true)) {
                    turn.onTurnComplete(channel, 200, incomplete.put("actionResults", actions).toString().getBytes(StandardCharsets.UTF_8), () -> true);
                    assertTrue(opened.isEmpty());
                }
            }
            String ready = "data: " + new JSONObject().put("type", "reply_ready").put("actionResults", actions) + "\n\n";
            String done = "data: " + new JSONObject().put("type", "done").put("actionResults", actions);
            for (String frames : List.of(
                ready,
                "data: " + new JSONObject().put("type", "done").put("provisional", true).put("actionResults", actions),
                ready + "data: {\"type\":\"error\"}\n\n" + done,
                ready + "data: " + new JSONObject().put("type", "done").put("failureKind", "timeout").put("actionResults", actions),
                ready + "data: " + new JSONObject().put("type", "done").put("cutOffEffect", "applied").put("actionResults", actions),
                ready + done
            )) {
                assertTrue(opened.isEmpty());
                try (var turn = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                    "/api/conversations/" + CONV_ID + "/messages/stream", request,
                    Map.of(), "assistant", true, () -> true)) {
                    turn.onSseChunk(frames.getBytes(StandardCharsets.UTF_8));
                    turn.onTurnComplete(channel, 200, null, () -> true);
                }
            }
            assertEquals(List.of("alex@example.com"), opened);
        } finally {
            coordinator.close();
            channel.retire(1L);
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
            bridge.recordConversationRooms(DEFAULT_SCOPE, convReply);
            assertEquals(ROOM_ID, bridge.cachedRoomId(DEFAULT_SCOPE, CONV_ID));

            byte[] turnBody = new JSONObject()
                .put("text", "List my Drive files")
                .put("metadata", new JSONObject().put("driveReviewTurn", CALLER_DRIVE_TURN))
                .toString()
                .getBytes(StandardCharsets.UTF_8);

            try (AlphaBrokerTurnBridge.PreparedTurn streamed = bridge.prepareTurn(
                DEFAULT_SCOPE,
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
                assertFalse(CALLER_DRIVE_TURN.equals(driveTurn));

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

    private static AlphaBrokerTurnBridge.PreparedTurn conversationTurn(AlphaBrokerTurnBridge bridge, String id) {
        return bridge.prepareTurn(DEFAULT_SCOPE, null, "POST", "/api/conversations/" + id + "/messages",
            "{\"text\":\"Open this page\"}".getBytes(StandardCharsets.UTF_8), Map.of(), "assistant", false, () -> true);
    }

    // spec/app/assistant/index.md, "Every message asked is posted exactly once, under a new ticket, whoever gave the text, with the screen showing and never a sensitive one"
    @Test
    public void supersededSendCannotOfferAReviewEvenIfTheOlderWorkerStartsLast() throws Exception {
        List<Consumer<Boolean>> cards = new ArrayList<>();
        List<Boolean> answers = new ArrayList<>();
        var bridge = new AlphaBrokerTurnBridge(null, null,
            (id, kind, title, detail, approve, cancel, choose) -> cards.add(choose), metadata -> false);
        var path = "/api/conversations/" + CONV_ID + "/messages";
        var first = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", path, "first");
        var next = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", path + "/stream", "next");
        assertFalse(first.current().getAsBoolean());
        assertTrue(first.samePage().getAsBoolean());
        byte[] body = "{\"text\":\"Open this page\"}".getBytes(StandardCharsets.UTF_8);
        try (var live = bridge.prepareTurn(DEFAULT_SCOPE, null, "POST", path + "/stream",
                 body, Map.of(), "assistant", true, () -> true, next);
             var late = bridge.prepareTurn(DEFAULT_SCOPE, null, "POST", path,
                 body, Map.of(), "assistant", false, () -> true, first)) {
            late.browserReviewer().review("Open?", "Old", "Open", "Cancel", answers::add);
            assertTrue(cards.isEmpty());
            assertTrue(next.current().getAsBoolean());
            live.browserReviewer().review("Open?", "New", "Open", "Cancel", answers::add);
            assertEquals(1, cards.size());
            bridge.retireChatTurn(ASSISTANT_CALLER, "first", true);
            bridge.retireChatTurn("other-app", "next", true);
            assertTrue(next.current().getAsBoolean());
            bridge.retireChatTurn(ASSISTANT_CALLER, "next", true);
            assertFalse(first.samePage().getAsBoolean());
            assertFalse(next.current().getAsBoolean());
            cards.get(0).accept(true);
            assertEquals(java.util.Arrays.asList(null, null), answers);
            assertSame(body, live.body());
        }
    }

    @Test
    public void earlyRetirementAndAccountReplacementNeverReviveAnOldTurn() {
        var bridge = new AlphaBrokerTurnBridge(null, null, null, metadata -> false);
        var path = "/api/conversations/" + CONV_ID + "/messages";
        var old = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", path, "old");
        bridge.retireChatTurn(ASSISTANT_CALLER, "old", false);
        assertFalse(old.current().getAsBoolean());
        assertTrue(old.samePage().getAsBoolean());
        bridge.retireChatTurn(ASSISTANT_CALLER, "already-left", true);
        var live = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", path, "current");
        assertFalse(bridge.beginChatTurn(DEFAULT_SCOPE, "POST", path, "already-left").current().getAsBoolean());
        assertTrue(live.current().getAsBoolean());
        assertFalse(bridge.beginChatTurn(DEFAULT_SCOPE, "GET", path, "read").current().getAsBoolean());
        assertTrue(live.current().getAsBoolean());
        var other = new AlphaBrokerTurnBridge.TurnScope(ASSISTANT_CALLER, new AlphaAgentService.Session(2L, "owner-2"));
        var replacement = bridge.beginChatTurn(other, "POST", path, "other");
        assertFalse(old.samePage().getAsBoolean());
        assertFalse(live.samePage().getAsBoolean());
        assertTrue(replacement.current().getAsBoolean());
        bridge.clearSessionState();
        assertFalse(replacement.current().getAsBoolean());
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test
    public void returningToTheSameConversationCannotReviveAnEarlierBrowserChoice() {
        List<Consumer<Boolean>> cards = new ArrayList<>();
        List<Boolean> choices = new ArrayList<>();
        var bridge = new AlphaBrokerTurnBridge(null, null,
            (id, kind, title, detail, approve, cancel, choose) -> cards.add(choose), metadata -> false);
        try (var first = conversationTurn(bridge, CONV_ID)) {
            first.browserReviewer().review("Open?", "https://example.com", "Open", "Cancel", choices::add);
            assertEquals(1, cards.size());
            try (var other = conversationTurn(bridge, "22222222-3333-4444-8555-666666666666");
                 var returned = conversationTurn(bridge, CONV_ID)) {
                cards.get(0).accept(true);
                first.browserReviewer().review("Open?", "https://example.com/old", "Open", "Cancel", choices::add);
                assertEquals(1, cards.size());
                returned.browserReviewer().review("Open?", "https://example.com/new", "Open", "Cancel", choices::add);
                assertEquals(2, cards.size());
                cards.get(1).accept(true);
                assertEquals(java.util.Arrays.asList(null, null, true), choices);
            }
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void standaloneReviewCardDismissesOnProtectedSurfaceLockScreenAndHostDisconnect() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Application app = RuntimeEnvironment.getApplication();
        ShadowKeyguardManager keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        AlphaAccessibilityService.setOverlayLifecycleListener(null);
        ServiceController<AlphaAccessibilityService> serviceController =
            Robolectric.buildService(AlphaAccessibilityService.class).create();
        AlphaAccessibilityService accessibilityService = serviceController.get();
        ReflectionHelpers.callInstanceMethod(accessibilityService, "onServiceConnected");
        assertSame(accessibilityService, AlphaAccessibilityService.live());
        boolean serviceDestroyed = false;
        Constructor<AlphaFloatingOverlayController> ctor =
            AlphaFloatingOverlayController.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        AlphaFloatingOverlayController overlay = ctor.newInstance(app);
        try {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            ExecutorService envExec = ReflectionHelpers.getField(accessibilityService, "overlayEnvExecutor");
            if (envExec != null) {
                envExec.submit(() -> {}).get(2, TimeUnit.SECONDS);
            }
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, false);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

            AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = overlay.externalReviewPresenter();

            List<Boolean> retired = new ArrayList<>();
            presenter.showReview("before-switch", "email", "Open?", "Old owner's email", "Open", "Cancel", retired::add);
            overlay.onResidentChanged();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, retired.size());
            assertNull(retired.get(0));

            var bridge = new AlphaBrokerTurnBridge(null, null, presenter, metadata -> false);
            try (var first = conversationTurn(bridge, CONV_ID)) {
                first.browserReviewer().review("Open?", "https://example.com/old", "Open", "Cancel", retired::add);
                try (var other = conversationTurn(bridge, "22222222-3333-4444-8555-666666666666");
                     var returned = conversationTurn(bridge, CONV_ID)) {
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
                    assertFalse(overlay.hasStandaloneReviewWindowForTest());
                    assertEquals(2, retired.size());
                    assertNull(retired.get(1));
                }
            }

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
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertTrue(overlay.hasStandaloneReviewWindowForTest());

            overlay.onForegroundWindowChanged("ai.alphacompute.native.wallet", "WalletActivity", true, false);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, sensitiveOutcome.size());
            assertEquals(null, sensitiveOutcome.get(0));

            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, false);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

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
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertTrue(overlay.hasStandaloneReviewWindowForTest());

            keyguard.setKeyguardLocked(true);
            overlay.applyVisibilityState();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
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
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, blockedWhileLocked.size());
            assertEquals(null, blockedWhileLocked.get(0));

            keyguard.setKeyguardLocked(false);
            overlay.applyVisibilityState();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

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
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertTrue(overlay.hasStandaloneReviewWindowForTest());
            assertSame(accessibilityService, AlphaAccessibilityService.live());

            serviceController.destroy();
            serviceDestroyed = true;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertNull(AlphaAccessibilityService.live());
            assertFalse(overlay.hasStandaloneReviewWindowForTest());
            assertEquals(1, disconnectOutcome.size());
            assertEquals(null, disconnectOutcome.get(0));
        } finally {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            if (!serviceDestroyed) {
                serviceController.destroy();
            }
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            AlphaAccessibilityService.setOverlayLifecycleListener(null);
            overlay.chatClientForTest().close();
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void reusedConversationIdAcrossChangedOwnerOrSessionNeverResolvesOldDriveRoom() throws Exception {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        AtomicInteger driveCalls = new AtomicInteger();
        String rendererRoutes = "[{\"method\":\"GET\",\"path\":\"/api/status\"}]";
        String nativeRoutes = "[{\"method\":\"POST\",\"path\":\"/api/alpha-runtime/drive-review\"}]";
        AgentChannel channel = channelWithRoutes(rendererRoutes, nativeRoutes, (routePath, payload) -> {
            if ("/api/alpha-runtime/drive-review".equals(routePath)) {
                driveCalls.incrementAndGet();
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
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter =
            (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> choose.accept(null);

        try {
            AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(null, coordinator, presenter, metadata -> false);
            AlphaBrokerTurnBridge.TurnScope ownerOne = new AlphaBrokerTurnBridge.TurnScope(
                ASSISTANT_CALLER,
                new AlphaAgentService.Session(1L, "owner-one")
            );
            AlphaBrokerTurnBridge.TurnScope otherCaller = new AlphaBrokerTurnBridge.TurnScope(
                "ai.alphacompute.native.notes",
                new AlphaAgentService.Session(1L, "owner-one")
            );
            AlphaBrokerTurnBridge.TurnScope ownerTwo = new AlphaBrokerTurnBridge.TurnScope(
                ASSISTANT_CALLER,
                new AlphaAgentService.Session(1L, "owner-two")
            );
            AlphaBrokerTurnBridge.TurnScope nextSession = new AlphaBrokerTurnBridge.TurnScope(
                ASSISTANT_CALLER,
                new AlphaAgentService.Session(2L, "owner-one")
            );

            byte[] convReply = new JSONObject()
                .put("conversation", new JSONObject().put("id", CONV_ID).put("roomId", ROOM_ID))
                .toString()
                .getBytes(StandardCharsets.UTF_8);
            bridge.recordConversationRooms(ownerOne, convReply);
            assertEquals(ROOM_ID, bridge.cachedRoomId(ownerOne, CONV_ID));
            assertEquals("", bridge.cachedRoomId(otherCaller, CONV_ID));

            byte[] turnBody = new JSONObject()
                .put("text", "List my Drive files")
                .put("metadata", new JSONObject().put("driveReviewTurn", CALLER_DRIVE_TURN))
                .toString()
                .getBytes(StandardCharsets.UTF_8);

            assertEquals("", bridge.cachedRoomId(ownerTwo, CONV_ID));
            try (AlphaBrokerTurnBridge.PreparedTurn crossOwner = bridge.prepareTurn(
                ownerTwo,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages/stream",
                turnBody,
                Map.of(),
                "alpha-headless-cross-owner",
                true,
                () -> true
            )) {
                JSONObject outgoing = new JSONObject(new String(crossOwner.body(), StandardCharsets.UTF_8));
                JSONObject meta = outgoing.optJSONObject("metadata");
                assertTrue(meta == null || !meta.has("driveReviewTurn"));
                String sse = "data: " + new JSONObject().put("type", "tool").put("name", "DRIVE_LIST_FILES") + "\n\n";
                crossOwner.onSseChunk(sse.getBytes(StandardCharsets.UTF_8));
            }
            assertEquals("", bridge.cachedRoomId(ownerOne, CONV_ID));

            bridge.recordConversationRooms(ownerOne, convReply);
            assertEquals(ROOM_ID, bridge.cachedRoomId(ownerOne, CONV_ID));
            try (AlphaBrokerTurnBridge.PreparedTurn nextEpoch = bridge.prepareTurn(
                nextSession,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages/stream",
                turnBody,
                Map.of(),
                "alpha-headless-next-epoch",
                true,
                () -> true
            )) {
                JSONObject outgoing = new JSONObject(new String(nextEpoch.body(), StandardCharsets.UTF_8));
                JSONObject meta = outgoing.optJSONObject("metadata");
                assertTrue(meta == null || !meta.has("driveReviewTurn"));
                String sse = "data: " + new JSONObject().put("type", "tool").put("name", "DRIVE_LIST_FILES") + "\n\n";
                nextEpoch.onSseChunk(sse.getBytes(StandardCharsets.UTF_8));
            }
            assertEquals("", bridge.cachedRoomId(ownerOne, CONV_ID));
            assertEquals(0, driveCalls.get());
        } finally {
            coordinator.close();
            exec.shutdownNow();
            channel.retire(1L);
        }
    }

    @Test
    public void recordConversationRoomsRetainsNewestEntriesAndPinsPriorityConversationWhenListingExceedsCap() throws Exception {
        AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(null, null, null, meta -> false);
        JSONArray list = new JSONArray();
        for (int i = 0; i < 90; i++) {
            list.put(new JSONObject()
                .put("id", String.format("00000000-0000-4000-8000-%012d", i))
                .put("roomId", String.format("aaaaaaaa-0000-4000-8000-%012d", i)));
        }
        byte[] body = new JSONObject().put("conversations", list).toString().getBytes(StandardCharsets.UTF_8);

        bridge.recordConversationRooms(DEFAULT_SCOPE, body);
        assertEquals("aaaaaaaa-0000-4000-8000-000000000000", bridge.cachedRoomId(DEFAULT_SCOPE, "00000000-0000-4000-8000-000000000000"));
        assertEquals("aaaaaaaa-0000-4000-8000-000000000063", bridge.cachedRoomId(DEFAULT_SCOPE, "00000000-0000-4000-8000-000000000063"));
        assertEquals("", bridge.cachedRoomId(DEFAULT_SCOPE, "00000000-0000-4000-8000-000000000089"));

        bridge.recordConversationRooms(DEFAULT_SCOPE, body, "00000000-0000-4000-8000-000000000080");
        assertEquals("aaaaaaaa-0000-4000-8000-000000000080", bridge.cachedRoomId(DEFAULT_SCOPE, "00000000-0000-4000-8000-000000000080"));
        assertEquals("aaaaaaaa-0000-4000-8000-000000000000", bridge.cachedRoomId(DEFAULT_SCOPE, "00000000-0000-4000-8000-000000000000"));
    }

    @Test
    public void askFirstOffBlocksCalendarDirectOpenAfterForegroundOrSensitiveTransition() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Application app = RuntimeEnvironment.getApplication();
        ShadowKeyguardManager keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        ShadowSettings.setCanDrawOverlays(true);
        Constructor<AlphaFloatingOverlayController> ctor =
            AlphaFloatingOverlayController.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        AlphaFloatingOverlayController overlay = ctor.newInstance(app);

        ExecutorService exec = Executors.newSingleThreadExecutor();
        AtomicReference<String> activeProposalId = new AtomicReference<>("prop-cal-live");
        AtomicReference<String> activeMessageId = new AtomicReference<>("msg-cal-live");
        AtomicInteger calendarDraftsLaunched = new AtomicInteger();
        CountDownLatch directLaunchLatch = new CountDownLatch(1);
        CountDownLatch reviewCardShownLatch = new CountDownLatch(1);
        List<String> reviewedKinds = new CopyOnWriteArrayList<>();

        String rendererRoutes = "["
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/capabilities\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/context\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/register\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/proposals\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/decision\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/claim\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/result\"}"
            + "]";

        AgentChannel channel = channelWithRoutes(rendererRoutes, null, (routePath, payload) -> {
            try {
                if (routePath.equals("/api/client-devices/capabilities")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", "identity-cal-1")
                        .put("deviceActions", new JSONObject()
                            .put("protocol", 1)
                            .put("capabilities", new JSONArray()
                                .put(AlphaHeadlessDeviceActionClient.CAP_CALENDAR_DRAFT_V1)
                                .put(AlphaHeadlessDeviceActionClient.CAP_CALENDAR_EDIT_DRAFT_V1)))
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
                if (routePath.startsWith("/api/client-devices/proposals") && !routePath.contains("/decision") && !routePath.contains("/claim") && !routePath.contains("/result")) {
                    JSONObject calOp = new JSONObject()
                        .put("type", "calendar_create_local")
                        .put("fields", new JSONObject()
                            .put("title", "Team Sync")
                            .put("start", "2099-01-01T15:00:00Z")
                            .put("end", "2099-01-01T16:00:00Z"));
                    JSONObject proposal = new JSONObject()
                        .put("id", activeProposalId.get())
                        .put("digest", "b".repeat(64))
                        .put("state", "pending")
                        .put("expiresAt", "2099-01-01T00:00:00Z")
                        .put("payload", new JSONObject()
                            .put("action", "device_action")
                            .put("version", 1)
                            .put("installationId", TEST_AGENT_ID)
                            .put("enrollmentId", TEST_ENROLLMENT_ID)
                            .put("requestMessageId", activeMessageId.get())
                            .put("operation", calOp));
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("proposals", new JSONArray().put(proposal))
                        .toString());
                }
                if (routePath.contains("/decision")) {
                    return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
                }
                if (routePath.contains("/claim")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("claimed", true)
                        .put("proposal", new JSONObject()
                            .put("id", activeProposalId.get())
                            .put("state", "claimed")
                            .put("execution", new JSONObject().put("attemptId", "attempt-cal-1")))
                        .toString());
                }
                return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        });

        AlphaHeadlessDeviceActionClient deviceClient = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                @Override public boolean isAppInstalled(String appKey) {
                    return "calendar".equals(appKey);
                }

                @Override public boolean supportsCalendarReads() {
                    return true;
                }

                @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                    return false;
                }

                @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt openCalendarCreateDraft(
                    AlphaHeadlessDeviceActionClient.CalendarCreateLocalOperation op,
                    long servingEpoch
                ) {
                    calendarDraftsLaunched.incrementAndGet();
                    directLaunchLatch.countDown();
                    return new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
                        true,
                        "{\"view\":\"calendar\",\"route\":\"" + AlphaHeadlessDeviceActionClient.calendarDraftUri(op) + "\"}",
                        null
                    );
                }
            },
            exec,
            () -> false
        );

        AlphaHeadlessReviewCoordinator.ReviewPresenter recordingPresenter =
            (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                reviewedKinds.add(kind);
                reviewCardShownLatch.countDown();
                choose.accept(null);
            };

        try {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            overlay.onForegroundWindowChanged(ASSISTANT_CALLER, "AssistantActivity", false, false);
            overlay.attachFallbackService(app);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

            AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(
                deviceClient,
                null,
                recordingPresenter,
                metadata -> overlay.isSensitiveHidden(),
                overlay::captureBrokerDirectOpenSource
            );

            byte[] turnBody = new JSONObject()
                .put("text", "Add Team Sync tomorrow at 3pm")
                .toString()
                .getBytes(StandardCharsets.UTF_8);

            try (AlphaBrokerTurnBridge.PreparedTurn liveTurn = bridge.prepareTurn(
                DEFAULT_SCOPE,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                turnBody,
                Map.of(),
                "cal-live-1",
                false,
                () -> true
            )) {
                var submitted = new JSONObject(new String(liveTurn.body(), StandardCharsets.UTF_8));
                String id = submitted.getString("clientMessageId");
                assertEquals(id, java.util.UUID.fromString(id).toString());
                byte[] reply = directCalendarReply("msg-cal-live", "prop-cal-live");
                liveTurn.onTurnComplete(channel, 200, reply, () -> true);
                assertTrue(directLaunchLatch.await(5, TimeUnit.SECONDS));
                assertEquals(1, calendarDraftsLaunched.get());
            }

            activeProposalId.set("prop-cal-former-fg");
            activeMessageId.set("msg-cal-former-fg");
            try (AlphaBrokerTurnBridge.PreparedTurn formerForegroundTurn = bridge.prepareTurn(
                DEFAULT_SCOPE,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                new JSONObject(new String(turnBody, StandardCharsets.UTF_8)).put("clientMessageId", "existing-request")
                    .toString().getBytes(StandardCharsets.UTF_8),
                Map.of(),
                "cal-former-fg-1",
                false,
                () -> true
            )) {
                overlay.onForegroundWindowChanged("ai.alphacompute.native.notes", "NotesActivity", false, false);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
                var submitted = new JSONObject(new String(formerForegroundTurn.body(), StandardCharsets.UTF_8));
                assertEquals("existing-request", submitted.getString("clientMessageId"));
                byte[] reply = directCalendarReply("msg-cal-former-fg", "prop-cal-former-fg");
                formerForegroundTurn.onTurnComplete(channel, 200, reply, () -> true);
                assertTrue(reviewCardShownLatch.await(5, TimeUnit.SECONDS));
                assertEquals(1, calendarDraftsLaunched.get());
                assertTrue(reviewedKinds.contains(AlphaHeadlessDeviceActionClient.TRACKED_REVIEW_KIND));
            }

            overlay.onForegroundWindowChanged(ASSISTANT_CALLER, "AssistantActivity", false, false);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

            AlphaBrokerTurnBridge sensitiveOverlayBridge = new AlphaBrokerTurnBridge(
                deviceClient,
                null,
                overlay.externalReviewPresenter(),
                metadata -> overlay.isSensitiveHidden(),
                overlay::captureBrokerDirectOpenSource
            );
            activeProposalId.set("prop-cal-sensitive");
            activeMessageId.set("msg-cal-sensitive");
            try (AlphaBrokerTurnBridge.PreparedTurn sensitiveTransitionTurn = sensitiveOverlayBridge.prepareTurn(
                DEFAULT_SCOPE,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                turnBody,
                Map.of(),
                "cal-sensitive-1",
                false,
                () -> true
            )) {
                overlay.onForegroundWindowChanged("ai.alphacompute.native.wallet", "WalletActivity", true, false);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
                byte[] reply = directCalendarReply("msg-cal-sensitive", "prop-cal-sensitive");
                sensitiveTransitionTurn.onTurnComplete(channel, 200, reply, () -> true);
                exec.submit(() -> {}).get(5, TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
                assertEquals(1, calendarDraftsLaunched.get());
                assertFalse(overlay.hasStandaloneReviewWindowForTest());
            }
        } finally {
            deviceClient.close();
            exec.shutdownNow();
            channel.retire(1L);
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            overlay.detachFallbackService(app);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            ShadowSettings.setCanDrawOverlays(false);
            overlay.chatClientForTest().close();
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void askFirstOffInvalidatesStaleCalendarDraftWhenOwnerOrSessionChanges() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        AtomicBoolean sessionStillLive = new AtomicBoolean(true);
        AtomicBoolean flipSessionOnProposalPoll = new AtomicBoolean(false);
        AtomicReference<String> activeProposalId = new AtomicReference<>("prop-cal-stale-1");
        AtomicReference<String> activeMessageId = new AtomicReference<>("msg-cal-stale-1");
        AtomicInteger calendarDraftsLaunched = new AtomicInteger();
        AtomicInteger reviewCardsShown = new AtomicInteger();

        String rendererRoutes = "["
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/capabilities\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/context\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/register\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/proposals\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/decision\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/claim\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/result\"}"
            + "]";

        AgentChannel channel = channelWithRoutes(rendererRoutes, null, (routePath, payload) -> {
            try {
                if (routePath.equals("/api/client-devices/capabilities")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", "identity-cal-2")
                        .put("deviceActions", new JSONObject()
                            .put("protocol", 1)
                            .put("capabilities", new JSONArray()
                                .put(AlphaHeadlessDeviceActionClient.CAP_CALENDAR_DRAFT_V1)))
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
                if (routePath.startsWith("/api/client-devices/proposals") && !routePath.contains("/decision") && !routePath.contains("/claim") && !routePath.contains("/result")) {
                    if (flipSessionOnProposalPoll.get()) {
                        sessionStillLive.set(false);
                    }
                    JSONObject calOp = new JSONObject()
                        .put("type", "calendar_create_local")
                        .put("fields", new JSONObject()
                            .put("title", "Private Meeting")
                            .put("start", "2099-01-01T15:00:00Z")
                            .put("end", "2099-01-01T16:00:00Z"));
                    JSONObject proposal = new JSONObject()
                        .put("id", activeProposalId.get())
                        .put("digest", "c".repeat(64))
                        .put("state", "pending")
                        .put("expiresAt", "2099-01-01T00:00:00Z")
                        .put("payload", new JSONObject()
                            .put("action", "device_action")
                            .put("version", 1)
                            .put("installationId", TEST_AGENT_ID)
                            .put("enrollmentId", TEST_ENROLLMENT_ID)
                            .put("requestMessageId", activeMessageId.get())
                            .put("operation", calOp));
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("proposals", new JSONArray().put(proposal))
                        .toString());
                }
                if (routePath.contains("/decision")) {
                    return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
                }
                if (routePath.contains("/claim")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("claimed", true)
                        .put("proposal", new JSONObject()
                            .put("id", activeProposalId.get())
                            .put("state", "claimed")
                            .put("execution", new JSONObject().put("attemptId", "attempt-cal-2")))
                        .toString());
                }
                return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        });

        AlphaHeadlessDeviceActionClient deviceClient = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                @Override public boolean isAppInstalled(String appKey) {
                    return "calendar".equals(appKey);
                }

                @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                    return false;
                }

                @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt openCalendarCreateDraft(
                    AlphaHeadlessDeviceActionClient.CalendarCreateLocalOperation op,
                    long servingEpoch
                ) {
                    calendarDraftsLaunched.incrementAndGet();
                    return new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
                        true,
                        "{\"view\":\"calendar\",\"route\":\"" + AlphaHeadlessDeviceActionClient.calendarDraftUri(op) + "\"}",
                        null
                    );
                }
            },
            exec,
            () -> false
        );

        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter =
            (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                reviewCardsShown.incrementAndGet();
                choose.accept(Boolean.TRUE);
            };

        try {
            AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(
                deviceClient,
                null,
                presenter,
                metadata -> false,
                () -> () -> true
            );
            AlphaBrokerTurnBridge.TurnScope ownerOne = new AlphaBrokerTurnBridge.TurnScope(
                ASSISTANT_CALLER,
                new AlphaAgentService.Session(1L, "owner-one")
            );
            AlphaBrokerTurnBridge.TurnScope ownerTwo = new AlphaBrokerTurnBridge.TurnScope(
                ASSISTANT_CALLER,
                new AlphaAgentService.Session(1L, "owner-two")
            );
            byte[] turnBody = new JSONObject()
                .put("text", "Add Private Meeting tomorrow at 3pm")
                .toString()
                .getBytes(StandardCharsets.UTF_8);

            try (AlphaBrokerTurnBridge.PreparedTurn staleByOwnerSwitch = bridge.prepareTurn(
                ownerOne,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                turnBody,
                Map.of(),
                "cal-stale-owner-1",
                false,
                sessionStillLive::get
            )) {
                try (AlphaBrokerTurnBridge.PreparedTurn ignored = bridge.prepareTurn(
                    ownerTwo,
                    channel,
                    "POST",
                    "/api/conversations/" + CONV_ID + "/messages",
                    turnBody,
                    Map.of(),
                    "cal-new-owner-1",
                    false,
                    () -> true
                )) {
                }
                staleByOwnerSwitch.onTurnComplete(
                    channel, 200,
                    directCalendarReply("msg-cal-stale-1", "prop-cal-stale-1"),
                    () -> true
                );
                exec.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(0, calendarDraftsLaunched.get());
                assertEquals(0, reviewCardsShown.get());
            }

            activeProposalId.set("prop-cal-mid-poll");
            activeMessageId.set("msg-cal-mid-poll");
            sessionStillLive.set(true);
            flipSessionOnProposalPoll.set(true);
            try (AlphaBrokerTurnBridge.PreparedTurn midPollSessionSwitch = bridge.prepareTurn(
                ownerTwo,
                channel,
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                turnBody,
                Map.of(),
                "cal-mid-poll-1",
                false,
                sessionStillLive::get
            )) {
                midPollSessionSwitch.onTurnComplete(
                    channel, 200,
                    directCalendarReply("msg-cal-mid-poll", "prop-cal-mid-poll"),
                    sessionStillLive::get
                );
                exec.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(0, calendarDraftsLaunched.get());
                assertEquals(0, reviewCardsShown.get());
            }
        } finally {
            deviceClient.close();
            exec.shutdownNow();
            channel.retire(1L);
        }
    }

    // Bug 3A / D26: leaving a thread immediately dismisses visible standalone review cards.
    @Test
    public void retireChatTurnImmediatelyDismissesVisibleStandaloneReviewCard() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Application app = RuntimeEnvironment.getApplication();
        ShadowKeyguardManager keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        AlphaAccessibilityService.setOverlayLifecycleListener(null);
        ServiceController<AlphaAccessibilityService> serviceController =
            Robolectric.buildService(AlphaAccessibilityService.class).create();
        AlphaAccessibilityService accessibilityService = serviceController.get();
        ReflectionHelpers.callInstanceMethod(accessibilityService, "onServiceConnected");
        Constructor<AlphaFloatingOverlayController> ctor =
            AlphaFloatingOverlayController.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        AlphaFloatingOverlayController overlay = ctor.newInstance(app);
        try {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            ExecutorService envExec = ReflectionHelpers.getField(accessibilityService, "overlayEnvExecutor");
            if (envExec != null) envExec.submit(() -> {}).get(2, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, true);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

            var bridge = new AlphaBrokerTurnBridge(null, null, overlay.externalReviewPresenter(), metadata -> false);
            List<Boolean> answers = new ArrayList<>();
            String path = "/api/conversations/" + CONV_ID + "/messages";
            var chatTurn = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", path, "call-d31");
            try (var first = bridge.prepareTurn(DEFAULT_SCOPE, null, "POST", path,
                "{\"text\":\"Open example\"}".getBytes(StandardCharsets.UTF_8), Map.of(), "assistant", false, () -> true, chatTurn)) {
                first.browserReviewer().review("Open?", "https://example.com/d31", "Open", "Cancel", answers::add);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
                assertTrue(overlay.hasStandaloneReviewWindowForTest());

                bridge.retireChatTurn(ASSISTANT_CALLER, "call-d31", true);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
                assertFalse(overlay.hasStandaloneReviewWindowForTest());
                assertEquals(1, answers.size());
                assertNull(answers.get(0));
            }
        } finally {
            overlay.onAccessibilityDisconnected();
            serviceController.destroy();
            AlphaAccessibilityService.setOverlayLifecycleListener(null);
            ShadowChoreographer.setPaused(false);
        }
    }

    // Bug 3B / D26: unanswered proposal from Thread 1 never resurfaces when polling after Thread 2 completes.
    @Test
    public void staleCalendarCreateProposalFromEarlierThreadDoesNotResurfaceInNewThread() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        String convTwo = "22222222-3333-4444-8555-666666666666";
        var exec = Executors.newSingleThreadExecutor();
        String rendererRoutes = "["
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/capabilities\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/context\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/register\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/proposals\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/decision\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/claim\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/result\"}"
            + "]";
        AgentChannel channel = channelWithRoutes(rendererRoutes, null, (routePath, payload) -> {
            try {
                if (routePath.equals("/api/client-devices/capabilities")) {
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", "identity-d26")
                        .put("deviceActions", new JSONObject()
                            .put("protocol", 1)
                            .put("capabilities", new JSONArray()
                                .put(AlphaHeadlessDeviceActionClient.CAP_CALENDAR_DRAFT_V1)))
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
                    JSONObject calOp = new JSONObject()
                        .put("type", "calendar_create_local")
                        .put("fields", new JSONObject()
                            .put("title", "Old Thread Event")
                            .put("start", "2099-01-01T15:00:00Z")
                            .put("end", "2099-01-01T16:00:00Z"));
                    JSONObject proposal = new JSONObject()
                        .put("id", "prop-d31-stale")
                        .put("digest", "d".repeat(64))
                        .put("state", "pending")
                        .put("expiresAt", "2099-01-01T00:00:00Z")
                        .put("readReplyOrigin", new JSONObject()
                            .put("version", 1)
                            .put("requestId", "req-d31")
                            .put("conversationId", CONV_ID)
                            .put("inReplyTo", "msg-d31"))
                        .put("payload", new JSONObject()
                            .put("action", "device_action")
                            .put("version", 1)
                            .put("installationId", TEST_AGENT_ID)
                            .put("enrollmentId", TEST_ENROLLMENT_ID)
                            .put("requestMessageId", "msg-d31")
                            .put("operation", calOp));
                    return new JSONObject().put("status", 200).put("body", new JSONObject()
                        .put("proposals", new JSONArray().put(proposal))
                        .toString());
                }
                return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        });
        AlphaHeadlessDeviceActionClient deviceClient = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                @Override public boolean isAppInstalled(String appKey) { return "calendar".equals(appKey); }
                @Override public boolean supportsCalendarReads() { return true; }
                @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) { return false; }
            },
            exec,
            () -> true
        );
        AtomicInteger shownCount = new AtomicInteger();
        AtomicReference<Consumer<Boolean>> pendingChoose = new AtomicReference<>();
        CountDownLatch firstShown = new CountDownLatch(1);
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = new AlphaHeadlessReviewCoordinator.ReviewPresenter() {
            @Override public void showReview(
                String reviewId, String kind, String title, String detail,
                String approveLabel, String cancelLabel, Consumer<Boolean> choose
            ) {
                shownCount.incrementAndGet();
                pendingChoose.set(choose);
                firstShown.countDown();
            }

            @Override public void pruneInactiveReviews() {
                Consumer<Boolean> active = pendingChoose.get();
                if (active != null && !AlphaBrokerTurnBridge.reviewCurrent(active) && pendingChoose.compareAndSet(active, null)) {
                    active.accept(null);
                }
            }
        };
        try {
            var bridge = new AlphaBrokerTurnBridge(deviceClient, null, presenter, metadata -> false);
            byte[] askBody = "{\"text\":\"Add event\"}".getBytes(StandardCharsets.UTF_8);
            var turn1 = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", "/api/conversations/" + CONV_ID + "/messages", "call-1");
            try (var first = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                "/api/conversations/" + CONV_ID + "/messages", askBody, Map.of(), "assistant", false, () -> true, turn1)) {
                first.onTurnComplete(channel, 200, directCalendarReply("msg-d31", "prop-d31-stale"), () -> true);
                assertTrue(firstShown.await(5, TimeUnit.SECONDS));
                assertEquals(1, shownCount.get());
            }

            // Leave Thread 1 without answering the card -> card is dismissed (UNREVIEWED) and proposal remains pending on server.
            bridge.retireChatTurn(ASSISTANT_CALLER, "call-1", true);
            exec.submit(() -> {}).get(5, TimeUnit.SECONDS);

            // Thread 2 completes a normal turn; stale Thread 1 proposal MUST NOT resurface.
            var turn2 = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", "/api/conversations/" + convTwo + "/messages", "call-2");
            try (var second = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                "/api/conversations/" + convTwo + "/messages", "{\"text\":\"Hello\"}".getBytes(StandardCharsets.UTF_8),
                Map.of(), "assistant", false, () -> true, turn2)) {
                byte[] plainReply = new JSONObject()
                    .put("userMessageId", "msg-thread-2")
                    .put("messageId", "reply-thread-2")
                    .put("text", "Hi there")
                    .put("actionResults", new JSONArray())
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
                second.onTurnComplete(channel, 200, plainReply, () -> true);
                exec.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(1, shownCount.get());
            }
        } finally {
            deviceClient.close();
            exec.shutdownNow();
            channel.retire(1L);
        }
    }

    // Bug 3C: repeated blocked-app callbacks on AssistantActivity must not invalidate calendar read / direct-open capture.
    @Test
    public void assistantBlockedTargetWindowCallbacksKeepCalendarReadSourceLiveUntilLeavingAssistant() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Application app = RuntimeEnvironment.getApplication();
        ShadowKeyguardManager keyguard = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        Constructor<AlphaFloatingOverlayController> ctor =
            AlphaFloatingOverlayController.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        AlphaFloatingOverlayController overlay = ctor.newInstance(app);
        try {
            keyguard.setIsDeviceLocked(false);
            keyguard.setKeyguardLocked(false);
            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, true);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));

            var source = overlay.captureBrokerCalendarRead("ai.alphacompute.native.assistant");
            assertNotNull(source);
            assertTrue(source.current().getAsBoolean());

            // Simulate repeated Accessibility callbacks (IME/layout churn) while staying in AssistantActivity.
            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "", false, true);
            overlay.onForegroundWindowChanged("ai.alphacompute.native.assistant", "AssistantActivity", false, true);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertTrue(source.current().getAsBoolean());

            // Leaving AssistantActivity MUST immediately invalidate the captured source.
            overlay.onForegroundWindowChanged("com.android.settings", "SettingsActivity", false, false);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertFalse(source.current().getAsBoolean());
        } finally {
            overlay.onAccessibilityDisconnected();
            ShadowChoreographer.setPaused(false);
        }
    }

    @Test
    public void deviceProposalCardSurfacesInNextTurnPendingReviewsAndDeclinesViaDecidePendingReview() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        String proposalId = "prop-dev01-contact";
        String reviewId = AlphaHeadlessDeviceActionClient.reviewIdForProposal(proposalId);
        AtomicBoolean pendingOnServer = new AtomicBoolean(true);
        AtomicInteger rejectCount = new AtomicInteger();
        String rendererRoutes = "["
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/capabilities\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/context\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/register\"},"
            + "{\"method\":\"GET\",\"path\":\"/api/client-devices/proposals\"},"
            + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/{id}/decision\"},"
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
                        .put("identityId", "identity-dev01")
                        .put("deviceActions", new JSONObject()
                            .put("protocol", 1)
                            .put("capabilities", new JSONArray()
                                .put(AlphaHeadlessDeviceActionClient.CAP_CONTACTS_WRITE_V1)))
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
                if (routePath.equals("/api/client-devices/proposals/" + proposalId + "/decision")) {
                    String encoded = payload.optString("bodyBase64", "");
                    String decoded = encoded.isEmpty() ? "{}" : new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
                    JSONObject decisionBody = new JSONObject(decoded);
                    if ("reject".equals(decisionBody.optString("decision"))) {
                        pendingOnServer.set(false);
                        rejectCount.incrementAndGet();
                    }
                    return new JSONObject().put("status", 200).put("body", "{\"state\":\"rejected\"}");
                }
                if (routePath.startsWith("/api/client-devices/proposals")) {
                    JSONArray list = new JSONArray();
                    if (pendingOnServer.get()) {
                        list.put(new JSONObject()
                            .put("id", proposalId)
                            .put("digest", "a".repeat(64))
                            .put("state", "pending")
                            .put("expiresAt", "2099-01-01T00:00:00Z")
                            .put("payload", new JSONObject()
                                .put("action", "device_action")
                                .put("version", 1)
                                .put("installationId", TEST_AGENT_ID)
                                .put("enrollmentId", TEST_ENROLLMENT_ID)
                                .put("requestMessageId", "msg-dev01-1")
                                .put("operation", new JSONObject()
                                    .put("type", "contact_create")
                                    .put("contact", new JSONObject()
                                        .put("displayName", "QA Decline Test")
                                        .put("phoneNumbers", new JSONArray().put("555-0199"))))));
                    }
                    return new JSONObject().put("status", 200).put("body", new JSONObject().put("proposals", list).toString());
                }
                return new JSONObject().put("status", 200).put("body", "{}");
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        });
        AlphaHeadlessDeviceActionClient deviceClient = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                @Override public boolean isAppInstalled(String appKey) { return "contacts".equals(appKey); }
                @Override public boolean supportsContactWrites() { return true; }
                @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) { return false; }
            },
            exec,
            () -> true
        );
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, exec);
        List<String> shownIds = new CopyOnWriteArrayList<>();
        List<String> dismissedIds = new CopyOnWriteArrayList<>();
        CountDownLatch shownLatch = new CountDownLatch(1);
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = new AlphaHeadlessReviewCoordinator.ReviewPresenter() {
            @Override public void showReview(
                String id, String kind, String title, String detail,
                String approveLabel, String cancelLabel, Consumer<Boolean> choose
            ) {
                shownIds.add(id);
                shownLatch.countDown();
            }

            @Override public void dismissReview(String id) {
                dismissedIds.add(id);
            }
        };
        try {
            var bridge = new AlphaBrokerTurnBridge(deviceClient, coordinator, presenter, metadata -> false);

            // Turn 1 proposes contact_create -> card presented & registered in coordinator.
            var turn1 = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", "/api/conversations/" + CONV_ID + "/messages", "call-dev01-1");
            try (var first = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                "/api/conversations/" + CONV_ID + "/messages", "{\"text\":\"Save contact QA Decline Test\"}".getBytes(StandardCharsets.UTF_8),
                Map.of(), "assistant", false, () -> true, turn1)) {
                byte[] reply1 = new JSONObject()
                    .put("userMessageId", "msg-dev01-1")
                    .put("messageId", "reply-dev01-1")
                    .put("text", "Please review the contact card.")
                    .put("actionResults", new JSONArray().put(new JSONObject()
                        .put("action", "PROPOSE_DEVICE_ACTION")
                        .put("data", new JSONObject()
                            .put("proposalId", proposalId)
                            .put("state", "pending")
                            .put("executed", false)
                            .put("approvalRequired", true)
                            .put("awaitingDeviceExecution", true)
                            .put("awaitingUserInput", false))))
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
                first.onTurnComplete(channel, 200, reply1, () -> true);
                assertTrue(shownLatch.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(reviewId), shownIds);
            }

            // Turn 2 says "Decline it" -> metadata.pendingReviews carries device-proposal:prop-dev01-contact,
            // and DECIDE_PENDING_REVIEW dismisses the card and rejects the server proposal.
            var turn2 = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", "/api/conversations/" + CONV_ID + "/messages", "call-dev01-2");
            try (var second = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                "/api/conversations/" + CONV_ID + "/messages", "{\"text\":\"Decline it\"}".getBytes(StandardCharsets.UTF_8),
                Map.of(), "assistant", false, () -> true, turn2)) {
                JSONObject preparedBody = new JSONObject(new String(second.body(), StandardCharsets.UTF_8));
                JSONArray pendingReviews = preparedBody.getJSONObject("metadata").getJSONArray("pendingReviews");
                assertEquals(1, pendingReviews.length());
                assertEquals(reviewId, pendingReviews.getJSONObject(0).getString("id"));
                assertEquals("device_action", pendingReviews.getJSONObject(0).getString("kind"));

                JSONArray actions = new JSONArray().put(new JSONObject()
                    .put("action", "DECIDE_PENDING_REVIEW")
                    .put("success", true)
                    .put("data", new JSONObject().put("reviewId", reviewId).put("decision", "decline")));
                byte[] reply2 = new JSONObject()
                    .put("userMessageId", "msg-dev01-2")
                    .put("messageId", "reply-dev01-2")
                    .put("text", "Declined.")
                    .put("actionResults", actions)
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
                second.onTurnComplete(channel, 200, reply2, () -> true);
                exec.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertTrue(dismissedIds.contains(reviewId));
                assertEquals(1, rejectCount.get());
                assertFalse(pendingOnServer.get());
            }

            // Turn 3 no longer advertises the declined card in metadata.pendingReviews.
            var turn3 = bridge.beginChatTurn(DEFAULT_SCOPE, "POST", "/api/conversations/" + CONV_ID + "/messages", "call-dev01-3");
            try (var third = bridge.prepareTurn(DEFAULT_SCOPE, channel, "POST",
                "/api/conversations/" + CONV_ID + "/messages", "{\"text\":\"Thanks\"}".getBytes(StandardCharsets.UTF_8),
                Map.of(), "assistant", false, () -> true, turn3)) {
                JSONObject body3 = new JSONObject(new String(third.body(), StandardCharsets.UTF_8));
                JSONObject meta3 = body3.optJSONObject("metadata");
                assertTrue(meta3 == null || !meta3.has("pendingReviews"));
            }
        } finally {
            coordinator.close();
            deviceClient.close();
            exec.shutdownNow();
            channel.retire(1L);
        }
    }

    private static byte[] directCalendarReply(String userMessageId, String proposalId) throws Exception {
        JSONObject proposalResult = new JSONObject()
            .put("action", "PROPOSE_DEVICE_ACTION")
            .put("data", new JSONObject()
                .put("proposalId", proposalId)
                .put("state", "pending")
                .put("executed", false)
                .put("approvalRequired", false)
                .put("directRequest", true)
                .put("awaitingDeviceExecution", true)
                .put("awaitingUserInput", false));
        return new JSONObject()
            .put("userMessageId", userMessageId)
            .put("text", "Added calendar draft.")
            .put("actionResults", new JSONArray().put(proposalResult))
            .toString()
            .getBytes(StandardCharsets.UTF_8);
    }
}
