package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.eliza.os.agent.AgentChannel;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.ContactsContract;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaHeadlessReviewCoordinatorTest {
    private static final Instant FIXED_NOW = Instant.parse("2026-12-09T18:00:00Z");

    private static ExecutorService directExecutor() {
        return new AbstractExecutorService() {
            private volatile boolean shutdown;

            @Override public void shutdown() {
                shutdown = true;
            }

            @Override public List<Runnable> shutdownNow() {
                shutdown = true;
                return List.of();
            }

            @Override public boolean isShutdown() {
                return shutdown;
            }

            @Override public boolean isTerminated() {
                return shutdown;
            }

            @Override public boolean awaitTermination(long timeout, TimeUnit unit) {
                return true;
            }

            @Override public void execute(Runnable command) {
                if (!shutdown) {
                    command.run();
                }
            }
        };
    }

    private record PresentedCard(
        String reviewId,
        String kind,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        Consumer<Boolean> choose
    ) {}

    private static final class RecordingPresenter implements AlphaHeadlessReviewCoordinator.ReviewPresenter {
        final List<PresentedCard> shown = new ArrayList<>();
        final List<String> dismissed = new ArrayList<>();
        boolean current = true;

        @Override public boolean isCurrent() {
            return current;
        }

        @Override public void showReview(
            String reviewId,
            String kind,
            String title,
            String detail,
            String approveLabel,
            String cancelLabel,
            Consumer<Boolean> choose
        ) {
            shown.add(new PresentedCard(reviewId, kind, title, detail, approveLabel, cancelLabel, choose));
        }

        @Override public void dismissReview(String reviewId) {
            dismissed.add(reviewId);
        }
    }

    private record RpcCall(String method, String path, String body) {}

    private static final class FakeRpc implements AlphaHeadlessReviewCoordinator.Rpc {
        final Map<String, AgentChannel.Response> getResponses = new LinkedHashMap<>();
        final List<RpcCall> calls = new ArrayList<>();
        AgentChannel.Response posted = reply(200, "{\"phase\":\"sent\",\"told\":\"Delivered\"}");

        void onGet(String path, int status, String json) {
            getResponses.put(path, new AgentChannel.Response(status, json.getBytes(StandardCharsets.UTF_8)));
        }

        @Override public CompletableFuture<AgentChannel.Response> request(String method, String path, byte[] body) {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RpcCall(method, path, text));
            if ("GET".equals(method)) {
                AgentChannel.Response resp = getResponses.get(path);
                return CompletableFuture.completedFuture(
                    resp != null ? resp : new AgentChannel.Response(404, "{}".getBytes(StandardCharsets.UTF_8))
                );
            }
            return CompletableFuture.completedFuture(posted);
        }
    }

    private static AgentChannel.Response reply(int status, String json) {
        return new AgentChannel.Response(status, json.getBytes(StandardCharsets.UTF_8));
    }

    private static FakeRpc withApproval(JSONObject payload) throws Exception {
        FakeRpc rpc = new FakeRpc();
        rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_APPROVALS_PENDING, 200, new JSONObject().put("approvals", new JSONArray()
            .put(new JSONObject().put("id", "apr-1").put("state", "pending").put("revision", "rev-1").put("payload", payload))).toString());
        return rpc;
    }

    // spec/app/calendar/agent.md, "A card that leaves out a field its change would set can be declined, never approved"
    @Test
    public void aCalendarCardShowsItsWholeChangeOrCanOnlyBeDeclined() throws Exception {
        JSONObject source = new JSONObject().put("provider", "google").put("grantId", "g1").put("calendarId", "work");
        FakeRpc rpc = withApproval(new JSONObject()
            .put("targetStartAt", "2026-12-11T17:00:00.000Z")
            .put("change", new JSONObject().put("action", "cancel_event").put("account", "me").put("scope", "series")
                .put("target", new JSONObject().put("source", source).put("eventId", "e1").put("expectedVersion", "v1"))));
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
        RecordingPresenter presenter = new RecordingPresenter();

        coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);
        assertEquals("", presenter.shown.get(0).approveLabel());
        assertTrue(coordinator.captureSnapshot(false).isEmpty());

        rpc.onGet("/api/calendar/feed?timeMin=2026-12-10T00%3A00%3A00.000Z&timeMax=2026-12-13T00%3A00%3A00.000Z", 200,
            new JSONObject()
                .put("sources", new JSONArray().put(new JSONObject().put("key", source).put("summary", "Work")))
                .put("events", new JSONArray().put(new JSONObject().put("id", "e1").put("calendarId", "work").put("grantId", "g1")
                    .put("title", "Standup").put("startAt", "2026-12-11T17:00:00.000Z").put("endAt", "2026-12-11T17:15:00.000Z")
                    .put("isAllDay", false).put("timezone", "America/Los_Angeles"))).toString());
        coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);
        coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);
        assertEquals(2, presenter.shown.size());
        PresentedCard deletion = presenter.shown.get(1);
        assertEquals("Approve", deletion.approveLabel());
        assertTrue(deletion.title().contains("Standup"));
        for (String said : List.of("Dec 11, 2026", "9:00", "America/Los_Angeles", "Every event of the series", "Work")) {
            assertTrue(said, deletion.detail().contains(said));
        }
        coordinator.close();

        JSONObject fields = new JSONObject().put("title", "Offsite").put("description", "").put("location", "")
            .put("startAt", "2026-12-14").put("endAt", "2026-12-16").put("isAllDay", true).put("timeZone", "UTC")
            .put("attendees", new JSONArray().put("sam@example.test"));
        JSONObject creation = new JSONObject().put("action", "schedule_event").put("account", "me").put("source", source)
            .put("fields", fields).put("recurrence", new JSONObject().put("rule", "weekly"));
        coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
        coordinator.pollAndReviewPending(withApproval(new JSONObject().put("change", creation)), presenter, Set.of(), FIXED_NOW);
        PresentedCard created = presenter.shown.get(2);
        assertEquals("Approve", created.approveLabel());
        for (String said : List.of("Dec 14, 2026 to Dec 15, 2026, all day", "sam@example.test", "every week")) {
            assertTrue(said, created.detail().contains(said));
        }
        coordinator.close();

        creation.put("visibility", "public");
        coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
        coordinator.pollAndReviewPending(withApproval(new JSONObject().put("change", creation)), presenter, Set.of(), FIXED_NOW);
        assertEquals("", presenter.shown.get(3).approveLabel());
        coordinator.close();
    }

    // spec/kit/attempt.md, "A sent attempt ends as its own answer says, or as unknown when no answer can be trusted"
    @Test
    public void aSendApprovedOnACardShowsItsWholeTextAndSaysWhenItWasNotDelivered() throws Exception {
        String text = "word ".repeat(600).trim();
        for (AgentChannel.Response ended : new AgentChannel.Response[] {
            reply(200, "{\"phase\":\"sent\",\"told\":\"Delivered\"}"),
            reply(200, "{\"phase\":\"not_sent\",\"told\":\"NotDelivered\"}"),
            reply(200, "{\"phase\":\"unconfirmed\",\"told\":\"Unsure\"}"),
            reply(409, "{}"),
            null,
        }) {
            FakeRpc rpc = new FakeRpc();
            rpc.posted = ended;
            rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_SLACK_DRAFTS, 200, new JSONObject().put("drafts", new JSONArray()
                .put(new JSONObject().put("id", "dr-1").put("channel", "C1").put("text", text).put("revision", 1))).toString());
            String pending = new JSONObject().put("pending", new JSONObject()
                .put("id", 1L).put("chat", "c1").put("text", text).put("revision", 1)).toString();
            rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS, 200, pending);
            rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS, 200, pending);
            AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
            RecordingPresenter presenter = new RecordingPresenter();
            assertEquals(3, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
            assertTrue(coordinator.captureSnapshot(false).summaries().stream().allMatch(one -> one.detail().length() == 800));
            for (PresentedCard card : List.copyOf(presenter.shown)) {
                assertEquals(text, card.detail());
                card.choose().accept(true);
            }
            List<PresentedCard> told = presenter.shown.subList(3, presenter.shown.size());
            boolean delivered = ended != null && ended.status() == 200 && new String(ended.body(), StandardCharsets.UTF_8).contains("Delivered\"")
                && !new String(ended.body(), StandardCharsets.UTF_8).contains("Not");
            assertEquals(delivered ? 0 : 3, told.size());
            assertTrue(told.stream().allMatch(card -> card.approveLabel().isEmpty()));
            coordinator.close();
        }
    }

    @Test
    public void extractEmailDraftAndBuildInboxComposeUriMatchNativeContract() throws Exception {
        JSONArray actionResults = new JSONArray()
            .put(new JSONObject()
                .put("action", "INBOX_COMPOSE_EMAIL")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("mode", "local-compose")
                        .put("targetId", "inbox")
                        .put("emailDraft", new JSONObject()
                            .put("requestMessageId", "msg-email-42")
                            .put("to", new JSONArray().put("alice@example.com"))
                            .put("contacts", new JSONArray().put("Bob"))
                            .put("subject", "Taco Night Friday")
                            .put("body", "Bring salsa at 7pm!")))));

        AlphaHeadlessReviewCoordinator.EmailDraft draft =
            AlphaHeadlessReviewCoordinator.extractEmailDraft(actionResults, "fallback-1");
        assertNotNull(draft);
        assertEquals("msg-email-42", draft.requestMessageId());
        assertEquals(List.of("alice@example.com"), draft.to());
        assertEquals(List.of("Bob"), draft.contacts());
        assertEquals("Taco Night Friday", draft.subject());
        assertEquals("Bring salsa at 7pm!", draft.body());

        String uri = AlphaHeadlessReviewCoordinator.buildInboxComposeUri(
            List.of("alice@example.com", "bob@example.com"),
            "team@example.com",
            "Taco Night",
            "See you at 7pm"
        );
        assertEquals(
            "alpha://inbox/compose?to=alice%40example.com%2C%20bob%40example.com&cc=team%40example.com&subject=Taco%20Night&body=See%20you%20at%207pm",
            uri
        );

        JSONArray ignored = new JSONArray()
            .put(new JSONObject()
                .put("action", "INBOX_COMPOSE_EMAIL")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("mode", "cloud-send")
                        .put("targetId", "inbox"))));
        assertNull(AlphaHeadlessReviewCoordinator.extractEmailDraft(ignored, "fallback-2"));
    }

    @Test
    public void presentEmailDraftResolvesContactsRequiresOwnerTapAndNeverSendsSilently() {
        List<String> openedUris = new ArrayList<>();
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true,
            query -> {
                if ("Bob".equals(query)) {
                    return new AlphaHeadlessReviewCoordinator.ResolvedEmailContact("Bob", "bob@example.com", false);
                }
                if ("Alex".equals(query)) {
                    return new AlphaHeadlessReviewCoordinator.ResolvedEmailContact("Alex", "alex1@example.com", true);
                }
                return null;
            },
            (to, cc, subject, body) -> {
                openedUris.add(AlphaHeadlessReviewCoordinator.buildInboxComposeUri(to, cc, subject, body));
                return true;
            },
            directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();
        AlphaHeadlessReviewCoordinator.EmailDraft draft = new AlphaHeadlessReviewCoordinator.EmailDraft(
            "msg-101",
            List.of("alice@example.com"),
            List.of("Bob", "Alex"),
            "Taco Night",
            "7pm at my place"
        );

        assertTrue(coordinator.presentEmailDraft(draft, presenter));
        assertFalse(coordinator.presentEmailDraft(draft, presenter));
        assertTrue(openedUris.isEmpty());
        assertEquals(1, presenter.shown.size());

        PresentedCard card = presenter.shown.get(0);
        assertEquals("email:msg-101", card.reviewId());
        assertEquals("email", card.kind());
        assertEquals("Open email draft", card.approveLabel());
        assertEquals("Cancel", card.cancelLabel());
        assertTrue(card.detail().contains("To: alice@example.com, bob@example.com"));
        assertTrue(card.detail().contains("No single email in Contacts for: Alex"));
        assertTrue(card.detail().contains("Subject: Taco Night"));

        AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot snap = coordinator.captureSnapshot(false);
        assertEquals(1, snap.summaries().size());
        assertEquals("email:msg-101", snap.summaries().get(0).id());
        assertEquals("email", snap.summaries().get(0).kind());

        card.choose().accept(true);
        card.choose().accept(true);
        assertEquals(1, openedUris.size());
        assertTrue(openedUris.get(0).startsWith("alpha://inbox/compose?to=alice%40example.com%2C%20bob%40example.com"));
        assertTrue(coordinator.captureSnapshot(false).isEmpty());

        AlphaHeadlessReviewCoordinator.EmailDraft declinedDraft = new AlphaHeadlessReviewCoordinator.EmailDraft(
            "msg-102",
            List.of("carol@example.com"),
            List.of(),
            "Cancel me",
            "Do not open"
        );
        assertTrue(coordinator.presentEmailDraft(declinedDraft, presenter));
        presenter.shown.get(1).choose().accept(false);
        assertEquals(1, openedUris.size());
        coordinator.close();
    }

    @Test
    public void pollApprovalsSurfacesOnlyCalendarChangesAndNeverTransfers() throws Exception {
        FakeRpc rpc = new FakeRpc();
        JSONArray approvals = new JSONArray()
            .put(new JSONObject()
                .put("id", "apr-cal-1")
                .put("state", "pending")
                .put("revision", "rev-cal-1")
                .put("expiresAt", "2026-12-09T19:00:00Z")
                .put("action", "calendar.create")
                .put("reason", "Add Taco Night")
                .put("payload", new JSONObject()
                    .put("change", new JSONObject()
                        .put("action", "schedule_event")
                        .put("fields", new JSONObject()
                            .put("title", "Taco Night")
                            .put("startAt", "2026-12-11T19:00:00-08:00")
                            .put("endAt", "2026-12-11T21:00:00-08:00")
                            .put("location", "Home")))))
            .put(new JSONObject()
                .put("id", "apr-wf-1")
                .put("state", "pending")
                .put("revision", "rev-wf-2")
                .put("expiresAt", "2026-12-09T19:00:00Z")
                .put("action", "workflow.run_step")
                .put("reason", "Run Friday prep workflow"))
            .put(new JSONObject()
                .put("id", "apr-wallet-1")
                .put("state", "pending")
                .put("revision", "rev-w-1")
                .put("expiresAt", "2026-12-09T19:00:00Z")
                .put("action", "wallet.transfer")
                .put("reason", "Send 1 SOL")
                .put("payload", new JSONObject()
                    .put("walletId", "w-1")
                    .put("asset", "SOL")
                    .put("amount", "1.0")
                    .put("recipient", "addr-1")))
            .put(new JSONObject()
                .put("id", "apr-wallet-camel")
                .put("state", "pending")
                .put("revision", "rev-w-2")
                .put("expiresAt", "2026-12-09T19:00:00Z")
                .put("action", "approveWalletTransfer")
                .put("reason", "Transfer funds"))
            .put(new JSONObject()
                .put("id", "apr-transfer-1")
                .put("state", "pending")
                .put("revision", "rev-t-1")
                .put("expiresAt", "2026-12-09T19:00:00Z")
                .put("action", "transfer")
                .put("reason", "Pay Sam back")
                .put("payload", new JSONObject()
                    .put("to", "0xabc")
                    .put("amount", "25")
                    .put("token", "USDC")))
            .put(new JSONObject()
                .put("id", "apr-payment-1")
                .put("state", "pending")
                .put("revision", "rev-p-1")
                .put("expiresAt", "2026-12-09T19:00:00Z")
                .put("action", "payment.send")
                .put("reason", "Send payment"))
            .put(new JSONObject()
                .put("id", "apr-expired-1")
                .put("state", "pending")
                .put("revision", "rev-exp-1")
                .put("expiresAt", "2026-12-09T17:00:00Z")
                .put("action", "workflow.expired")
                .put("reason", "Too old"));
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_APPROVALS_PENDING,
            200,
            new JSONObject().put("approvals", approvals).toString()
        );

        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();

        int count = coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);
        assertEquals(1, count);
        assertEquals(1, presenter.shown.size());
        AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot pending = coordinator.captureSnapshot(false);
        assertEquals(1, pending.summaries().size());
        assertEquals("calendar:apr-cal-1", pending.summaries().get(0).id());

        PresentedCard calCard = presenter.shown.get(0);
        assertEquals("calendar:apr-cal-1", calCard.reviewId());
        assertEquals("calendar", calCard.kind());
        assertEquals("Create calendar event: Taco Night", calCard.title());
        assertTrue(calCard.detail().contains("Location: Home"));

        calCard.choose().accept(true);

        List<RpcCall> posts = rpc.calls.stream().filter(c -> "POST".equals(c.method())).toList();
        assertEquals(1, posts.size());
        assertEquals("/api/approvals/apr-cal-1/resolve", posts.get(0).path());
        JSONObject calResolveBody = new JSONObject(posts.get(0).body());
        assertEquals(2, calResolveBody.length());
        assertEquals("approve", calResolveBody.getString("decision"));
        assertEquals("rev-cal-1", calResolveBody.getString("revision"));
        coordinator.close();
    }

    @Test
    public void pollMessagingProposalsSurfacesAndResolvesSlackTelegramAndSignalWithExactSchemas() throws Exception {
        FakeRpc rpc = new FakeRpc();
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_SLACK_DRAFTS,
            200,
            new JSONObject().put("drafts", new JSONArray()
                .put(new JSONObject()
                    .put("id", "dr-1")
                    .put("accountId", "acc-1")
                    .put("teamName", "ElizaResearch")
                    .put("channel", "C123")
                    .put("destination", "#general")
                    .put("text", "Taco Night is at 7pm")
                    .put("revision", 3)
                    .put("phase", "open"))
                .put(new JSONObject()
                    .put("id", "dr-2")
                    .put("accountId", "acc-1")
                    .put("channel", "C999")
                    .put("destination", "#random")
                    .put("text", "Skip me")
                    .put("revision", 1)
                    .put("phase", "open"))
                .put(new JSONObject()
                    .put("id", "dr-sent")
                    .put("accountId", "acc-1")
                    .put("channel", "C123")
                    .put("text", "Already sent")
                    .put("revision", 2)
                    .put("phase", "sent"))).toString()
        );
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS,
            200,
            new JSONObject().put("pending", new JSONObject()
                .put("id", 42L)
                .put("chat", "chat-42")
                .put("title", "Sam")
                .put("text", "See you Friday!")
                .put("revision", 2)).toString()
        );
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS,
            200,
            new JSONObject().put("pending", new JSONObject()
                .put("id", 77L)
                .put("chatId", "+14155550199")
                .put("chatTitle", "Jordan")
                .put("text", "On my way")
                .put("revision", 5)).toString()
        );

        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();

        int count = coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);
        assertEquals(4, count);
        assertEquals("slack:dr-1", presenter.shown.get(0).reviewId());
        assertEquals("slack", presenter.shown.get(0).kind());
        assertEquals("slack:dr-2", presenter.shown.get(1).reviewId());
        assertEquals("telegram:42", presenter.shown.get(2).reviewId());
        assertEquals("telegram", presenter.shown.get(2).kind());
        assertEquals("signal:77", presenter.shown.get(3).reviewId());
        assertEquals("device_action", presenter.shown.get(3).kind());

        presenter.shown.get(0).choose().accept(true);
        presenter.shown.get(1).choose().accept(false);
        presenter.shown.get(2).choose().accept(true);
        presenter.shown.get(3).choose().accept(false);

        List<RpcCall> posts = rpc.calls.stream().filter(c -> "POST".equals(c.method())).toList();
        assertEquals(4, posts.size());

        assertEquals("/api/slack/drafts/dr-1/approve", posts.get(0).path());
        assertEquals(3, new JSONObject(posts.get(0).body()).getInt("revision"));

        assertEquals("/api/slack/drafts/dr-2/decline", posts.get(1).path());
        assertEquals(0, new JSONObject(posts.get(1).body()).length());

        assertEquals("/api/telegram/account/proposals/approve", posts.get(2).path());
        JSONObject tgApprove = new JSONObject(posts.get(2).body());
        assertEquals(42L, tgApprove.getLong("id"));
        assertEquals(2, tgApprove.getInt("revision"));

        assertEquals("/api/signal/account/proposals/decline", posts.get(3).path());
        JSONObject sigDecline = new JSONObject(posts.get(3).body());
        assertEquals(1, sigDecline.length());
        assertEquals(77L, sigDecline.getLong("id"));
        coordinator.close();
    }

    @Test
    public void sheetDismissClearsLocalCardWithoutMutatingBackendApproval() throws Exception {
        FakeRpc rpc = new FakeRpc();
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS,
            200,
            new JSONObject().put("pending", new JSONObject()
                .put("id", 99L)
                .put("chat", "chat-99")
                .put("title", "Dana")
                .put("text", "Hello")
                .put("revision", 1)).toString()
        );
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();

        assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
        presenter.shown.get(0).choose().accept(null);

        long postCount = rpc.calls.stream().filter(c -> "POST".equals(c.method())).count();
        assertEquals(0L, postCount);
        assertTrue(coordinator.captureSnapshot(false).isEmpty());
        coordinator.close();
    }

    private static final class Chat {
        final RecordingPresenter cards = new RecordingPresenter();
        final AlphaBrokerTurnBridge bridge = new AlphaBrokerTurnBridge(null, null, cards, metadata -> false);
        final AlphaBrokerTurnBridge.TurnScope scope = new AlphaBrokerTurnBridge.TurnScope(
            "assistant", new AlphaAgentService.Session(1L, "owner"));

        AlphaHeadlessReviewCoordinator.ReviewPresenter send(String call) {
            var turn = bridge.beginChatTurn(scope, "POST",
                "/api/conversations/11111111-2222-4333-8444-555555555555/messages", call);
            return AlphaBrokerTurnBridge.scopedReviewPresenter(cards, turn.samePage(), 0L, turn.current());
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void aLateDecisionCannotTakeAnExistingCardAwayFromTheNextTurnInTheSameChat() {
        var chat = new Chat();
        var opened = new ArrayList<String>();
        var coordinator = new AlphaHeadlessReviewCoordinator(true, null,
            (to, cc, subject, body) -> opened.addAll(to), directExecutor());
        try {
            var draft = new AlphaHeadlessReviewCoordinator.EmailDraft(
                "draft-1", List.of("alex@example.com"), List.of(), "Status", "Checking in");
            assertTrue(coordinator.presentEmailDraft(draft, chat.send("first")));
            var deciding = chat.send("second");
            var before = coordinator.captureSnapshot(false);
            String id = chat.cards.shown.get(0).reviewId();
            var decision = new AlphaHeadlessReviewCoordinator.PendingReviewDecision(id, "approve");
            var latest = chat.send("retry");
            assertTrue(deciding.isCurrent());
            assertTrue(coordinator.applyDecisions(before, List.of(decision), deciding).isEmpty());
            assertTrue(opened.isEmpty());
            assertTrue(chat.cards.dismissed.isEmpty());
            assertEquals(before.bindings(), coordinator.captureSnapshot(false).bindings());
            assertEquals(Set.of(id), coordinator.applyDecisions(before, List.of(decision), latest));
            assertEquals(List.of("alex@example.com"), opened);
            assertEquals(List.of(id), chat.cards.dismissed);
        } finally {
            coordinator.close();
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void aSupersededPollCannotReplaceANewerCardOrPreventItsLaterTap() throws Exception {
        var chat = new Chat();
        var coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
        try {
            var rpc = new FakeRpc();
            String route = AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS;
            var draft = new JSONObject().put("id", 42L).put("chat", "chat-42").put("text", "Latest").put("revision", 2);
            rpc.onGet(route, 200, new JSONObject().put("pending", draft).toString());
            var oldDraft = draft.put("text", "Delayed").put("revision", 1);
            var old = new FakeRpc();
            old.onGet(route, 200, new JSONObject().put("pending", oldDraft).toString());
            var first = chat.send("first");
            AlphaHeadlessReviewCoordinator.Rpc delayed = (method, path, body) -> {
                var answer = old.request(method, path, body);
                if (route.equals(path)) {
                    assertEquals(1, coordinator.pollAndReviewPending(rpc, chat.send("second"), Set.of(), FIXED_NOW));
                }
                return answer;
            };
            assertEquals(0, coordinator.pollAndReviewPending(delayed, first, Set.of(), FIXED_NOW));
            assertTrue(old.calls.stream().noneMatch(c -> c.path().equals(AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS)));
            assertEquals(1, chat.cards.shown.size());
            assertTrue(chat.cards.dismissed.isEmpty());
            chat.send("third");
            assertEquals("Latest", coordinator.captureSnapshot(false).summaries().get(0).detail());
            chat.cards.shown.get(0).choose().accept(true);
            var sent = rpc.calls.stream().filter(c -> "POST".equals(c.method())).toList();
            assertEquals(1, sent.size());
            assertEquals(2, new JSONObject(sent.get(0).body()).getInt("revision"));
        } finally {
            coordinator.close();
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void aRetiredPresenterCannotResolveOrReplaceTheNextOwnersReview() throws Exception {
        var coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
        var oldOwner = new RecordingPresenter();
        var nextOwner = new RecordingPresenter();
        var rpc = new FakeRpc();
        var proposal = new JSONObject().put("id", 77).put("chat", "chat-77").put("title", "Dana")
            .put("text", "Hello").put("revision", 1);
        var pending = new JSONObject().put("pending", proposal);
        rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS, 200, pending.toString());
        assertEquals(1, coordinator.pollAndReviewPending(rpc, oldOwner, Set.of(), FIXED_NOW));
        var before = coordinator.captureSnapshot(false);
        String id = oldOwner.shown.get(0).reviewId();
        var decision = new AlphaHeadlessReviewCoordinator.PendingReviewDecision(id, "approve");
        oldOwner.current = false;
        assertTrue(coordinator.applyDecisions(before, List.of(decision), nextOwner).isEmpty());
        assertEquals(1, coordinator.pollAndReviewPending(rpc, nextOwner, Set.of(), FIXED_NOW));
        var after = coordinator.captureSnapshot(false);
        proposal.put("text", "Late").put("revision", 2);
        rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS, 200, pending.toString());
        assertEquals(0, coordinator.pollAndReviewPending(rpc, oldOwner, Set.of(), FIXED_NOW));
        oldOwner.shown.get(0).choose().accept(true);
        assertTrue(coordinator.applyDecisions(after, List.of(decision), oldOwner).isEmpty());
        assertTrue(rpc.calls.stream().noneMatch(call -> "POST".equals(call.method())));
        assertEquals(Set.of(id), coordinator.applyDecisions(after, List.of(decision), nextOwner));
        assertEquals(1L, rpc.calls.stream().filter(call -> "POST".equals(call.method())).count());
        coordinator.close();
    }

    @Test
    public void forkOrEditDismissesOpenTrackedCardAndNextPollPresentsTappableCard() throws Exception {
        FakeRpc rpc = new FakeRpc();
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS,
            200,
            new JSONObject().put("pending", new JSONObject()
                .put("id", 77L)
                .put("chat", "chat-77")
                .put("title", "Dana")
                .put("text", "Hello")
                .put("revision", 1)).toString()
        );
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();

        assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
        String reviewId = presenter.shown.get(0).reviewId();
        var oldTurn = coordinator.captureSnapshot(false);

        coordinator.clearLocalTracking();
        assertEquals(List.of(reviewId), presenter.dismissed);
        assertTrue(coordinator.captureSnapshot(false).isEmpty());

        assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
        assertEquals(2, presenter.shown.size());
        assertEquals(reviewId, presenter.shown.get(1).reviewId());
        var stale = new AlphaHeadlessReviewCoordinator.PendingReviewDecision(reviewId, "decline");
        assertTrue(coordinator.applyDecisions(oldTurn, List.of(stale), presenter).isEmpty());
        assertTrue(rpc.calls.stream().noneMatch(call -> "POST".equals(call.method())));
        presenter.shown.get(1).choose().accept(true);

        long postCount = rpc.calls.stream().filter(c -> "POST".equals(c.method())).count();
        assertEquals(1L, postCount);
        coordinator.close();
        assertEquals(List.of(reviewId), presenter.dismissed);
    }

    @Test
    public void aTurnCannotApproveANewerDraftWithTheSameId() throws Exception {
        FakeRpc rpc = new FakeRpc();
        RecordingPresenter presenter = new RecordingPresenter();
        var coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, directExecutor());
        try {
            String path = AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_PROPOSALS;
            JSONObject draft = new JSONObject().put("id", 42L).put("chat", "chat-42")
                .put("text", "First draft").put("revision", 1);
            rpc.onGet(path, 200, new JSONObject().put("pending", draft).toString());
            assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
            var first = coordinator.captureSnapshot(false);
            String id = first.summaries().get(0).id();
            var approve = new AlphaHeadlessReviewCoordinator.PendingReviewDecision(id, "approve");

            draft.put("text", "Updated draft").put("revision", 2);
            rpc.onGet(path, 200, new JSONObject().put("pending", draft).toString());
            assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
            assertTrue(coordinator.applyDecisions(first, List.of(approve), presenter).isEmpty());
            assertEquals(List.of(id), presenter.dismissed);
            assertTrue(rpc.calls.stream().noneMatch(call -> "POST".equals(call.method())));

            var current = coordinator.captureSnapshot(false);
            assertEquals("Updated draft", current.summaries().get(0).detail());
            assertEquals(Set.of(id), coordinator.applyDecisions(current, List.of(approve), presenter));
            assertTrue(coordinator.applyDecisions(current, List.of(approve), presenter).isEmpty());
            var posts = rpc.calls.stream().filter(call -> "POST".equals(call.method())).toList();
            assertEquals(1, posts.size());
            assertEquals(AlphaHeadlessReviewCoordinator.ROUTE_TELEGRAM_APPROVE, posts.get(0).path());
            assertEquals(2, new JSONObject(posts.get(0).body()).getInt("revision"));
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void pendingReviewsSnapshotAndDecidePendingReviewPreventSameTurnSelfApprovalAndHonorSensitiveScreens()
        throws Exception {
        AtomicInteger emailOpens = new AtomicInteger(0);
        FakeRpc rpc = new FakeRpc();
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_APPROVALS_PENDING,
            200,
            new JSONObject().put("approvals", new JSONArray()
                .put(new JSONObject()
                    .put("id", "apr-cal-9")
                    .put("state", "pending")
                    .put("revision", "rev-9")
                    .put("expiresAt", "2026-12-09T20:00:00Z")
                    .put("action", "calendar.update")
                    .put("payload", new JSONObject()
                        .put("targetStartAt", "2026-12-11T17:00:00.000Z")
                        .put("change", new JSONObject()
                            .put("action", "modify_event")
                            .put("scope", "instance")
                            .put("target", new JSONObject()
                                .put("source", new JSONObject().put("calendarId", "work"))
                                .put("eventId", "e9"))
                            .put("fields", new JSONObject()
                                .put("title", "Standup")
                                .put("startAt", "2026-12-11T18:00:00.000Z")
                                .put("endAt", "2026-12-11T18:15:00.000Z")))))).toString()
        );
        rpc.onGet(
            "/api/calendar/feed?timeMin=2026-12-10T00%3A00%3A00.000Z&timeMax=2026-12-13T00%3A00%3A00.000Z",
            200,
            new JSONObject().put("events", new JSONArray()
                .put(new JSONObject()
                    .put("id", "e9")
                    .put("calendarId", "work")
                    .put("title", "Standup")
                    .put("startAt", "2026-12-11T17:00:00.000Z")
                    .put("endAt", "2026-12-11T17:15:00.000Z"))).toString()
        );

        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true,
            query -> null,
            (to, cc, subject, body) -> {
                emailOpens.incrementAndGet();
                return true;
            },
            directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();
        coordinator.presentEmailDraft(
            new AlphaHeadlessReviewCoordinator.EmailDraft(
                "msg-pre-1",
                List.of("nubs@example.com"),
                List.of(),
                "Agenda",
                "Notes inside"
            ),
            presenter
        );
        coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);

        assertTrue(coordinator.captureSnapshot(true).isEmpty());
        AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurn = coordinator.captureSnapshot(false);
        assertEquals(2, preTurn.summaries().size());

        JSONObject turnPayload = new JSONObject().put("text", "Yes, open the email and decline the calendar change");
        AlphaHeadlessReviewCoordinator.attachPendingReviewsMetadata(turnPayload, preTurn);
        JSONArray wireReviews = turnPayload.getJSONObject("metadata").getJSONArray("pendingReviews");
        assertEquals(2, wireReviews.length());
        assertEquals("email:msg-pre-1", wireReviews.getJSONObject(0).getString("id"));
        assertEquals("email", wireReviews.getJSONObject(0).getString("kind"));
        assertEquals("awaiting_decision", wireReviews.getJSONObject(0).getString("status"));
        assertEquals("calendar:apr-cal-9", wireReviews.getJSONObject(1).getString("id"));
        assertEquals("calendar", wireReviews.getJSONObject(1).getString("kind"));

        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_SLACK_DRAFTS,
            200,
            new JSONObject().put("drafts", new JSONArray()
                .put(new JSONObject()
                    .put("id", "same-turn-1")
                    .put("accountId", "acc-1")
                    .put("channel", "C1")
                    .put("text", "Do not self-approve")
                    .put("revision", 1)
                    .put("phase", "open"))).toString()
        );
        coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);

        JSONArray actionResults = new JSONArray()
            .put(new JSONObject()
                .put("action", "DECIDE_PENDING_REVIEW")
                .put("data", new JSONObject()
                    .put("reviewId", "email:msg-pre-1")
                    .put("kind", "email")
                    .put("decision", "approve")))
            .put(new JSONObject()
                .put("action", "DECIDE_PENDING_REVIEW")
                .put("data", new JSONObject()
                    .put("reviewId", "calendar:apr-cal-9")
                    .put("kind", "calendar")
                    .put("decision", "decline")))
            .put(new JSONObject()
                .put("action", "DECIDE_PENDING_REVIEW")
                .put("data", new JSONObject()
                    .put("reviewId", "slack:same-turn-1")
                    .put("kind", "slack")
                    .put("decision", "approve")))
            .put(new JSONObject()
                .put("action", "DECIDE_PENDING_REVIEW")
                .put("data", new JSONObject()
                    .put("reviewId", "slack:pre-choose")
                    .put("kind", "slack")
                    .put("decision", "choose")
                    .put("choiceIndex", 0)))
            .put(new JSONObject()
                .put("action", "DECIDE_PENDING_REVIEW")
                .put("data", new JSONObject()
                    .put("code", "unknown_review")
                    .put("reviewId", "email:bogus")
                    .put("decision", "approve")));

        List<AlphaHeadlessReviewCoordinator.PendingReviewDecision> decisions =
            AlphaHeadlessReviewCoordinator.extractPendingReviewDecisions(actionResults);
        assertEquals(3, decisions.size());

        Set<String> applied = coordinator.applyDecisions(preTurn, decisions, presenter);
        assertEquals(Set.of("email:msg-pre-1", "calendar:apr-cal-9"), applied);
        assertEquals(1, emailOpens.get());
        assertEquals(List.of("email:msg-pre-1", "calendar:apr-cal-9"), presenter.dismissed);

        List<RpcCall> posts = rpc.calls.stream().filter(c -> "POST".equals(c.method())).toList();
        assertEquals(1, posts.size());
        assertEquals("/api/approvals/apr-cal-9/resolve", posts.get(0).path());
        assertEquals("reject", new JSONObject(posts.get(0).body()).getString("decision"));

        AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot after = coordinator.captureSnapshot(false);
        assertEquals(1, after.summaries().size());
        assertEquals("slack:same-turn-1", after.summaries().get(0).id());
        coordinator.close();
    }

    @Test
    public void chatClientConsumesEmailDraftAndPendingReviewDecisionsFromSseDoneEvent() throws Exception {
        AlphaOverlayChatClient.Listener noopListener = new AlphaOverlayChatClient.Listener() {
            @Override public void onAssistantDelta(String accumulatedText) {}
            @Override public void onAssistantDone(String finalText, boolean spoken) {}
            @Override public void onAssistantError(String message) {}
            @Override public void onVoiceState(boolean listening, String statusText) {}
            @Override public void onLeaseRequested(String packageName, String appLabel) {}
            @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
        };
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(
            RuntimeEnvironment.getApplication(),
            noopListener
        );
        try {
            AlphaOverlayChatClient.StreamedReply reply = new AlphaOverlayChatClient.StreamedReply("Yes approve it");
            JSONObject doneEvent = new JSONObject()
                .put("type", "done")
                .put("fullText", "Done.")
                .put("actionResults", new JSONArray()
                    .put(new JSONObject()
                        .put("action", "INBOX_COMPOSE_EMAIL")
                        .put("data", new JSONObject()
                            .put("values", new JSONObject()
                                .put("mode", "local-compose")
                                .put("targetId", "inbox")
                                .put("emailDraft", new JSONObject()
                                    .put("requestMessageId", "sse-mail-1")
                                    .put("to", new JSONArray().put("dev@example.com"))
                                    .put("subject", "Hello")
                                    .put("body", "World")))))
                    .put(new JSONObject()
                        .put("action", "DECIDE_PENDING_REVIEW")
                        .put("data", new JSONObject()
                            .put("reviewId", "calendar:apr-7")
                            .put("kind", "calendar")
                            .put("decision", "approve"))));

            client.consumeEventObject(doneEvent, reply, null, false);

            assertNotNull(reply.pendingEmailDraft);
            assertEquals("sse-mail-1", reply.pendingEmailDraft.requestMessageId());
            assertEquals(1, reply.pendingReviewDecisions.size());
            assertEquals("calendar:apr-7", reply.pendingReviewDecisions.get(0).reviewId());
            assertEquals("approve", reply.pendingReviewDecisions.get(0).decision());
        } finally {
            client.close();
        }
    }

    @Test
    public void parseSignalProposalSupportsPluginSignalWireSchemaAndNonTextOps() throws Exception {
        JSONObject pluginSend = new JSONObject()
            .put("id", 88L)
            .put("opKind", "SendMessage")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 0)
            .put("text", "Arriving at 6pm")
            .put("revision", 2)
            .put("createdAt", 1764750200000L);

        AlphaHeadlessReviewCoordinator.SignalProposalItem sendItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(pluginSend);
        assertNotNull(sendItem);
        assertEquals("signal:88", sendItem.reviewId());
        assertEquals("Signal message to Jordan", sendItem.title());
        assertEquals("Arriving at 6pm", sendItem.detail());

        JSONObject pluginDelete = new JSONObject()
            .put("id", 89L)
            .put("opKind", "DeleteMessage")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 501)
            .put("text", "")
            .put("revision", 1);

        AlphaHeadlessReviewCoordinator.SignalProposalItem deleteItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(pluginDelete);
        assertNotNull(deleteItem);
        assertEquals("signal:89", deleteItem.reviewId());
        assertEquals("Delete Signal message in Jordan", deleteItem.title());
        assertTrue(deleteItem.detail().contains("#501"));

        JSONObject emptySend = new JSONObject()
            .put("id", 90L)
            .put("opKind", "SendMessage")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("text", "")
            .put("revision", 1);
        assertNull(AlphaHeadlessReviewCoordinator.parseSignalProposal(emptySend));

        FakeRpc rpc = new FakeRpc();
        rpc.onGet(
            AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS,
            200,
            new JSONObject().put("pending", pluginDelete).toString()
        );
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();

        int count = coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW);
        assertEquals(1, count);
        assertEquals("signal:89", presenter.shown.get(0).reviewId());
        assertEquals("Delete Signal message in Jordan", presenter.shown.get(0).title());
        presenter.shown.get(0).choose().accept(true);

        List<RpcCall> posts = rpc.calls.stream().filter(c -> "POST".equals(c.method())).toList();
        assertEquals(1, posts.size());
        assertEquals("/api/signal/account/proposals/approve", posts.get(0).path());
        JSONObject approvedBody = new JSONObject(posts.get(0).body());
        assertEquals(89L, approvedBody.getLong("id"));
        assertEquals(1, approvedBody.getInt("revision"));
        coordinator.close();
    }

    @Test
    public void parseSignalProposalHandlesRealElizaOpKindsConfirmLabelsAndEmptyChatDeviceOps() throws Exception {
        JSONObject replyText = new JSONObject()
            .put("id", 91L)
            .put("opKind", "ReplyText")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 12)
            .put("text", "On it")
            .put("revision", 1);
        AlphaHeadlessReviewCoordinator.SignalProposalItem replyItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(replyText);
        assertNotNull(replyItem);
        assertEquals("Signal reply to Jordan", replyItem.title());

        JSONObject deleteMsg = new JSONObject()
            .put("id", 92L)
            .put("opKind", "DeleteMsg")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 501)
            .put("text", "everyone")
            .put("revision", 1);
        AlphaHeadlessReviewCoordinator.SignalProposalItem deleteItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(deleteMsg);
        assertNotNull(deleteItem);
        assertEquals("Delete Signal message in Jordan", deleteItem.title());

        JSONObject editMsg = new JSONObject()
            .put("id", 93L)
            .put("opKind", "EditMsg")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 501)
            .put("text", "Updated text")
            .put("revision", 1);
        assertEquals("Edit Signal message in Jordan", AlphaHeadlessReviewCoordinator.parseSignalProposal(editMsg).title());

        JSONObject react = new JSONObject()
            .put("id", 94L)
            .put("opKind", "React")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 501)
            .put("text", "")
            .put("revision", 1);
        assertEquals("Signal reaction in Jordan", AlphaHeadlessReviewCoordinator.parseSignalProposal(react).title());

        JSONObject verifySafety = new JSONObject()
            .put("id", 95L)
            .put("opKind", "VerifySafety")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 0)
            .put("text", "verify")
            .put("revision", 1);
        assertEquals("Verify Signal safety number: Jordan", AlphaHeadlessReviewCoordinator.parseSignalProposal(verifySafety).title());

        JSONObject setTimer = new JSONObject()
            .put("id", 96L)
            .put("opKind", "SetTimer")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 0)
            .put("text", "3600")
            .put("revision", 1);
        assertEquals("Signal disappearing timer: Jordan", AlphaHeadlessReviewCoordinator.parseSignalProposal(setTimer).title());

        JSONObject forwardMsg = new JSONObject()
            .put("id", 97L)
            .put("opKind", "ForwardMsg")
            .put("chat", "aci:jordan")
            .put("title", "Jordan")
            .put("targetMsg", 501)
            .put("text", "")
            .put("revision", 1);
        assertEquals("Forward Signal message to Jordan", AlphaHeadlessReviewCoordinator.parseSignalProposal(forwardMsg).title());

        JSONObject unlinkDevice = new JSONObject()
            .put("id", 98L)
            .put("opKind", "UnlinkDevice")
            .put("chat", "")
            .put("title", "")
            .put("targetMsg", 3)
            .put("text", "")
            .put("revision", 1);
        AlphaHeadlessReviewCoordinator.SignalProposalItem unlinkItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(unlinkDevice);
        assertNotNull(unlinkItem);
        assertEquals("Unlink Signal device", unlinkItem.title());
        assertTrue(unlinkItem.detail().contains("#3"));

        JSONObject linkCompanion = new JSONObject()
            .put("id", 99L)
            .put("opKind", "LinkCompanion")
            .put("chat", "")
            .put("title", "")
            .put("targetMsg", 0)
            .put("text", "")
            .put("revision", 1);
        AlphaHeadlessReviewCoordinator.SignalProposalItem linkItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(linkCompanion);
        assertNotNull(linkItem);
        assertEquals("Link Signal companion device", linkItem.title());

        JSONObject changePolicy = new JSONObject()
            .put("id", 100L)
            .put("opKind", "ChangePolicy")
            .put("chat", "")
            .put("title", "")
            .put("targetMsg", 0)
            .put("text", "")
            .put("revision", 1);
        AlphaHeadlessReviewCoordinator.SignalProposalItem policyItem =
            AlphaHeadlessReviewCoordinator.parseSignalProposal(changePolicy);
        assertNotNull(policyItem);
        assertEquals("Update Signal Ask Alpha policy", policyItem.title());

        assertNull(AlphaHeadlessReviewCoordinator.parseSignalProposal(new JSONObject()
            .put("id", 101L).put("opKind", "SendText").put("chat", "aci:jordan").put("text", "").put("revision", 1)));
        assertNull(AlphaHeadlessReviewCoordinator.parseSignalProposal(new JSONObject()
            .put("id", 102L).put("opKind", "ReplyText").put("chat", "aci:jordan").put("text", "").put("revision", 1)));
        assertNull(AlphaHeadlessReviewCoordinator.parseSignalProposal(new JSONObject()
            .put("id", 103L).put("opKind", "EditMsg").put("chat", "aci:jordan").put("text", "").put("revision", 1)));
        assertNull(AlphaHeadlessReviewCoordinator.parseSignalProposal(new JSONObject()
            .put("id", 104L).put("opKind", "DeleteMsg").put("chat", "").put("text", "me").put("revision", 1)));
        assertNull(AlphaHeadlessReviewCoordinator.parseSignalProposal(new JSONObject()
            .put("id", 105L).put("opKind", "FutureOp").put("chat", "aci:jordan").put("text", "hi").put("revision", 1)));

        FakeRpc rpc = new FakeRpc();
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();

        rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS, 200,
            new JSONObject().put("pending", deleteMsg).toString());
        assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
        assertEquals("Approve", presenter.shown.get(0).approveLabel());

        rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS, 200,
            new JSONObject().put("pending", unlinkDevice).toString());
        assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
        assertEquals("Approve", presenter.shown.get(1).approveLabel());
        assertEquals("Unlink Signal device", presenter.shown.get(1).title());

        rpc.onGet(AlphaHeadlessReviewCoordinator.ROUTE_SIGNAL_PROPOSALS, 200,
            new JSONObject().put("pending", replyText).toString());
        assertEquals(1, coordinator.pollAndReviewPending(rpc, presenter, Set.of(), FIXED_NOW));
        assertEquals("Send", presenter.shown.get(2).approveLabel());
        coordinator.close();
    }

    @Test
    public void parseSlackDraftsNormalizesSystemUserDestinations() throws Exception {
        JSONArray drafts = new JSONArray()
            .put(new JSONObject()
                .put("id", "dr-bot")
                .put("accountId", "acc-1")
                .put("teamName", "Alpha")
                .put("channel", "D01BOT")
                .put("destination", "USLACKBOT")
                .put("text", "Hello")
                .put("revision", 1)
                .put("phase", "open"))
            .put(new JSONObject()
                .put("id", "dr-sys")
                .put("accountId", "acc-1")
                .put("teamName", "Alpha")
                .put("channel", "D02SYS")
                .put("destination", "USLACK")
                .put("text", "Check status")
                .put("revision", 1)
                .put("phase", "open"))
            .put(new JSONObject()
                .put("id", "dr-chan")
                .put("accountId", "acc-1")
                .put("teamName", "Alpha")
                .put("channel", "C123")
                .put("destination", "#general")
                .put("text", "Hi team")
                .put("revision", 1)
                .put("phase", "open"));

        List<AlphaHeadlessReviewCoordinator.SlackDraftItem> parsed =
            AlphaHeadlessReviewCoordinator.parseSlackDrafts(drafts);
        assertEquals(3, parsed.size());
        assertEquals("Slack message to Slackbot (Alpha)", parsed.get(0).title());
        assertEquals("Slack message to Slack (Alpha)", parsed.get(1).title());
        assertEquals("Slack message to #general (Alpha)", parsed.get(2).title());
    }

    @Test
    public void resolveAndroidEmailContactUsesPrimaryDisplayNameWhenData4IsNull() {
        List<String[]> seenProjections = new ArrayList<>();
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(
                Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder
            ) {
                seenProjections.add(projection);
                // Standard Android Contacts rows store display_name on DISPLAY_NAME_PRIMARY and leave
                // Email.DISPLAY_NAME (data4) null; verify we never depend on data4.
                MatrixCursor cursor = new MatrixCursor(new String[] {
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME
                });
                cursor.addRow(new Object[] { "Test User", "testuser@example.invalid", null });
                cursor.addRow(new Object[] { "Test User Assistant", "assistant@example.invalid", null });
                cursor.addRow(new Object[] { "Alex Smith", "alex1@example.invalid", null });
                cursor.addRow(new Object[] { "Alex Smith", "alex2@example.invalid", null });
                return cursor;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
        });

        var resolver = RuntimeEnvironment.getApplication().getContentResolver();
        var exact = AlphaHeadlessReviewCoordinator.resolveAndroidEmailContact(resolver, "Test User");
        assertNotNull(exact);
        assertEquals("Test User", exact.displayName());
        assertEquals("testuser@example.invalid", exact.emailAddress());
        assertFalse(exact.ambiguous());
        assertFalse(seenProjections.isEmpty());
        assertEquals(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, seenProjections.get(0)[0]);

        var ambiguous = AlphaHeadlessReviewCoordinator.resolveAndroidEmailContact(resolver, "Alex Smith");
        assertNotNull(ambiguous);
        assertTrue(ambiguous.ambiguous());

        assertNull(AlphaHeadlessReviewCoordinator.resolveAndroidEmailContact(resolver, "Unknown Person"));
    }

    @Test
    public void trackedProposalReviewerTracksDeviceProposalsForDecidePendingReview() {
        AlphaHeadlessReviewCoordinator coordinator = new AlphaHeadlessReviewCoordinator(
            true, null, null, directExecutor()
        );
        RecordingPresenter presenter = new RecordingPresenter();
        var reviewer = coordinator.trackedProposalReviewer(presenter);

        List<Boolean> decisionsOne = new ArrayList<>();
        String reviewIdOne = AlphaHeadlessDeviceActionClient.reviewIdForProposal("prop-contact-1");
        reviewer.review(
            reviewIdOne,
            AlphaHeadlessDeviceActionClient.TRACKED_REVIEW_KIND,
            "Save contact Test User",
            "Phone: 555-0199",
            "Save contact",
            "Cancel",
            decisionsOne::add
        );

        AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot snap1 = coordinator.captureSnapshot(false);
        assertFalse(snap1.isEmpty());
        assertEquals(1, snap1.summaries().size());
        assertEquals(reviewIdOne, snap1.summaries().get(0).id());
        assertEquals("device_action", snap1.summaries().get(0).kind());
        assertEquals("Save contact Test User", snap1.summaries().get(0).title());

        Set<String> applied = coordinator.applyDecisions(
            snap1,
            List.of(new AlphaHeadlessReviewCoordinator.PendingReviewDecision(reviewIdOne, "decline")),
            presenter
        );
        assertEquals(Set.of(reviewIdOne), applied);
        assertEquals(List.of(Boolean.FALSE), decisionsOne);
        assertTrue(presenter.dismissed.contains(reviewIdOne));
        assertTrue(coordinator.captureSnapshot(false).isEmpty());

        // Manual tap removes the card from subsequent snapshots and invokes choose exactly once.
        List<Boolean> decisionsTwo = new ArrayList<>();
        String reviewIdTwo = AlphaHeadlessDeviceActionClient.reviewIdForProposal("prop-contact-2");
        reviewer.review(
            reviewIdTwo,
            AlphaHeadlessDeviceActionClient.TRACKED_REVIEW_KIND,
            "Delete contact Temp",
            "Removes Temp from Contacts",
            "Delete",
            "Cancel",
            decisionsTwo::add
        );
        assertEquals(1, coordinator.captureSnapshot(false).summaries().size());
        presenter.shown.get(1).choose().accept(Boolean.TRUE);
        assertEquals(List.of(Boolean.TRUE), decisionsTwo);
        assertTrue(coordinator.captureSnapshot(false).isEmpty());

        // Unregistering a tracked proposal dismisses without approving or declining (choose.accept(null)).
        List<Boolean> decisionsThree = new ArrayList<>();
        String reviewIdThree = AlphaHeadlessDeviceActionClient.reviewIdForProposal("prop-contact-3");
        reviewer.review(
            reviewIdThree,
            AlphaHeadlessDeviceActionClient.TRACKED_REVIEW_KIND,
            "Dial 555-0100",
            "Opens dialer",
            "Dial",
            "Cancel",
            decisionsThree::add
        );
        coordinator.unregisterTrackedReview(reviewIdThree);
        assertEquals(1, decisionsThree.size());
        assertNull(decisionsThree.get(0));
        assertTrue(coordinator.captureSnapshot(false).isEmpty());

        // Non-decision notices (FILES_NOTICE) pass through to UI without entering pendingReviews.
        reviewer.review(
            AlphaHeadlessDeviceActionClient.reviewIdForProposal("prop-files-notice"),
            AlphaHeadlessDeviceActionClient.FILES_NOTICE,
            "Open Files to review this action.",
            "Return to Files.",
            "",
            "Decline",
            ignored -> {}
        );
        assertTrue(coordinator.captureSnapshot(false).isEmpty());
        coordinator.close();
    }
}
