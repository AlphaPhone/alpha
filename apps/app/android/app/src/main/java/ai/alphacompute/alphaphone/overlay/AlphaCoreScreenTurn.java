package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.SuiteScreenObservation;
import android.os.SystemClock;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/** One native Ask Alpha turn offered to the packaged SDK worker. */
final class AlphaCoreScreenTurn {
    enum End { FINISHED, UNAVAILABLE, FAILED }
    enum Action { NOT_SENT, PENDING, APPLIED, REFUSED }

    record Result(End end, String text, String failureKind, long retryAfterMs) {}

    @FunctionalInterface
    interface Review {
        void show(String title, String detail, Consumer<Boolean> choose);
    }

    private final JSONObject input;
    private final long deadline = SystemClock.elapsedRealtime() + SuiteScreenObservation.ACTION_TURN_LIMIT_MS;
    private final BooleanSupplier alive;
    private final BooleanSupplier onScreen;
    private final Consumer<String> preview;
    private final Review review;
    private final Supplier<Runnable> yieldFocus;
    private final Set<String> chatRoutes;
    private final String stopRoute;
    private final String id = UUID.randomUUID().toString();
    final AlphaNativeScreen.Description description;
    final CompletableFuture<Result> result = new CompletableFuture<>();
    private final AtomicReference<Action> action = new AtomicReference<>(Action.NOT_SENT);
    private AlphaNativeScreen.ReviewPreview preparedReview;
    private String approvedNonce;
    private AlphaNativeScreen.Operation approvedAction;
    private Object reviewPresentation;

    AlphaCoreScreenTurn(String conversation, String room, String text, AlphaNativeScreen.Description description,
        BooleanSupplier alive, BooleanSupplier onScreen,
        Consumer<String> preview, Review review, Supplier<Runnable> yieldFocus) throws JSONException {
        this.description = java.util.Objects.requireNonNull(description);
        this.alive = alive;
        this.onScreen = onScreen;
        this.preview = preview;
        this.review = review;
        this.yieldFocus = yieldFocus;
        String base = "/api/conversations/" + conversation + "/messages";
        stopRoute = "/api/turns/" + room + "/abort";
        chatRoutes = Set.of(base, base + "/stream");
        input = new JSONObject().put("id", id).put("text", text)
            .put("conversation", new JSONObject().put("id", conversation).put("roomId", room));
    }

    JSONObject input() { return input; }

    String id() { return id; }

    long remainingMillis() { return Math.max(0, deadline - SystemClock.elapsedRealtime()); }

    /** Whether the turn still runs: it outlives the owner or the agent leaving the screen it started on, and ends only when it finishes, is stopped or replaced, the agent restarts, or its time runs out. */
    boolean current() { return !result.isDone() && remainingMillis() > 0 && alive.getAsBoolean(); }

    /** Whether the turn may still read and act on the Alpha screen it started on. */
    boolean onScreen() { return current() && onScreen.getAsBoolean(); }

    boolean beginAction() {
        return current() && action.compareAndSet(Action.NOT_SENT, Action.PENDING);
    }

    void settleAction(boolean applied) {
        action.compareAndSet(Action.PENDING, applied ? Action.APPLIED : Action.REFUSED);
    }

    Action action() { return action.get(); }

    Runnable yieldFocus() { return onScreen() ? yieldFocus.get() : null; }

    boolean admitsStop(String route) { return stopRoute.equals(route); }

    boolean admitsAgentRoute(String route) {
        return chatRoutes.contains(route) || Set.of("/api/status", "/api/client-devices/capabilities",
            "/api/client-devices/context", "/api/client-devices/proposals").contains(route)
            || route.matches("/api/client-devices/proposals/[A-Za-z0-9_-]{1,128}/(decision|claim|receipt)");
    }

    void review(String title, String detail, AlphaNativeScreen.Operation action, Consumer<Boolean> choose) {
        approvedAction = null;
        approvedNonce = null;
        Object presentation = new Object();
        reviewPresentation = presentation;
        if (!onScreen() || title.isBlank() || title.length() > 160 || detail.length() > 4_200) {
            reviewPresentation = null;
            choose.accept(null);
            return;
        }
        AlphaNativeScreen.ReviewPreview prepared = preparedReview;
        review.show(title, detail, approved -> {
            boolean currentPresentation = reviewPresentation == presentation;
            if (currentPresentation) reviewPresentation = null;
            if (!currentPresentation || approved == null || !onScreen()) {
                choose.accept(null);
                return;
            }
            if (approved && action != null) {
                approvedAction = action;
            } else if (approved && prepared != null && preparedReview == prepared
                && prepared.title().equals(title) && prepared.detail().equals(detail)) {
                approvedNonce = prepared.nonce();
            }
            choose.accept(approved);
        });
    }

    void prepared(AlphaNativeScreen.ReviewPreview preview) {
        preparedReview = preview;
        approvedNonce = null;
        approvedAction = null;
    }

    boolean consumeActionReview(AlphaNativeScreen.Operation action) {
        if (!onScreen() || !action.equals(approvedAction)) return false;
        approvedAction = null;
        return true;
    }

    boolean consumeReview(String nonce) {
        if (!onScreen() || approvedNonce == null || !approvedNonce.equals(nonce)) return false;
        prepared(null);
        return true;
    }

    void reply(JSONObject reply) {
        String text = reply.optString("text", "");
        switch (reply.optString("kind")) {
            case "preview" -> { if (current()) preview.accept(text); }
            case "finished" -> end(End.FINISHED, text);
            case "unavailable" -> end(End.UNAVAILABLE, "");
            case "failed" -> result.complete(new Result(End.FAILED, "", reply.optString("failureKind", ""),
                reply.optLong("retryAfterMs", -1L)));
            default -> { }
        }
    }

    void end(End end, String text) { result.complete(new Result(end, text, "", -1L)); }
}
