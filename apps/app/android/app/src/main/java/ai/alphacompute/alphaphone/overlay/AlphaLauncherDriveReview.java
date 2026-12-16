// spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.RouteGate;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Phone-verified Drive review bridge for monolithic WebView launcher chat ({@code AlphaAgentPlugin}).
 * Reuses {@link AlphaDriveReview} over {@link CallerKind#NATIVE} and presents an explicit native Android
 * {@link AlertDialog} so page scripts, metadata, and spoken text can never forge or approve a Drive card.
 */
public final class AlphaLauncherDriveReview {
    private static final String TAG = "AlphaLauncherDriveReview";
    private static final int MAX_CACHED_ROOMS = 64;
    private static final int MAX_SSE_LINE_BYTES = 256 * 1024;
    private static final long ROOM_LOOKUP_TIMEOUT_SECONDS = 3L;

    private final Object roomLock = new Object();
    private long cachedEpoch;
    private final Map<String, String> conversationRooms = new LinkedHashMap<>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_CACHED_ROOMS;
        }
    };

    /** Strips any web-supplied {@code metadata.driveReviewTurn} from a conversation request body. */
    public static byte[] stripDriveReviewTurn(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) return rawBody;
        try {
            JSONObject payload = new JSONObject(new String(rawBody, StandardCharsets.UTF_8));
            JSONObject metadata = payload.optJSONObject("metadata");
            if (metadata == null || metadata.remove("driveReviewTurn") == null) return rawBody;
            return payload.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException ignored) {
            return rawBody;
        }
    }

    /** Clears all cached conversation-to-room mappings. */
    public void clear() {
        synchronized (roomLock) {
            conversationRooms.clear();
            cachedEpoch = 0L;
        }
    }

    /** True when {@code method} and {@code path} return conversation-to-room records ({@code GET}/{@code POST /api/conversations} or {@code POST /api/conversations/{id}/fork}). */
    public static boolean isConversationsCollectionRoute(String method, String path) {
        if (method == null || path == null) return false;
        String m = method.trim();
        String clean = path.trim();
        int query = clean.indexOf('?');
        if (query >= 0) clean = clean.substring(0, query);
        if ("/api/conversations".equals(clean) || "/api/conversations/".equals(clean)) {
            return "GET".equalsIgnoreCase(m) || "POST".equalsIgnoreCase(m);
        }
        return "POST".equalsIgnoreCase(m)
            && clean.startsWith("/api/conversations/")
            && clean.endsWith("/fork")
            && clean.indexOf('/', "/api/conversations/".length()) == clean.length() - "/fork".length();
    }

    /** Records conversation-to-room mappings from a {@code /api/conversations} response for {@code epoch}. */
    public void recordConversationRooms(long epoch, byte[] responseBody) {
        recordConversationRooms(epoch, responseBody, null);
    }

    private void recordConversationRooms(long epoch, byte[] responseBody, String priorityConversationId) {
        if (epoch <= 0L || responseBody == null || responseBody.length == 0) return;
        try {
            recordConversationRoomsJson(epoch, new JSONObject(new String(responseBody, StandardCharsets.UTF_8)), priorityConversationId);
        } catch (JSONException ignored) {
        }
    }

    /** Records conversation-to-room mappings from a Capacitor {@code request()} {@code data} payload for {@code epoch}. */
    public void recordConversationRooms(long epoch, Object data) {
        if (epoch <= 0L || data == null || data == JSONObject.NULL) return;
        if (data instanceof JSONObject root) {
            recordConversationRoomsJson(epoch, root, null);
        } else if (data instanceof String text && !text.isBlank()) {
            recordConversationRooms(epoch, text.getBytes(StandardCharsets.UTF_8), null);
        } else if (data instanceof byte[] bytes) {
            recordConversationRooms(epoch, bytes, null);
        }
    }

    private void recordConversationRoomsJson(long epoch, JSONObject root, String priorityConversationId) {
        if (epoch <= 0L || root == null) return;
        Map<String, String> parsed = AlphaBrokerTurnBridge.parseConversationRooms(root, priorityConversationId);
        if (parsed.isEmpty()) return;
        synchronized (roomLock) {
            syncEpochLocked(epoch);
            conversationRooms.putAll(parsed);
        }
    }

    private void syncEpochLocked(long epoch) {
        if (cachedEpoch != epoch) {
            conversationRooms.clear();
            cachedEpoch = epoch;
        }
    }

    private String cachedRoomId(long epoch, String conversationId) {
        if (epoch <= 0L || conversationId == null || conversationId.isBlank()) return "";
        synchronized (roomLock) {
            if (cachedEpoch != epoch) return "";
            String room = conversationRooms.get(conversationId.trim());
            return room == null ? "" : room;
        }
    }

    private String resolveRoomId(AgentChannel channel, long epoch, String conversationId, BooleanSupplier active) {
        String existing = cachedRoomId(epoch, conversationId);
        if (!existing.isEmpty()) return existing;
        if (channel == null || epoch <= 0L || !active.getAsBoolean()) return "";
        RouteGate gate = channel.policy().gate(CallerKind.RENDERER);
        if (gate.admit(gate.request("GET", "/api/conversations", false, null)).verdict() != RouteGate.Verdict.ADMITTED) {
            warnSkip("room_lookup_not_admitted");
            return "";
        }
        CompletableFuture<AgentChannel.Response> listing = AlphaAgentService.requestChecked(
            channel, epoch, CallerKind.RENDERER, "GET", "/api/conversations", null, Map.of()
        );
        try {
            AgentChannel.Response resp = listing.get(ROOM_LOOKUP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (resp != null && resp.status() >= 200 && resp.status() < 300 && active.getAsBoolean()) {
                recordConversationRooms(epoch, resp.body(), conversationId);
            } else if (resp != null) {
                warnSkip("room_lookup_http status=" + resp.status());
            } else {
                warnSkip("room_lookup_null_response");
            }
        } catch (Exception failed) {
            warnSkip("room_lookup_failed err=" + failed.getClass().getSimpleName());
        } finally {
            listing.cancel(false);
        }
        return cachedRoomId(epoch, conversationId);
    }

    static boolean isActivityLiveAndUnlocked(Context context, Activity activity) {
        if (context == null || activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        if (!AlphaIpcContract.isInteractiveAndUnlocked(context)) return false;
        if (activity instanceof LifecycleOwner owner) {
            return owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
        }
        return true;
    }

    /** Prepares a streaming monolithic chat turn with a phone-owned {@code driveReviewTurn} when eligible. */
    public PreparedStreamTurn prepareStreamingTurn(
        Context context,
        Supplier<Activity> activitySupplier,
        AgentChannel channel,
        long epoch,
        String method,
        String path,
        byte[] rawBody,
        BooleanSupplier active
    ) {
        return prepareStreamingTurn(context, activitySupplier, channel, epoch, method, path, rawBody, active, null);
    }

    PreparedStreamTurn prepareStreamingTurn(
        Context context,
        Supplier<Activity> activitySupplier,
        AgentChannel channel,
        long epoch,
        String method,
        String path,
        byte[] rawBody,
        BooleanSupplier active,
        AlphaHeadlessReviewCoordinator.ReviewPresenter customPresenter
    ) {
        if (rawBody == null || rawBody.length == 0 || !AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) {
            warnSkip("invalid_body_or_route");
            return new PreparedStreamTurn(rawBody, null);
        }
        JSONObject payload;
        try {
            payload = new JSONObject(new String(rawBody, StandardCharsets.UTF_8));
        } catch (JSONException ignored) {
            warnSkip("json_parse_failed");
            return new PreparedStreamTurn(rawBody, null);
        }
        JSONObject metadata = payload.optJSONObject("metadata");
        boolean modified = metadata != null && metadata.remove("driveReviewTurn") != null;
        byte[] sanitizedBody = modified ? payload.toString().getBytes(StandardCharsets.UTF_8) : rawBody;

        String convId = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
        if (convId == null || convId.isBlank() || context == null || activitySupplier == null
            || channel == null || epoch <= 0L || active == null || !active.getAsBoolean()) {
            warnSkip("missing_conv_or_host_state");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        if (AlphaBrokerTurnBridge.isMetadataSensitive(metadata)) {
            warnSkip("metadata_sensitive");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        if (!isActivityLiveAndUnlocked(context, activitySupplier.get())) {
            warnSkip("activity_not_live_or_unlocked");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        String roomId = resolveRoomId(channel, epoch, convId, active);
        if (roomId.isEmpty()) {
            warnSkip("room_not_found");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        if (channel.policy().servingEpoch() != epoch) {
            warnSkip("epoch_changed");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        if (!active.getAsBoolean()) {
            warnSkip("turn_inactive");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        String turnScope = UUID.randomUUID().toString();
        try {
            if (metadata == null) {
                metadata = new JSONObject();
                payload.put("metadata", metadata);
            }
            metadata.put("driveReviewTurn", turnScope);
        } catch (JSONException failed) {
            warnSkip("metadata_put_failed");
            return new PreparedStreamTurn(sanitizedBody, null);
        }
        BooleanSupplier live = () -> active.getAsBoolean()
            && channel.policy().servingEpoch() == epoch
            && isActivityLiveAndUnlocked(context, activitySupplier.get());
        AlphaHeadlessReviewCoordinator.Rpc nativeRpc = (rpcMethod, rpcPath, rpcBody) ->
            AlphaAgentService.requestChecked(channel, epoch, CallerKind.NATIVE, rpcMethod, rpcPath, rpcBody, Map.of());
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = customPresenter != null
            ? customPresenter
            : new NativeDriveReviewPresenter(context, activitySupplier, live);
        AlphaDriveReview review = new AlphaDriveReview(turnScope, roomId, live, nativeRpc, presenter);
        return new PreparedStreamTurn(payload.toString().getBytes(StandardCharsets.UTF_8), review);
    }

    private static void warnSkip(String reason) {
        try {
            Log.w(TAG, "skip reason=" + reason);
        } catch (RuntimeException ignored) {
        }
    }

    /** Stream turn state holding the sanitized/enriched request body and active Drive reviewer. */
    public static final class PreparedStreamTurn implements AutoCloseable {
        private final byte[] body;
        private final AlphaDriveReview review;
        private final ByteArrayOutputStream lineBuffer = new ByteArrayOutputStream();
        private boolean lineOverflow;
        private volatile boolean ended;

        PreparedStreamTurn(byte[] body, AlphaDriveReview review) {
            this.body = body;
            this.review = review;
        }

        public byte[] body() {
            return body;
        }

        public boolean hasDriveReview() {
            return review != null;
        }

        /** Feeds incremental SSE bytes into {@link AlphaDriveReview} without altering WebView delivery. */
        public void onSseChunk(byte[] chunk) {
            if (review == null || ended || chunk == null || chunk.length == 0) return;
            int start = 0;
            for (int end = 0; end < chunk.length; end++) {
                if (chunk[end] != '\n') continue;
                append(chunk, start, end - start);
                flushLine();
                if (ended) return;
                start = end + 1;
            }
            append(chunk, start, chunk.length - start);
        }

        private void append(byte[] data, int offset, int length) {
            if (length <= 0 || lineOverflow) return;
            if (lineBuffer.size() + length > MAX_SSE_LINE_BYTES) {
                lineBuffer.reset();
                lineOverflow = true;
                return;
            }
            lineBuffer.write(data, offset, length);
        }

        private void flushLine() {
            JSONObject event = AlphaBrokerTurnBridge.decodeSseLine(lineBuffer, lineOverflow);
            lineOverflow = false;
            if (event == null) return;
            String type = event.optString("type", "");
            if ("done".equals(type) || "error".equals(type) || "message".equals(type) || "final".equals(type)
                || !event.optString("failureKind", "").isBlank() || event.has("cutOffEffect")) {
                ended = true;
                return;
            }
            review.onProgress(event);
        }

        @Override public void close() {
            ended = true;
            if (review != null) review.close();
        }
    }

    /** Phone-only native {@link AlertDialog} presenter for monolithic launcher Drive approval cards. */
    private static final class NativeDriveReviewPresenter implements AlphaHeadlessReviewCoordinator.ReviewPresenter {
        private final Context context;
        private final Supplier<Activity> activitySupplier;
        private final BooleanSupplier live;
        private final Handler main = new Handler(Looper.getMainLooper());
        private ActiveDialog active;

        NativeDriveReviewPresenter(Context context, Supplier<Activity> activitySupplier, BooleanSupplier live) {
            this.context = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            this.activitySupplier = activitySupplier;
            this.live = live;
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
            main.post(() -> {
                if (active != null) {
                    active.dismissWithoutApproval();
                    active = null;
                }
                Activity activity = activitySupplier.get();
                if (!live.getAsBoolean() || !isActivityLiveAndUnlocked(context, activity)) {
                    if (choose != null) choose.accept(Boolean.FALSE);
                    return;
                }
                String safeApprove = approveLabel == null || approveLabel.isBlank() ? "Approve" : approveLabel.trim();
                String safeCancel = cancelLabel == null || cancelLabel.isBlank() ? "Decline" : cancelLabel.trim();
                ActiveDialog next = new ActiveDialog(reviewId, activity, choose);
                active = next;
                next.show(title == null ? "Drive approval" : title, detail == null ? "" : detail, safeApprove, safeCancel);
            });
        }

        @Override public void dismissReview(String reviewId) {
            main.post(() -> {
                if (active != null && (reviewId == null || reviewId.equals(active.reviewId))) {
                    ActiveDialog current = active;
                    active = null;
                    current.dismissWithoutApproval();
                }
            });
        }

        private final class ActiveDialog implements Application.ActivityLifecycleCallbacks {
            final String reviewId;
            private final Activity activity;
            private final Consumer<Boolean> choose;
            private final AtomicBoolean settled = new AtomicBoolean(false);
            private AlertDialog dialog;
            private boolean lifecycleRegistered;

            ActiveDialog(String reviewId, Activity activity, Consumer<Boolean> choose) {
                this.reviewId = reviewId;
                this.activity = activity;
                this.choose = choose;
            }

            void show(String title, String detail, String approveLabel, String cancelLabel) {
                try {
                    Application app = activity.getApplication();
                    if (app != null) {
                        app.registerActivityLifecycleCallbacks(this);
                        lifecycleRegistered = true;
                    }
                    dialog = new AlertDialog.Builder(activity)
                        .setTitle(title)
                        .setMessage(detail)
                        .setNegativeButton(cancelLabel, null)
                        .setPositiveButton(approveLabel, null)
                        .setCancelable(true)
                        .create();
                    dialog.setOwnerActivity(activity);
                    dialog.setCanceledOnTouchOutside(false);
                    Window window = dialog.getWindow();
                    if (window != null) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    }
                    dialog.setOnDismissListener(ignored -> settle(false));
                    dialog.show();
                    Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                    if (positive != null) {
                        positive.setFilterTouchesWhenObscured(true);
                        positive.setOnTouchListener((view, event) -> {
                            if ((event.getFlags() & MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) == 0) return false;
                            settle(false);
                            return true;
                        });
                        positive.setOnClickListener(ignored ->
                            settle(live.getAsBoolean() && isActivityLiveAndUnlocked(context, activity)));
                    }
                    Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                    if (negative != null) {
                        negative.setOnClickListener(ignored -> settle(false));
                    }
                } catch (RuntimeException unavailable) {
                    settle(false);
                }
            }

            void dismissWithoutApproval() {
                settle(false);
            }

            private void settle(boolean approved) {
                if (!settled.compareAndSet(false, true)) return;
                if (active == this) active = null;
                if (lifecycleRegistered) {
                    lifecycleRegistered = false;
                    Application app = activity.getApplication();
                    if (app != null) app.unregisterActivityLifecycleCallbacks(this);
                }
                if (dialog != null) {
                    dialog.setOnDismissListener(null);
                    try {
                        if (dialog.isShowing()) dialog.dismiss();
                    } catch (RuntimeException ignored) {
                    }
                    dialog = null;
                }
                if (choose != null) choose.accept(approved);
            }

            @Override public void onActivityPaused(Activity paused) {
                if (paused == activity) settle(false);
            }

            @Override public void onActivityDestroyed(Activity destroyed) {
                if (destroyed == activity) settle(false);
            }

            @Override public void onActivityCreated(Activity owner, Bundle state) {}
            @Override public void onActivityStarted(Activity owner) {}
            @Override public void onActivityResumed(Activity owner) {}
            @Override public void onActivityStopped(Activity owner) {}
            @Override public void onActivitySaveInstanceState(Activity owner, Bundle outState) {}
        }
    }
}
