package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.eliza.os.agent.AgentChannel;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Bridges Binder-forwarded native Assistant conversation turns in {@link AlphaAgentBrokerService}
 * with Headless Core's {@link AlphaHeadlessDeviceActionClient}, {@link AlphaHeadlessReviewCoordinator},
 * {@link AlphaDriveReview}, and gated {@link AlphaHeadlessViewOpenHandler.BrowserOpenReviewer}.
 */
public final class AlphaBrokerTurnBridge {
    private static final int MAX_CACHED_ROOMS = 64;
    private static final int MAX_SSE_LINE_BYTES = 256 * 1024;

    private final AlphaHeadlessDeviceActionClient deviceActionClient;
    private final AlphaHeadlessReviewCoordinator reviewCoordinator;
    private final AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter;
    private final Predicate<JSONObject> sensitiveCheck;
    private final Map<String, String> conversationRooms = Collections.synchronizedMap(
        new LinkedHashMap<String, String>(32, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > MAX_CACHED_ROOMS;
            }
        }
    );

    public AlphaBrokerTurnBridge(
        AlphaHeadlessDeviceActionClient deviceActionClient,
        AlphaHeadlessReviewCoordinator reviewCoordinator,
        AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter,
        Predicate<JSONObject> sensitiveCheck
    ) {
        this.deviceActionClient = deviceActionClient;
        this.reviewCoordinator = reviewCoordinator;
        this.reviewPresenter = reviewPresenter;
        this.sensitiveCheck = sensitiveCheck != null ? sensitiveCheck : metadata -> false;
    }

    /** Creates the production Headless Core bridge sharing the floating overlay controller's clients and presenter. */
    public static AlphaBrokerTurnBridge forCore(Context context) {
        Context appContext = context.getApplicationContext();
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(appContext);
        return new AlphaBrokerTurnBridge(
            controller.deviceActionClient(),
            controller.reviewCoordinator(),
            controller.externalReviewPresenter(),
            metadata -> AlphaHeadlessViewOpenHandler.isTurnSensitive(appContext, metadata)
        );
    }

    /** Caches conversation-to-room mappings from {@code GET}/{@code POST /api/conversations} replies for Drive reviews. */
    public void recordConversationRooms(byte[] responseBody) {
        if (responseBody == null || responseBody.length == 0) return;
        try {
            JSONObject root = new JSONObject(new String(responseBody, StandardCharsets.UTF_8));
            recordRoomObject(root);
            recordRoomObject(root.optJSONObject("conversation"));
            JSONArray list = root.optJSONArray("conversations");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    recordRoomObject(list.optJSONObject(i));
                }
            }
        } catch (JSONException ignored) {
        }
    }

    private void recordRoomObject(JSONObject record) {
        if (record == null) return;
        String id = record.optString("id", "").trim();
        String roomId = record.optString("roomId", "").trim();
        if (!id.isEmpty() && !roomId.isEmpty()) {
            conversationRooms.put(id, roomId);
        }
    }

    String cachedRoomId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return "";
        String room = conversationRooms.get(conversationId.trim());
        return room == null ? "" : room;
    }

    /** Returns a reviewer delegating gated {@code BROWSER_OPEN} cards to the shared owner review presenter. */
    public AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer() {
        if (reviewPresenter == null) return null;
        return (title, detail, approveLabel, cancelLabel, choose) -> reviewPresenter.showReview(
            null,
            "browser",
            title,
            detail,
            approveLabel,
            cancelLabel,
            choose
        );
    }

    /** Enriches a conversation turn with device-action enrollment headers, pre-turn pending reviews, and streaming Drive review. */
    public PreparedTurn prepareTurn(
        AgentChannel channel,
        String method,
        String path,
        byte[] body,
        Map<String, Object> headers,
        String viewClientId,
        boolean streamed,
        BooleanSupplier current
    ) {
        if (body == null || body.length == 0 || !AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) {
            return PreparedTurn.passthrough(body, headers, browserReviewer());
        }
        String turnPrompt = AlphaHeadlessViewOpenHandler.extractTurnPrompt(body);
        String turnScope = UUID.randomUUID().toString();
        Map<String, Object> mergedHeaders = new LinkedHashMap<>();
        if (headers != null) {
            mergedHeaders.putAll(headers);
        }
        boolean hasDeviceHeaders = false;
        if (deviceActionClient != null && channel != null) {
            Map<String, Object> deviceHeaders = deviceActionClient.prepareTurnHeaders(channel);
            if (deviceHeaders != null && !deviceHeaders.isEmpty()) {
                for (Map.Entry<String, Object> entry : deviceHeaders.entrySet()) {
                    mergedHeaders.putIfAbsent(entry.getKey(), entry.getValue());
                }
                hasDeviceHeaders = true;
            }
        }
        Map<String, Object> finalHeaders = AlphaAgentBrokerService.alignClientIdHeader(mergedHeaders, viewClientId);

        byte[] outgoingBody = body;
        AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews =
            AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot.EMPTY;
        AlphaDriveReview driveReview = null;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject metadata = payload.optJSONObject("metadata");
            boolean sensitive = isMetadataSensitive(metadata) || sensitiveCheck.test(metadata);
            boolean modified = false;
            if (reviewCoordinator != null && !sensitive) {
                preTurnReviews = reviewCoordinator.captureSnapshot(false);
                if (preTurnReviews != null && !preTurnReviews.isEmpty()) {
                    AlphaHeadlessReviewCoordinator.attachPendingReviewsMetadata(payload, preTurnReviews);
                    metadata = payload.optJSONObject("metadata");
                    modified = true;
                }
                if (streamed && channel != null && reviewPresenter != null) {
                    String convId = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
                    String roomId = cachedRoomId(convId);
                    if (!roomId.isEmpty()) {
                        driveReview = reviewCoordinator.driveReview(
                            channel,
                            turnScope,
                            roomId,
                            current != null ? current : () -> true,
                            reviewPresenter
                        );
                        if (driveReview != null) {
                            if (metadata == null) {
                                metadata = new JSONObject();
                                payload.put("metadata", metadata);
                            }
                            metadata.put("driveReviewTurn", turnScope);
                            modified = true;
                        }
                    }
                }
            }
            if (modified) {
                outgoingBody = payload.toString().getBytes(StandardCharsets.UTF_8);
            }
        } catch (JSONException ignored) {
        }

        return new PreparedTurn(
            this,
            outgoingBody,
            finalHeaders,
            turnPrompt,
            turnScope,
            hasDeviceHeaders,
            preTurnReviews,
            driveReview,
            browserReviewer()
        );
    }

    private static boolean isMetadataSensitive(JSONObject metadata) {
        if (metadata == null) return false;
        JSONObject observation = metadata.optJSONObject("observation");
        return observation != null && observation.optBoolean("sensitive", false);
    }

    private AlphaHeadlessDeviceActionClient.TrackedProposalReviewer trackedProposalReviewer() {
        if (reviewPresenter == null) {
            return (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                if (choose != null) choose.accept(null);
            };
        }
        return reviewPresenter::showReview;
    }

    /** Per-turn state bound to one Binder conversation request or stream. */
    public static final class PreparedTurn implements AutoCloseable {
        private final AlphaBrokerTurnBridge owner;
        private final byte[] body;
        private final Map<String, Object> headers;
        private final String turnPrompt;
        private final String turnScope;
        private final boolean hasDeviceHeaders;
        private final AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews;
        private final AlphaDriveReview driveReview;
        private final AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer;
        private final ByteArrayOutputStream sseLineBuffer = new ByteArrayOutputStream();
        private boolean sseLineOverflow;
        private volatile JSONObject terminalEvent;
        private volatile boolean completed;

        private PreparedTurn(
            AlphaBrokerTurnBridge owner,
            byte[] body,
            Map<String, Object> headers,
            String turnPrompt,
            String turnScope,
            boolean hasDeviceHeaders,
            AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews,
            AlphaDriveReview driveReview,
            AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer
        ) {
            this.owner = owner;
            this.body = body;
            this.headers = headers;
            this.turnPrompt = turnPrompt;
            this.turnScope = turnScope;
            this.hasDeviceHeaders = hasDeviceHeaders;
            this.preTurnReviews = preTurnReviews != null
                ? preTurnReviews
                : AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot.EMPTY;
            this.driveReview = driveReview;
            this.browserReviewer = browserReviewer;
        }

        static PreparedTurn passthrough(
            byte[] body,
            Map<String, Object> headers,
            AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer
        ) {
            return new PreparedTurn(
                null,
                body,
                headers,
                null,
                "",
                false,
                AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot.EMPTY,
                null,
                browserReviewer
            );
        }

        public byte[] body() {
            return body;
        }

        public Map<String, Object> headers() {
            return headers;
        }

        public String turnPrompt() {
            return turnPrompt;
        }

        public AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer() {
            return browserReviewer;
        }

        /** Feeds incremental SSE bytes to {@link AlphaDriveReview} and captures the terminal reply event. */
        public void onSseChunk(byte[] chunk) {
            if (owner == null || chunk == null || chunk.length == 0) return;
            int start = 0;
            for (int end = 0; end < chunk.length; end++) {
                if (chunk[end] != '\n') continue;
                appendSseBytes(chunk, start, end - start);
                flushSseLine();
                start = end + 1;
            }
            appendSseBytes(chunk, start, chunk.length - start);
        }

        private void appendSseBytes(byte[] data, int offset, int length) {
            if (length <= 0 || sseLineOverflow) return;
            if (sseLineBuffer.size() + length > MAX_SSE_LINE_BYTES) {
                sseLineBuffer.reset();
                sseLineOverflow = true;
                return;
            }
            sseLineBuffer.write(data, offset, length);
        }

        private void flushSseLine() {
            boolean dropped = sseLineOverflow;
            sseLineOverflow = false;
            if (dropped || sseLineBuffer.size() == 0) {
                sseLineBuffer.reset();
                return;
            }
            String line = new String(sseLineBuffer.toByteArray(), StandardCharsets.UTF_8).trim();
            sseLineBuffer.reset();
            if (line.isEmpty()) return;
            String jsonText = line.startsWith("data:") ? line.substring(5).trim() : line;
            if (!jsonText.startsWith("{")) return;
            try {
                JSONObject event = new JSONObject(jsonText);
                if (driveReview != null) {
                    driveReview.onProgress(event);
                }
                String type = event.optString("type", "");
                if ("done".equals(type) || "reply_ready".equals(type) || "message".equals(type) || "final".equals(type)) {
                    terminalEvent = event;
                }
            } catch (JSONException ignored) {
            }
        }

        /** Runs post-turn device-action proposal polling and unified review coordination for a completed turn. */
        public void onTurnComplete(AgentChannel channel, byte[] unaryReplyBody, BooleanSupplier current) {
            if (owner == null || completed) return;
            completed = true;
            flushSseLine();
            close();
            if (channel == null || (current != null && !current.getAsBoolean())) return;
            JSONObject root = terminalEvent;
            if (root == null && unaryReplyBody != null && unaryReplyBody.length > 0) {
                try {
                    root = new JSONObject(new String(unaryReplyBody, StandardCharsets.UTF_8));
                } catch (JSONException ignored) {
                }
            }
            JSONArray actionResults = root != null ? root.optJSONArray("actionResults") : null;
            String turnKey = AlphaHeadlessViewOpenHandler.extractTurnKey(root, turnScope);
            BooleanSupplier live = current != null ? current : () -> true;

            if (hasDeviceHeaders && owner.deviceActionClient != null) {
                AlphaFilesReply terminal = AlphaFilesReply.from(root);
                AlphaHeadlessDeviceActionClient.FilesTurn filesTurn = new AlphaHeadlessDeviceActionClient.FilesTurn(
                    terminal,
                    AlphaFilesReply.Mode.TYPED,
                    live,
                    () -> true,
                    null,
                    owner.reviewPresenter != null ? owner.reviewPresenter::dismissReview : ignored -> {},
                    AlphaHeadlessDeviceActionClient.calendarPromptAllowsDraft(turnPrompt)
                );
                owner.deviceActionClient.pollAndReviewPendingProposalsAsync(
                    channel,
                    owner.trackedProposalReviewer(),
                    filesTurn
                );
            }

            if (owner.reviewCoordinator != null && owner.reviewPresenter != null) {
                AlphaHeadlessReviewCoordinator.EmailDraft emailDraft = actionResults != null
                    ? AlphaHeadlessReviewCoordinator.extractEmailDraft(actionResults, turnKey)
                    : null;
                List<AlphaHeadlessReviewCoordinator.PendingReviewDecision> decisions = actionResults != null
                    ? AlphaHeadlessReviewCoordinator.extractPendingReviewDecisions(actionResults)
                    : List.of();
                Set<String> decidedIds = owner.reviewCoordinator.applyDecisions(
                    preTurnReviews,
                    decisions,
                    owner.reviewPresenter
                );
                if (emailDraft != null) {
                    owner.reviewCoordinator.presentEmailDraftAsync(emailDraft, owner.reviewPresenter);
                }
                owner.reviewCoordinator.pollAndReviewPendingAsync(channel, owner.reviewPresenter, decidedIds);
            }
        }

        @Override public void close() {
            if (driveReview != null) {
                driveReview.close();
            }
        }
    }
}
