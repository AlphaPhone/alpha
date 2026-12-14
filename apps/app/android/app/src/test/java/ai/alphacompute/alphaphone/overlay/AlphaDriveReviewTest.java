package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.*;

import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaDriveReviewTest {
    private static final String TURN = UUID.randomUUID().toString();
    private static final String ROOM = UUID.randomUUID().toString();
    private static final String SHARE = "DRIVE_SHARE_FILE";

    private static final class Session implements AlphaHeadlessReviewCoordinator.ReviewPresenter {
        final List<JSONObject> requests = new ArrayList<>();
        final CompletableFuture<AgentChannel.Response> prepare = new CompletableFuture<>();
        final AlphaDriveReview review;
        boolean live = true;
        String title, detail, visibleId, dismissed;
        Consumer<Boolean> tap;

        Session() {
            review = new AlphaDriveReview(TURN, ROOM, () -> live, (method, path, body) -> {
                assertEquals("POST", method);
                assertEquals("/api/alpha-runtime/drive-review", path);
                try {
                    requests.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
                return requests.size() == 1 ? prepare : CompletableFuture.completedFuture(null);
            }, this);
        }

        @Override public void showReview(String reviewId, String kind, String heading, String text, String approve,
                                         String decline, Consumer<Boolean> choose) {
            assertEquals("drive", kind);
            assertTrue(reviewId.startsWith("drive:"));
            title = heading;
            detail = text;
            visibleId = reviewId;
            tap = choose;
        }

        @Override public void dismissReview(String reviewId) {
            dismissed = reviewId;
        }

        String answer(JSONObject card, boolean changed) throws Exception {
            String raw = card.toString();
            String digest = AlphaHeadlessDeviceActionClient.sha256Hex(raw);
            JSONObject response = new JSONObject().put("card", changed ? raw + " " : raw).put("digest", digest);
            prepare.complete(new AgentChannel.Response(200, response.toString().getBytes(StandardCharsets.UTF_8)));
            return digest;
        }
    }

    private static JSONObject step(String name, String status) throws Exception {
        return new JSONObject().put("type", "steps").put("steps", new JSONArray()
            .put(new JSONObject().put("name", name).put("label", "Drive").put("status", status)));
    }

    private static JSONObject card(String name) throws Exception {
        return new JSONObject().put("action", name).put("turn", TURN).put("room", ROOM)
            .put("id", UUID.randomUUID().toString()).put("account", "owner@example.test")
            .put("expiresAt", System.currentTimeMillis() + 45_000)
            .put("parameters", new JSONObject().put("accountId", "connection-1").put("fileId", "doc1")
                .put("permType", "anyone").put("role", "reader"));
    }

    @Test public void usesOnlyRunningDriveStepAndTapsSettleExactCardOnce() throws Exception {
        Session s = new Session();
        s.review.onProgress(step("VIEWS", "running"));
        s.review.onProgress(step(SHARE, "done"));
        assertTrue(s.requests.isEmpty());
        s.review.onProgress(step(SHARE, "running"));
        s.review.onProgress(new JSONObject().put("type", "tool").put("name", SHARE));
        assertEquals(1, s.requests.size());
        JSONObject prepare = s.requests.get(0);
        assertEquals("prepare", prepare.getString("phase"));
        assertEquals(SHARE, prepare.getString("action"));
        assertEquals(TURN, prepare.getString("turn"));
        assertEquals(ROOM, prepare.getString("room"));
        String digest = s.answer(card(SHARE), false);
        assertTrue(s.title.contains("High risk"));
        for (String field : List.of("Public link", "reader", "doc1", "owner@example.test")) assertTrue(s.detail.contains(field));
        assertEquals(1, s.requests.size());
        s.tap.accept(true);
        s.tap.accept(false);
        assertEquals(2, s.requests.size());
        JSONObject decision = s.requests.get(1);
        assertEquals(6, decision.length());
        assertEquals("decide", decision.getString("phase"));
        assertEquals(digest, decision.getString("digest"));
        assertTrue(decision.getBoolean("approved"));
        assertFalse(decision.toString().contains("doc1"));
    }

    @Test public void staleQueuedOffersAndLateTapsCannotCrossOwnersOrTurnClosure() throws Exception {
        Session late = new Session();
        late.review.onProgress(step(SHARE, "running"));
        late.live = false;
        late.answer(card(SHARE), false);
        assertNull(late.tap);
        Session changed = new Session();
        changed.review.onProgress(step(SHARE, "running"));
        changed.answer(card(SHARE), false);
        changed.live = false;
        changed.tap.accept(true);
        assertEquals(1, changed.requests.size());
        Session stopped = new Session();
        stopped.review.onProgress(step(SHARE, "running"));
        stopped.answer(card(SHARE), false);
        stopped.review.close();
        assertEquals(stopped.visibleId, stopped.dismissed);
        stopped.tap.accept(true);
        assertEquals(1, stopped.requests.size());
    }

    @Test public void mismatchedIncompleteUnboundedAndUnverifiedSharedTrashOffersStayHidden() throws Exception {
        for (String bad : List.of("room", "turn", "action", "digest", "expiresAt", "role", "accountId", "limit", "abuse", "shared")) {
            String op = "shared".equals(bad) ? "DRIVE_EMPTY_TRASH" : SHARE;
            Session s = new Session();
            s.review.onProgress(step(op, "running"));
            JSONObject card = card(op);
            JSONObject params = card.getJSONObject("parameters");
            switch (bad) {
                case "room", "turn", "action" -> card.put(bad, "other");
                case "expiresAt" -> card.put(bad, 1L);
                case "role", "accountId" -> params.remove(bad);
                case "limit" -> params.put("limit", 51);
                case "abuse" -> params.put("acknowledgeAbuse", true);
                case "shared" -> params.put("driveId", "shared-1");
            }
            s.answer(card, "digest".equals(bad));
            assertNull(bad, s.tap);
        }

        String revoke = "DRIVE_REVOKE_PERMISSION";
        JSONObject card = card(revoke);
        JSONObject params = card.getJSONObject("parameters");
        params.remove("permType");
        params.put("permissionId", "p1").put("targetLabel", "alex@example.test");
        for (String missing : List.of("targetLabel", "role", "permissionId")) {
            Session s = new Session();
            Object value = params.remove(missing);
            s.review.onProgress(step(revoke, "running"));
            s.answer(card, false);
            assertNull(missing, s.tap);
            params.put(missing, value);
        }
        Session complete = new Session();
        complete.review.onProgress(step(revoke, "running"));
        complete.answer(card, false);
        assertNotNull(complete.tap);
        assertTrue(complete.detail.contains("alex@example.test"));
        assertTrue(complete.detail.contains("reader"));
        complete.tap.accept(false);
        assertFalse(complete.requests.get(1).getBoolean("approved"));
    }

    private static Session offer(String action, JSONObject parameters) throws Exception {
        Session s = new Session();
        s.review.onProgress(step(action, "running"));
        s.answer(card(action).put("parameters", parameters), false);
        return s;
    }

    @Test public void permissionUpdatesNeedResolvedRecipientAndIdentifyPublicLinks() throws Exception {
        String action = "DRIVE_UPDATE_PERMISSION";
        JSONObject params = new JSONObject().put("accountId", "connection-1").put("fileId", "doc1")
            .put("permissionId", "perm1").put("publicBadge", true).put("role", "reader");
        assertNull(offer(action, params).tap);
        assertNull(offer(action, params.put("targetLabel", " ")).tap);
        Session valid = offer(action, params.put("targetLabel", "Anyone with the link"));
        assertNotNull(valid.tap);
        assertTrue(valid.title.contains("High risk"));
        for (String field : List.of("Public link", "Anyone with the link", "reader", "perm1")) {
            assertTrue(field, valid.detail.contains(field));
        }
    }

    @Test public void proposalDenialNeedsRecipientAndAcceptanceAlsoNeedsRole() throws Exception {
        String action = "DRIVE_RESOLVE_ACCESS_PROPOSAL";
        JSONObject params = new JSONObject().put("accountId", "connection-1").put("fileId", "doc1")
            .put("proposalId", "proposal1").put("accept", false);
        assertNull(offer(action, params).tap);
        params.put("targetLabel", "guest@example.test");
        assertNotNull(offer(action, params).tap);
        assertNull(offer(action, params.put("accept", true)).tap);
        params.put("role", "writer").put("externalRecipient", true);
        Session valid = offer(action, params);
        assertNotNull(valid.tap);
        assertTrue(valid.detail.contains("outside your organization"));
        assertTrue(valid.detail.contains("guest@example.test"));
        assertTrue(valid.detail.contains("writer"));
        params.remove("targetLabel");
        assertNull(offer(action, params).tap);
    }

    @Test public void dismissingBoundedReadAlwaysDeclinesAndCheckingSharedTrashIsMandatory() throws Exception {
        for (String op : List.of("DRIVE_READ_FILE", "DRIVE_EMPTY_TRASH")) {
            Session s = new Session();
            JSONObject card = card(op);
            if ("DRIVE_EMPTY_TRASH".equals(op)) {
                card.getJSONObject("parameters").put("driveId", "shared-1");
                card.put("canDeleteChildren", true);
            }
            s.review.onProgress(step(op, "running"));
            s.answer(card, false);
            assertNotNull(s.tap);
            s.tap.accept(null);
            assertFalse(s.requests.get(1).getBoolean("approved"));
        }
    }
}
