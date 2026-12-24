package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.eliza.os.agent.AgentChannel;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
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

    /** Verified IPC caller and active resident owner/session binding for broker turn state. */
    public record TurnScope(String callerOwner, AlphaAgentService.Session session, String calendarPackage, boolean calendarOwner) {
        public TurnScope(String callerOwner, AlphaAgentService.Session session) {
            this(callerOwner, session, null, false);
        }

        public boolean isValid() {
            return callerOwner != null && !callerOwner.isBlank()
                && session != null && session.epoch() > 0L
                && session.ownerScope() != null && !session.ownerScope().isBlank();
        }
    }

    private record ConversationRoomKey(String callerOwner, String ownerScope, long epoch, String conversationId) {}

    private final AlphaHeadlessDeviceActionClient deviceActionClient;
    private final AlphaHeadlessReviewCoordinator reviewCoordinator;
    private final AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter;
    private final Predicate<JSONObject> sensitiveCheck;
    private final Supplier<BooleanSupplier> directSourceCapture;
    private final Supplier<BooleanSupplier> calendarSheetCapture;
    private final Function<String, AlphaHeadlessDeviceActionClient.CalendarReadSource> calendarReadCapture;
    private final Object roomLock = new Object();
    private AlphaAgentService.Session activeSession;
    private final Map<ConversationRoomKey, String> conversationRooms = new LinkedHashMap<>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<ConversationRoomKey, String> eldest) {
            return size() > MAX_CACHED_ROOMS;
        }
    };
    private record ConversationVisit(String id, String callId, Object page) {}
    private record RetiredCall(String owner, String callId) {}
    private final Map<TurnScope, ConversationVisit> activeConversations = new LinkedHashMap<>();
    private final Map<RetiredCall, Boolean> retiredCalls = new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<RetiredCall, Boolean> eldest) {
            return size() > MAX_CACHED_ROOMS;
        }
    };

    public record ChatTurn(BooleanSupplier current, BooleanSupplier samePage) {
        static final ChatTurn NONE = new ChatTurn(() -> false, () -> false);
    }

    public AlphaBrokerTurnBridge(
        AlphaHeadlessDeviceActionClient deviceActionClient,
        AlphaHeadlessReviewCoordinator reviewCoordinator,
        AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter,
        Predicate<JSONObject> sensitiveCheck
    ) {
        this(deviceActionClient, reviewCoordinator, reviewPresenter, sensitiveCheck, () -> () -> false);
    }

    public AlphaBrokerTurnBridge(
        AlphaHeadlessDeviceActionClient deviceActionClient,
        AlphaHeadlessReviewCoordinator reviewCoordinator,
        AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter,
        Predicate<JSONObject> sensitiveCheck,
        Supplier<BooleanSupplier> directSourceCapture
    ) {
        this(deviceActionClient, reviewCoordinator, reviewPresenter, sensitiveCheck, directSourceCapture, () -> () -> false, caller -> null);
    }

    AlphaBrokerTurnBridge(
        AlphaHeadlessDeviceActionClient deviceActionClient,
        AlphaHeadlessReviewCoordinator reviewCoordinator,
        AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter,
        Predicate<JSONObject> sensitiveCheck,
        Supplier<BooleanSupplier> directSourceCapture,
        Supplier<BooleanSupplier> calendarSheetCapture,
        Function<String, AlphaHeadlessDeviceActionClient.CalendarReadSource> calendarReadCapture
    ) {
        this.calendarReadCapture = calendarReadCapture;
        this.calendarSheetCapture = calendarSheetCapture;
        this.deviceActionClient = deviceActionClient;
        this.reviewCoordinator = reviewCoordinator;
        this.reviewPresenter = reviewPresenter;
        this.sensitiveCheck = sensitiveCheck != null ? sensitiveCheck : metadata -> false;
        this.directSourceCapture = directSourceCapture != null ? directSourceCapture : () -> () -> false;
    }

    /** Creates the production Headless Core bridge sharing the floating overlay controller's clients and presenter. */
    public static AlphaBrokerTurnBridge forCore(Context context) {
        Context appContext = context.getApplicationContext();
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(appContext);
        return new AlphaBrokerTurnBridge(
            controller.deviceActionClient(),
            controller.reviewCoordinator(),
            controller.externalReviewPresenter(),
            metadata -> AlphaHeadlessViewOpenHandler.isTurnSensitive(appContext, metadata),
            controller::captureBrokerDirectOpenSource,
            controller::captureBrokerCalendarSheet,
            controller::captureBrokerCalendarRead
        );
    }

    /** Clears all cached Drive room mappings and active conversation bindings across session/broker shutdown. */
    public void clearSessionState() {
        synchronized (roomLock) {
            conversationRooms.clear();
            activeConversations.clear();
            retiredCalls.clear();
            activeSession = null;
        }
        pruneInactiveReviews();
    }

    private void pruneInactiveReviews() {
        if (reviewCoordinator != null) reviewCoordinator.pruneInactiveReviews();
        if (reviewPresenter != null) reviewPresenter.pruneInactiveReviews();
    }

    /** Caches conversation-to-room mappings from {@code GET}/{@code POST /api/conversations} replies bound to owner and session. */
    public void recordConversationRooms(TurnScope scope, byte[] responseBody) {
        recordConversationRooms(scope, responseBody, null);
    }

    /** Caches conversation-to-room mappings, pinning {@code priorityConversationId} at the MRU end when present. */
    public void recordConversationRooms(TurnScope scope, byte[] responseBody, String priorityConversationId) {
        if (scope == null || !scope.isValid() || responseBody == null || responseBody.length == 0) return;
        try {
            JSONObject root = new JSONObject(new String(responseBody, StandardCharsets.UTF_8));
            Map<String, String> parsed = parseConversationRooms(root, priorityConversationId);
            if (parsed.isEmpty()) return;
            synchronized (roomLock) {
                syncSessionLocked(scope.session());
                for (Map.Entry<String, String> entry : parsed.entrySet()) {
                    conversationRooms.put(roomKey(scope, entry.getKey()), entry.getValue());
                }
            }
        } catch (JSONException ignored) {
        }
    }

    static Map<String, String> parseConversationRooms(JSONObject root, String priorityConversationId) {
        Map<String, String> parsed = new LinkedHashMap<>();
        if (root == null) return parsed;
        JSONArray list = root.optJSONArray("conversations");
        if (list != null) {
            // GET /api/conversations returns most-recently-updated first; insert oldest-to-newest
            // so bounded LRU caches retain the newest conversations instead of evicting them.
            for (int i = list.length() - 1; i >= 0; i--) {
                collectRoomObject(parsed, list.optJSONObject(i));
            }
        }
        collectRoomObject(parsed, root.optJSONObject("conversation"));
        collectRoomObject(parsed, root);
        if (priorityConversationId != null && !priorityConversationId.isBlank()) {
            String key = priorityConversationId.trim();
            String room = parsed.remove(key);
            if (room != null) {
                parsed.put(key, room);
            }
        }
        return parsed;
    }

    static void collectRoomObject(Map<String, String> out, JSONObject record) {
        if (record == null) return;
        String id = record.optString("id", "").trim();
        String roomId = record.optString("roomId", "").trim();
        if (!id.isEmpty() && !roomId.isEmpty()) {
            out.put(id, roomId);
        }
    }

    private void syncSessionLocked(AlphaAgentService.Session session) {
        if (activeSession == null || !activeSession.equals(session)) {
            conversationRooms.clear();
            activeConversations.clear();
            activeSession = session;
        }
    }

    private static ConversationRoomKey roomKey(TurnScope scope, String conversationId) {
        return new ConversationRoomKey(
            scope.callerOwner().trim(),
            scope.session().ownerScope().trim(),
            scope.session().epoch(),
            conversationId.trim()
        );
    }

    public boolean hasCachedRoom(TurnScope scope, String conversationId) {
        return !cachedRoomId(scope, conversationId).isEmpty();
    }

    String cachedRoomId(TurnScope scope, String conversationId) {
        if (scope == null || !scope.isValid() || conversationId == null || conversationId.isBlank()) return "";
        synchronized (roomLock) {
            if (!scope.session().equals(activeSession)) return "";
            String room = conversationRooms.get(roomKey(scope, conversationId));
            return room == null ? "" : room;
        }
    }

    // spec/app/assistant/index.md, "Every message asked is posted exactly once, under a new ticket, whoever gave the text, with the screen showing and never a sensitive one"
    public ChatTurn beginChatTurn(TurnScope scope, String method, String path, String callId) {
        if (scope == null || !scope.isValid() || callId == null || callId.isBlank()
            || !AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) return ChatTurn.NONE;
        String id = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
        if (id == null || id.isBlank()) return ChatTurn.NONE;
        ChatTurn turn;
        boolean replaced;
        synchronized (roomLock) {
            if (retiredCalls.containsKey(new RetiredCall(scope.callerOwner(), callId))) return ChatTurn.NONE;
            syncSessionLocked(scope.session());
            var previous = activeConversations.get(scope);
            replaced = previous != null;
            Object page = previous != null && id.equals(previous.id()) ? previous.page() : new Object();
            var visit = new ConversationVisit(id, callId, page);
            activeConversations.put(scope, visit);
            turn = new ChatTurn(
                () -> {
                    synchronized (roomLock) {
                        return activeConversations.get(scope) == visit;
                    }
                },
                () -> {
                    synchronized (roomLock) {
                        var active = activeConversations.get(scope);
                        return active != null && active.page() == page;
                    }
                });
        }
        if (replaced) pruneInactiveReviews();
        return turn;
    }

    public void retireChatTurn(String owner, String callId, boolean leavePage) {
        if (owner == null || callId == null || callId.isBlank() || callId.length() > 128) return;
        boolean retired = false;
        synchronized (roomLock) {
            retiredCalls.put(new RetiredCall(owner, callId), true);
            for (var iterator = activeConversations.entrySet().iterator(); iterator.hasNext();) {
                var entry = iterator.next();
                var visit = entry.getValue();
                if (!owner.equals(entry.getKey().callerOwner()) || !callId.equals(visit.callId())) continue;
                retired = true;
                if (leavePage) iterator.remove();
                else entry.setValue(new ConversationVisit(visit.id(), callId, visit.page()));
            }
        }
        if (retired) pruneInactiveReviews();
    }

    /** Returns a reviewer delegating gated {@code BROWSER_OPEN} cards to the shared owner review presenter. */
    public AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer() {
        return browserReviewer(() -> true);
    }

    private AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer(BooleanSupplier stillCurrent) {
        var presenter = scopedReviewPresenter(stillCurrent);
        if (presenter == null) return null;
        return (title, detail, approveLabel, cancelLabel, choose) ->
            presenter.showReview(null, "browser", title, detail, approveLabel, cancelLabel, choose);
    }

    /** Returns whether a conversation turn can host a live phone-only Drive review card. */
    public boolean canOfferDriveReview(
        TurnScope scope,
        AgentChannel channel,
        String method,
        String path,
        byte[] body
    ) {
        if (reviewCoordinator == null || channel == null || reviewPresenter == null || body == null || body.length == 0) {
            return false;
        }
        if (!AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) return false;
        String convId = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
        if (convId == null || convId.isBlank() || cachedRoomId(scope, convId).isEmpty()) return false;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject metadata = payload.optJSONObject("metadata");
            return !isMetadataSensitive(metadata) && !sensitiveCheck.test(metadata);
        } catch (JSONException ignored) {
            return false;
        }
    }

    /** Enriches a conversation turn with device-action enrollment headers, pre-turn pending reviews, and streaming Drive review. */
    public PreparedTurn prepareTurn(
        TurnScope scope,
        AgentChannel channel,
        String method,
        String path,
        byte[] body,
        Map<String, Object> headers,
        String viewClientId,
        boolean streamed,
        BooleanSupplier current
    ) {
        return prepareTurn(scope, channel, method, path, body, headers, viewClientId, streamed, current,
            beginChatTurn(scope, method, path, UUID.randomUUID().toString()));
    }

    public PreparedTurn prepareTurn(
        TurnScope scope, AgentChannel channel, String method, String path, byte[] body,
        Map<String, Object> headers, String viewClientId, boolean streamed, BooleanSupplier current, ChatTurn visit
    ) {
        if (body == null || body.length == 0 || !AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) {
            return PreparedTurn.passthrough(body, headers, browserReviewer());
        }
        String convId = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
        if (convId == null || convId.isBlank()) return PreparedTurn.passthrough(body, headers, null);
        BooleanSupplier live = () -> visit.current().getAsBoolean() && (current == null || current.getAsBoolean());
        var calendarSource = captureCalendarRead(scope, live);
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
        boolean sensitive = false;
        AlphaHeadlessDeviceActionClient.CalendarRequest calendarRequest = null;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject metadata = payload.optJSONObject("metadata");
            sensitive = isMetadataSensitive(metadata) || sensitiveCheck.test(metadata);
            boolean modified = metadata != null && metadata.remove("pendingReviews") != null;
            if (metadata != null && metadata.remove("driveReviewTurn") != null) modified = true;
            if (metadata != null && metadata.remove("calendarAvailabilityUnverified") != null) modified = true;
            if (reviewCoordinator != null && !sensitive && live.getAsBoolean()) {
                preTurnReviews = reviewCoordinator.captureSnapshot(false);
                if (preTurnReviews != null && !preTurnReviews.isEmpty()) {
                    AlphaHeadlessReviewCoordinator.attachPendingReviewsMetadata(payload, preTurnReviews);
                    metadata = payload.optJSONObject("metadata");
                    modified = true;
                }
                if (streamed && channel != null && reviewPresenter != null) {
                    String roomId = cachedRoomId(scope, convId);
                    if (!roomId.isEmpty()) {
                        driveReview = reviewCoordinator.driveReview(
                            channel,
                            turnScope,
                            roomId,
                            live,
                            scopedReviewPresenter(live)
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
            if (hasDeviceHeaders && !sensitive && live.getAsBoolean()) {
                String id = !payload.has("clientMessageId") ? UUID.randomUUID().toString()
                    : payload.opt("clientMessageId") instanceof String clientId ? clientId : null;
                var offered = deviceActionClient.calendarRequest(id, convId, scope.session().epoch(), finalHeaders);
                if (offered != null && scope.calendarPackage() != null && payload.has("clientMessageId")) {
                    boolean directAllowed = directCalendarInput(scope, payload);
                    BooleanSupplier sheetSource = directAllowed && AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE.equals(scope.calendarPackage())
                        ? calendarSheetCapture.get() : null;
                    offered = offered.addressedTo(scope.session(), scope.calendarPackage(), directAllowed, sheetSource);
                }
                if (offered != null && !payload.has("clientMessageId")) {
                    payload.put("clientMessageId", id);
                    modified = true;
                }
                calendarRequest = offered;
                if (offered != null) {
                    boolean availabilityVerified = false;
                    if (calendarSource != null) {
                        try {
                            availabilityVerified = calendarSource.current().getAsBoolean()
                                && calendarSource.availability().getAsBoolean();
                        } catch (RuntimeException unavailable) {
                            availabilityVerified = false;
                        }
                    }
                    if (!availabilityVerified) {
                        if (metadata == null) {
                            metadata = new JSONObject();
                            payload.put("metadata", metadata);
                        }
                        metadata.put("calendarAvailabilityUnverified", true);
                        modified = true;
                    }
                }
            }
            if (modified) {
                outgoingBody = payload.toString().getBytes(StandardCharsets.UTF_8);
            }
        } catch (JSONException ignored) {
        }

        BooleanSupplier capturedDirectSource = !sensitive && live.getAsBoolean()
            ? safeDirectSource(directSourceCapture.get())
            : () -> false;

        return new PreparedTurn(
            this,
            visit,
            convId,
            outgoingBody,
            finalHeaders,
            turnPrompt,
            turnScope,
            streamed,
            sensitive,
            hasDeviceHeaders,
            calendarRequest,
            sensitive ? null : calendarSource,
            capturedDirectSource,
            preTurnReviews,
            driveReview,
            browserReviewer(live)
        );
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    AlphaHeadlessDeviceActionClient.CalendarReadSource captureCalendarRead(TurnScope scope, BooleanSupplier live) {
        if (scope == null || scope.calendarPackage() == null || !live.getAsBoolean() || sensitiveCheck.test(null)) return null;
        var captured = calendarReadCapture.apply(scope.calendarPackage());
        if (captured == null) return null;
        return new AlphaHeadlessDeviceActionClient.CalendarReadSource(
            () -> live.getAsBoolean() && !sensitiveCheck.test(null) && captured.current().getAsBoolean(),
            captured.availability());
    }

    static boolean directCalendarInput(TurnScope scope, JSONObject payload) {
        JSONObject metadata = payload.optJSONObject("metadata");
        if (!scope.calendarOwner() || payload.has("images") || metadata == null || metadata.has("askBeforeActing")
            || metadata.has("quote") || metadata.has("attachments") || metadata.has("pendingReviews") || metadata.has("reviewedEmail")) return false;
        return (AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE.equals(scope.calendarPackage()) && "os-overlay".equals(metadata.opt("source")))
            || (AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE.equals(scope.calendarPackage()) && "native-assistant".equals(metadata.opt("source")));
    }

    private static BooleanSupplier safeDirectSource(BooleanSupplier source) {
        return source != null ? source : () -> false;
    }

    static JSONObject decodeSseLine(ByteArrayOutputStream buffer, boolean overflow) {
        if (overflow || buffer.size() == 0) {
            buffer.reset();
            return null;
        }
        String line = new String(buffer.toByteArray(), StandardCharsets.UTF_8).trim();
        buffer.reset();
        if (line.isEmpty()) return null;
        String jsonText = line.startsWith("data:") ? line.substring(5).trim() : line;
        if (!jsonText.startsWith("{")) return null;
        try {
            JSONObject event = new JSONObject(jsonText);
            return event.optBoolean("provisional", false) ? null : event;
        } catch (JSONException ignored) {
            return null;
        }
    }

    static boolean isMetadataSensitive(JSONObject metadata) {
        if (metadata == null) return false;
        JSONObject observation = metadata.optJSONObject("observation");
        return observation != null && observation.optBoolean("sensitive", false);
    }

    private record ScopedChoice(BooleanSupplier current, Consumer<Boolean> choose, long offerTurn) implements Consumer<Boolean> {
        @Override public void accept(Boolean answer) {
            choose.accept(answer != null && !current.getAsBoolean() ? null : answer);
        }
    }

    static boolean reviewCurrent(Consumer<Boolean> choose) {
        return !(choose instanceof ScopedChoice scoped) || scoped.current().getAsBoolean();
    }

    static long reviewOfferTurn(Consumer<Boolean> choose) {
        return choose instanceof ScopedChoice scoped ? scoped.offerTurn() : 0L;
    }

    private AlphaHeadlessReviewCoordinator.ReviewPresenter scopedReviewPresenter(BooleanSupplier stillCurrent) {
        return scopedReviewPresenter(reviewPresenter, stillCurrent, 0L);
    }

    static AlphaHeadlessReviewCoordinator.ReviewPresenter scopedReviewPresenter(
        AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter,
        BooleanSupplier stillCurrent,
        long offerTurn
    ) {
        return scopedReviewPresenter(reviewPresenter, stillCurrent, offerTurn, stillCurrent);
    }

    static AlphaHeadlessReviewCoordinator.ReviewPresenter scopedReviewPresenter(
        AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter, BooleanSupplier stillCurrent,
        long offerTurn, BooleanSupplier currentTurn
    ) {
        if (reviewPresenter == null) return null;
        BooleanSupplier sameOwner = reviewPresenter.ownerVisit();
        return new AlphaHeadlessReviewCoordinator.ReviewPresenter() {
            @Override public boolean isCurrent() {
                return stillCurrent.getAsBoolean();
            }

            @Override public boolean mayOffer() {
                return currentTurn.getAsBoolean();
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
                if (!mayOffer()) {
                    if (choose != null) choose.accept(null);
                    return;
                }
                reviewPresenter.showReview(reviewId, kind, title, detail, approveLabel, cancelLabel,
                    choose == null ? null : new ScopedChoice(stillCurrent, choose, "email".equals(kind) ? offerTurn : 0L));
            }

            @Override public void dismissReview(String reviewId) {
                reviewPresenter.dismissReview(reviewId);
            }

            @Override public void showOutcome(String reviewId, String title, String detail) {
                if (sameOwner.getAsBoolean()) reviewPresenter.showOutcome(reviewId, title, detail);
            }
        };
    }

    private AlphaHeadlessDeviceActionClient.TrackedProposalReviewer trackedProposalReviewer(
        AlphaHeadlessReviewCoordinator.ReviewPresenter presenter
    ) {
        if (presenter == null) {
            return (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                if (choose != null) choose.accept(null);
            };
        }
        if (reviewCoordinator != null) {
            return reviewCoordinator.trackedProposalReviewer(presenter);
        }
        return presenter::showReview;
    }

    /** Per-turn state bound to one Binder conversation request or stream. */
    public static final class PreparedTurn implements AutoCloseable {
        private final AlphaBrokerTurnBridge owner;
        private final ChatTurn visit;
        private final String conversationId;
        private final byte[] body;
        private final Map<String, Object> headers;
        private final String turnPrompt;
        private final String turnScope;
        private final boolean streamed;
        private final boolean sensitiveTurn;
        private final boolean hasDeviceHeaders;
        private final AlphaHeadlessDeviceActionClient.CalendarRequest calendarRequest;
        private final AlphaHeadlessDeviceActionClient.CalendarReadSource calendarSource;
        private final BooleanSupplier capturedDirectSource;
        private final AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews;
        private final AlphaDriveReview driveReview;
        private final AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer;
        private final ByteArrayOutputStream sseLineBuffer = new ByteArrayOutputStream();
        private boolean sseLineOverflow;
        private volatile JSONObject terminalEvent;
        private volatile boolean completed;
        private record BoundRead(String request, String chat, long epoch, BooleanSupplier current, Consumer<String> publish) {}
        private BoundRead read;

        public void bindReadReply(String request, String chat, long epoch, BooleanSupplier current, Consumer<String> publish) {
            if (!completed && read == null) read = new BoundRead(request, chat, epoch, current, publish);
        }

        public boolean hasDriveReview() {
            return driveReview != null;
        }

        public JSONObject terminalEvent() {
            flushSseLine();
            return terminalEvent;
        }

        private PreparedTurn(
            AlphaBrokerTurnBridge owner,
            ChatTurn visit,
            String conversationId,
            byte[] body,
            Map<String, Object> headers,
            String turnPrompt,
            String turnScope,
            boolean streamed,
            boolean sensitiveTurn,
            boolean hasDeviceHeaders,
            AlphaHeadlessDeviceActionClient.CalendarRequest calendarRequest,
            AlphaHeadlessDeviceActionClient.CalendarReadSource calendarSource,
            BooleanSupplier capturedDirectSource,
            AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews,
            AlphaDriveReview driveReview,
            AlphaHeadlessViewOpenHandler.BrowserOpenReviewer browserReviewer
        ) {
            this.owner = owner;
            this.visit = visit;
            this.conversationId = conversationId == null ? "" : conversationId;
            this.body = body;
            this.headers = headers;
            this.turnPrompt = turnPrompt;
            this.turnScope = turnScope;
            this.streamed = streamed;
            this.sensitiveTurn = sensitiveTurn;
            this.hasDeviceHeaders = hasDeviceHeaders;
            this.calendarRequest = calendarRequest;
            this.calendarSource = calendarSource;
            this.capturedDirectSource = capturedDirectSource != null ? capturedDirectSource : () -> false;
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
                ChatTurn.NONE,
                "",
                body,
                headers,
                null,
                "",
                false,
                false,
                false,
                null,
                null,
                () -> false,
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
            if (!streamed || terminalEvent != null || chunk == null || chunk.length == 0) return;
            int start = 0;
            for (int end = 0; end < chunk.length; end++) {
                if (chunk[end] != '\n') continue;
                appendSseBytes(chunk, start, end - start);
                flushSseLine();
                if (terminalEvent != null) return;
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
            JSONObject event = decodeSseLine(sseLineBuffer, sseLineOverflow);
            sseLineOverflow = false;
            if (event == null) return;
            String type = event.optString("type", "");
            if (failedReply(event) || "done".equals(type) || "message".equals(type) || "final".equals(type)
                || (type.isEmpty() && event.has("actionResults"))) {
                terminalEvent = event;
            } else if (driveReview != null) {
                driveReview.onProgress(event);
            }
        }

        private static boolean failedReply(JSONObject event) {
            return "error".equals(event.optString("type")) || !event.optString("failureKind", "").isBlank()
                || event.has("cutOffEffect");
        }

        /** Runs post-turn device-action proposal polling and review coordination for a completed turn. */
        public void onTurnComplete(AgentChannel channel, long status, byte[] unaryReplyBody, BooleanSupplier current) {
            if (owner == null || completed) return;
            completed = true;
            flushSseLine();
            close();
            BooleanSupplier onPage = () -> visit.samePage().getAsBoolean() && (current == null || current.getAsBoolean());
            BooleanSupplier stillCurrent = () -> (current == null || current.getAsBoolean()) && visit.current().getAsBoolean();
            if (channel == null || !stillCurrent.getAsBoolean()) return;
            JSONObject root = terminalEvent;
            if (root == null && unaryReplyBody != null && unaryReplyBody.length > 0) {
                try {
                    root = new JSONObject(new String(unaryReplyBody, StandardCharsets.UTF_8));
                } catch (JSONException ignored) {
                    return;
                }
            }
            if (root == null || root.optBoolean("provisional", false) || failedReply(root)
                || "reply_ready".equals(root.optString("type"))) return;
            JSONArray actionResults = root.optJSONArray("actionResults");
            String turnKey = AlphaHeadlessViewOpenHandler.extractTurnKey(root, turnScope);
            BooleanSupplier filesCurrent = () -> !sensitiveTurn
                && stillCurrent.getAsBoolean()
                && !owner.sensitiveCheck.test(null);
            BooleanSupplier liveDirectSource = () -> filesCurrent.getAsBoolean()
                && capturedDirectSource.getAsBoolean();

            var scopedPresenter = owner.reviewPresenter != null
                ? scopedReviewPresenter(owner.reviewPresenter, onPage, 0L, stillCurrent)
                : null;
            if (owner.reviewCoordinator != null && scopedPresenter != null) {
                AlphaHeadlessReviewCoordinator.EmailDraft emailDraft = actionResults != null
                    ? AlphaHeadlessReviewCoordinator.extractEmailDraft(actionResults, turnKey)
                    : null;
                List<AlphaHeadlessReviewCoordinator.PendingReviewDecision> decisions = actionResults != null
                    ? AlphaHeadlessReviewCoordinator.extractPendingReviewDecisions(actionResults)
                    : List.of();
                Set<String> decidedIds = owner.reviewCoordinator.applyDecisions(
                    preTurnReviews,
                    decisions,
                    scopedPresenter
                );
                if (emailDraft != null) {
                    owner.reviewCoordinator.presentEmailDraftAsync(emailDraft, scopedPresenter);
                }
                owner.reviewCoordinator.pollAndReviewPendingAsync(channel, scopedPresenter, decidedIds);
            }

            if (hasDeviceHeaders && owner.deviceActionClient != null) {
                AlphaFilesReply terminal = AlphaFilesReply.from(root);
                String userMessageId = root.opt("userMessageId") instanceof String u ? u.trim() : "";
                var bound = read;
                var reads = bound == null ? null : new AlphaHeadlessDeviceActionClient.ReadTurn(bound.epoch(),
                    new AlphaHeadlessDeviceActionClient.ReadOrigin(bound.request(), bound.chat(), terminal.messageId()),
                    () -> filesCurrent.getAsBoolean() && bound.current().getAsBoolean() && terminal.actions().size() == 1,
                    bound.publish());
                Consumer<String> dismissReview = id -> {
                    if (owner.reviewCoordinator != null) owner.reviewCoordinator.unregisterTrackedReview(id);
                    if (owner.reviewPresenter != null) owner.reviewPresenter.dismissReview(id);
                };
                AlphaHeadlessDeviceActionClient.FilesTurn filesTurn = new AlphaHeadlessDeviceActionClient.FilesTurn(
                    terminal,
                    sensitiveTurn ? AlphaFilesReply.Mode.NONE : AlphaFilesReply.Mode.TYPED,
                    filesCurrent,
                    liveDirectSource,
                    null,
                    dismissReview,
                    !sensitiveTurn && AlphaHeadlessDeviceActionClient.calendarPromptAllowsDraft(turnPrompt),
                    calendarRequest == null ? null : calendarRequest.confirmedBy(status, root),
                    calendarSource, reads, null, conversationId, userMessageId
                );
                owner.deviceActionClient.pollAndReviewPendingProposalsAsync(
                    channel,
                    owner.trackedProposalReviewer(scopedPresenter),
                    filesTurn
                );
            }
        }

        @Override public void close() {
            if (driveReview != null) {
                driveReview.close();
            }
        }
    }
}
