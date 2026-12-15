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
        final List<CompletableFuture<AgentChannel.Response>> prepares = new ArrayList<>();
        final AlphaDriveReview review;
        boolean live = true;
        String title, detail, visibleId, dismissed;
        Consumer<Boolean> tap;

        Session() {
            review = new AlphaDriveReview(TURN, ROOM, () -> live, (method, path, body) -> {
                assertEquals("POST", method);
                assertEquals("/api/alpha-runtime/drive-review", path);
                JSONObject req;
                try {
                    req = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    requests.add(req);
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
                if ("prepare".equals(req.optString("phase"))) {
                    CompletableFuture<AgentChannel.Response> future = new CompletableFuture<>();
                    prepares.add(future);
                    return future;
                }
                return CompletableFuture.completedFuture(null);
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
            assertFalse("Expected pending prepare RPC", prepares.isEmpty());
            String raw = card.toString();
            String digest = AlphaHeadlessDeviceActionClient.sha256Hex(raw);
            JSONObject response = new JSONObject().put("card", changed ? raw + " " : raw).put("digest", digest);
            prepares.get(prepares.size() - 1).complete(
                new AgentChannel.Response(200, response.toString().getBytes(StandardCharsets.UTF_8)));
            return digest;
        }

        void answerStatus(int status) {
            assertFalse("Expected pending prepare RPC", prepares.isEmpty());
            prepares.get(prepares.size() - 1).complete(
                new AgentChannel.Response(status, "{}".getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static JSONObject steps(JSONObject... entries) throws Exception {
        JSONArray array = new JSONArray();
        for (JSONObject entry : entries) array.put(entry);
        return new JSONObject().put("type", "steps").put("steps", array);
    }

    private static JSONObject stepEntry(String name, String status) throws Exception {
        return new JSONObject().put("name", name).put("label", "Drive").put("status", status);
    }

    private static JSONObject step(String name, String status) throws Exception {
        return steps(stepEntry(name, status));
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

    @Test public void formatsHumanReadableCardsWithoutInternalNoise() throws Exception {
        Session list = offer("DRIVE_LIST_FILES", new JSONObject()
            .put("action", "list_files")
            .put("accountId", "d0456832-1111-2222-3333-444455556666")
            .put("limit", 25));
        assertEquals("List Drive files", list.title);
        assertEquals("Account: owner@example.test\nLimit: up to 25 items", list.detail);
        assertFalse(list.detail.contains("accountId"));
        assertFalse(list.detail.contains("action ="));
        assertFalse(list.detail.contains("d0456832"));

        Session search = offer("DRIVE_SEARCH_FILES", new JSONObject()
            .put("action", "search_files")
            .put("accountId", "connection-1")
            .put("query", "Q4 budget\nPublic link")
            .put("limit", 10));
        assertEquals("Search Drive", search.title);
        assertTrue(search.detail.contains("Account: owner@example.test"));
        assertTrue(search.detail.contains("Search: Q4 budget Public link"));
        assertTrue(search.detail.contains("Limit: up to 10 items"));
        assertFalse(search.detail.contains("\nPublic link"));
    }

    @Test public void supportsSequentialMultiStepDriveCardsInOneTurnWithoutDuplicatePrepares() throws Exception {
        Session s = new Session();
        // Step 1: search files
        s.review.onProgress(step("DRIVE_SEARCH_FILES", "running"));
        assertEquals(1, s.requests.size());
        JSONObject searchCard = card("DRIVE_SEARCH_FILES").put("parameters", new JSONObject()
            .put("accountId", "connection-1").put("query", "Q4 roadmap").put("limit", 10));
        String digest1 = s.answer(searchCard, false);
        assertEquals("Search Drive", s.title);
        Consumer<Boolean> firstTap = s.tap;

        // Approve Step 1
        firstTap.accept(true);
        assertEquals(2, s.requests.size());
        assertEquals("decide", s.requests.get(1).getString("phase"));
        assertEquals(digest1, s.requests.get(1).getString("digest"));
        assertTrue(s.requests.get(1).getBoolean("approved"));

        // Repeated progress events while Step 1 is still running must NOT issue a duplicate prepare.
        s.review.onProgress(step("DRIVE_SEARCH_FILES", "running"));
        s.review.onProgress(new JSONObject().put("type", "tool").put("name", "DRIVE_SEARCH_FILES"));
        assertEquals(2, s.requests.size());

        // Step 1 completes and Step 2 (read file) begins in the same turn.
        s.review.onProgress(steps(
            stepEntry("DRIVE_SEARCH_FILES", "done"),
            stepEntry("DRIVE_READ_FILE", "running")));
        assertEquals(3, s.requests.size());
        assertEquals("prepare", s.requests.get(2).getString("phase"));
        assertEquals("DRIVE_READ_FILE", s.requests.get(2).getString("action"));

        JSONObject readCard = card("DRIVE_READ_FILE").put("parameters", new JSONObject()
            .put("accountId", "connection-1").put("fileId", "doc1"));
        String digest2 = s.answer(readCard, false);
        assertEquals("Read Drive file", s.title);

        // Stale tap from Card #1 must never settle Card #2.
        firstTap.accept(false);
        assertEquals(3, s.requests.size());

        // Approve Step 2
        s.tap.accept(true);
        assertEquals(4, s.requests.size());
        assertEquals("decide", s.requests.get(3).getString("phase"));
        assertEquals("DRIVE_READ_FILE", s.requests.get(3).getString("action"));
        assertEquals(digest2, s.requests.get(3).getString("digest"));
        assertTrue(s.requests.get(3).getBoolean("approved"));
    }

    @Test public void supportsSameActionTwiceInOneTurnAfterFirstStepCompletes() throws Exception {
        Session s = new Session();
        s.review.onProgress(step("DRIVE_READ_FILE", "running"));
        JSONObject firstCard = card("DRIVE_READ_FILE").put("parameters", new JSONObject()
            .put("accountId", "connection-1").put("fileId", "doc1"));
        s.answer(firstCard, false);
        s.tap.accept(true);
        assertEquals(2, s.requests.size());

        // Second DRIVE_READ_FILE in the same turn after first finishes.
        s.review.onProgress(steps(
            stepEntry("DRIVE_READ_FILE", "done"),
            stepEntry("DRIVE_READ_FILE", "running")));
        assertEquals(3, s.requests.size());
        assertEquals("prepare", s.requests.get(2).getString("phase"));
        assertEquals("DRIVE_READ_FILE", s.requests.get(2).getString("action"));
        JSONObject secondCard = card("DRIVE_READ_FILE").put("parameters", new JSONObject()
            .put("accountId", "connection-1").put("fileId", "doc2"));
        String digest2 = s.answer(secondCard, false);
        assertTrue(s.detail.contains("doc2"));
        s.tap.accept(true);
        assertEquals(4, s.requests.size());
        assertEquals(digest2, s.requests.get(3).getString("digest"));
    }

    @Test public void decliningFirstCardBlocksSubsequentCardsAndNonReviewed409DoesNotWedgeTurn() throws Exception {
        // Declining Step 1 closes the review for the rest of the turn.
        Session declined = new Session();
        declined.review.onProgress(step("DRIVE_SEARCH_FILES", "running"));
        declined.answer(card("DRIVE_SEARCH_FILES").put("parameters", new JSONObject()
            .put("accountId", "connection-1").put("query", "budget")), false);
        declined.tap.accept(false);
        assertEquals(2, declined.requests.size());
        assertFalse(declined.requests.get(1).getBoolean("approved"));
        declined.review.onProgress(steps(
            stepEntry("DRIVE_SEARCH_FILES", "done"),
            stepEntry("DRIVE_READ_FILE", "running")));
        assertEquals(2, declined.requests.size());

        // A 409 for a step with no review card (e.g. direct DRIVE_SHOW_DRIVE) must not wedge a later reviewed step.
        Session directThenRead = new Session();
        directThenRead.review.onProgress(step("DRIVE_SHOW_DRIVE", "running"));
        assertEquals(1, directThenRead.requests.size());
        directThenRead.answerStatus(409);
        assertNull(directThenRead.tap);
        directThenRead.review.onProgress(step("DRIVE_SHOW_DRIVE", "running"));
        assertEquals(1, directThenRead.requests.size());
        directThenRead.review.onProgress(steps(
            stepEntry("DRIVE_SHOW_DRIVE", "done"),
            stepEntry("DRIVE_READ_FILE", "running")));
        assertEquals(2, directThenRead.requests.size());
        directThenRead.answer(card("DRIVE_READ_FILE").put("parameters", new JSONObject()
            .put("accountId", "connection-1").put("fileId", "doc1")), false);
        assertNotNull(directThenRead.tap);
        directThenRead.review.close();
        assertEquals(directThenRead.visibleId, directThenRead.dismissed);
    }
}
