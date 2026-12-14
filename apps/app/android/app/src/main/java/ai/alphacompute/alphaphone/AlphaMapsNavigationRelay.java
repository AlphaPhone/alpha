package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ViewOrigin;
import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import android.content.Context;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Bounded per-turn Android relay session bridging Resident Agent {@code POST /api/client-devices/maps-navigation}
 * commands to {@link AlphaHeadlessViewOpenHandler#executeMapsNavigationOperation}.
 */
public final class AlphaMapsNavigationRelay {
    private static final String TAG = "AlphaMapsNavRelay";

    public static final String ROUTE_MAPS_NAVIGATION = "/api/client-devices/maps-navigation";
    public static final int MAX_BODY_BYTES = 8192;
    static final String DEVICE_ID_HEADER = "x-eliza-device-id";
    static final long DEFAULT_OPEN_TIMEOUT_MS = 1_500L;
    static final long DEFAULT_POLL_TIMEOUT_MS = 5_000L;
    static final long DEFAULT_RESULT_TIMEOUT_MS = 5_000L;
    static final long DEFAULT_MAX_SESSION_MS = 180_000L;
    private static final int MAX_FAILURE_MESSAGE_CHARS = 300;
    private static final String DEFAULT_FAILURE_CODE = "MAPS_DEVICE_UNAVAILABLE";
    private static final String DEFAULT_FAILURE_MESSAGE = "Maps could not complete that navigation request.";

    private static final Pattern UUID_PATTERN = Pattern.compile(
        "^[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}$"
    );
    private static final Pattern TURN_PATH_PATTERN = Pattern.compile(
        "^/api/conversations/([a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12})/messages(?:/stream)?$"
    );
    private static final Set<String> VALID_FAILURE_CODES = Set.of(
        "MAPS_DEVICE_UNAVAILABLE",
        "MAPS_INVALID_INPUT",
        "MAPS_NOT_FOUND",
        "MAPS_UNSUPPORTED_REGION",
        "MAPS_AUTH_EXPIRED",
        "MAPS_NOT_ENTITLED",
        "MAPS_PROVIDER_CHANGED",
        "MAPS_PROVIDER_REJECTED",
        "MAPS_RATE_LIMITED",
        "MAPS_BUDGET_EXHAUSTED",
        "MAPS_PROVIDER_UNAVAILABLE",
        "MAPS_PROVIDER_NETWORK",
        "MAPS_PROVIDER_TIMEOUT",
        "MAPS_MALFORMED_RESPONSE"
    );

    private static final AgentChannel.Listener NOOP_LISTENER = new AgentChannel.Listener() {
        @Override public void head(String id, long index, int status, Map<String, String> headers) {}
        @Override public void chunk(String id, long index, byte[] data) {}
        @Override public void event(String id, long index, JSONObject event) {}
        @Override public void settled(String id, Outcome outcome, byte[] body) {}
    };

    private static final Session NOOP_SESSION = new Session() {
        @Override public boolean isActive() { return false; }
        @Override public String offerId() { return ""; }
        @Override public void close() {}
    };

    @FunctionalInterface
    public interface OperationExecutor {
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome execute(JSONObject operation);
    }

    @FunctionalInterface
    public interface Clock {
        long nowMs();
    }

    /** Active or inactive per-turn relay handle whose {@link #close()} retires the offer and stops polling. */
    public interface Session extends AutoCloseable {
        boolean isActive();
        String offerId();
        @Override void close();
    }

    private AlphaMapsNavigationRelay() {}

    public static Session noop() {
        return NOOP_SESSION;
    }

    public static boolean isValidUuid(String value) {
        return value != null && UUID_PATTERN.matcher(value.trim()).matches();
    }

    /** Extracts the UUID conversation ID for {@code POST /api/conversations/{uuid}/messages(/stream)}, or null. */
    public static String extractTurnConversationId(String method, String rawPath) {
        if (method == null || !"POST".equalsIgnoreCase(method.trim()) || rawPath == null || rawPath.isBlank()) {
            return null;
        }
        String cleanPath = rawPath.trim();
        int queryIdx = cleanPath.indexOf('?');
        if (queryIdx >= 0) {
            cleanPath = cleanPath.substring(0, queryIdx);
        }
        Matcher matcher = TURN_PATH_PATTERN.matcher(cleanPath);
        return matcher.matches() ? matcher.group(1) : null;
    }

    /** True when a signature-verified native Maps package is installed for this suite policy. */
    public static boolean isNativeMapsAvailable(
        AlphaSuitePolicy policy,
        AlphaHeadlessViewOpenHandler.LaunchExecutor executor
    ) {
        if (policy == null || executor == null) return false;
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "maps");
        for (AlphaSuitePolicy.AppRule candidate : candidates) {
            if (executor.isSignedAlphaInstalled(candidate.applicationId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Opens a bounded Maps navigation relay session for {@code conversationId} when native Maps is installed.
     * Awaits bounded {@code phase="open"} readiness so the agent sees the live offer before the turn starts.
     */
    public static Session open(
        Context context,
        AlphaSuitePolicy policy,
        ViewOrigin origin,
        String conversationId,
        Map<String, ?> turnHeaders
    ) {
        if (context == null || origin == null || origin.channel() != AgentService.channel()
            || !origin.current() || !origin.turnCurrent() || !isValidUuid(conversationId)) return NOOP_SESSION;
        Context appContext = context.getApplicationContext();
        var session = AlphaAgentService.servingSession(appContext);
        if (session == null || session.epoch() != origin.epoch()) return NOOP_SESSION;
        AlphaSuitePolicy effectivePolicy = policy != null ? policy : AlphaSuitePolicyLoader.load(appContext);
        AlphaHeadlessViewOpenHandler.LaunchExecutor executor =
            AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext, origin);
        if (!isNativeMapsAvailable(effectivePolicy, executor)) {
            return NOOP_SESSION;
        }
        return open(
            new Relay(origin, () -> session.equals(AlphaAgentService.servingSession(appContext))),
            conversationId,
            turnHeaders,
            operation -> AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(operation, effectivePolicy, executor),
            DEFAULT_OPEN_TIMEOUT_MS,
            DEFAULT_POLL_TIMEOUT_MS,
            DEFAULT_RESULT_TIMEOUT_MS,
            DEFAULT_MAX_SESSION_MS,
            System::currentTimeMillis
        );
    }

    /** Opens a bounded Maps navigation relay session with explicit operation executor and timeouts. */
    public static Session open(
        AgentChannel channel,
        String conversationId,
        Map<String, ?> turnHeaders,
        OperationExecutor operationExecutor,
        long openTimeoutMs,
        long pollTimeoutMs,
        long resultTimeoutMs,
        long maxSessionMs,
        Clock clock
    ) {
        return open(new Relay(new ViewOrigin(channel), () -> true), conversationId, turnHeaders, operationExecutor,
            openTimeoutMs, pollTimeoutMs, resultTimeoutMs, maxSessionMs, clock);
    }

    record Relay(ViewOrigin origin, BooleanSupplier authorized) {
        boolean current() {
            return origin.current() && authorized.getAsBoolean();
        }

        FailCode post(String owner, String id, byte[] body, Map<String, Object> headers, AgentChannel.Listener listener) {
            if (!current()) return FailCode.NOT_READY;
            var channel = origin.channel();
            synchronized (channel.policy()) {
                if (!origin.current()) return FailCode.NOT_READY;
                return channel.ask(CallerKind.RENDERER, owner, id, "POST", ROUTE_MAPS_NAVIGATION, false, body, headers, listener);
            }
        }

        void abort(String owner, String id) {
            try {
                origin.channel().abort(owner, id);
            } catch (RuntimeException ignored) {
            }
        }
    }

    static Session open(
        Relay relay,
        String conversationId,
        Map<String, ?> turnHeaders,
        OperationExecutor operationExecutor,
        long openTimeoutMs,
        long pollTimeoutMs,
        long resultTimeoutMs,
        long maxSessionMs,
        Clock clock
    ) {
        if (operationExecutor == null || !isValidUuid(conversationId) || !relay.origin().turnCurrent()) {
            return NOOP_SESSION;
        }
        Clock effectiveClock = clock != null ? clock : System::currentTimeMillis;
        long safeOpenTimeoutMs = Math.max(50L, openTimeoutMs);
        long safePollTimeoutMs = Math.max(50L, pollTimeoutMs);
        long safeResultTimeoutMs = Math.max(50L, resultTimeoutMs);
        long safeMaxSessionMs = Math.max(100L, maxSessionMs);
        String safeConvId = conversationId.trim();
        String offerId = UUID.randomUUID().toString();
        String relayOwner = "maps-nav-relay-" + offerId;
        Map<String, Object> relayHeaders = extractRelayHeaders(turnHeaders);

        byte[] openBody = buildPhaseBody("open", safeConvId, offerId);
        if (openBody == null) {
            return NOOP_SESSION;
        }
        AtomicBoolean openCancelled = new AtomicBoolean(false);
        PostResult openResult = postRelayBlocking(
            relay,
            relayOwner,
            UUID.randomUUID().toString(),
            openBody,
            relayHeaders,
            safeOpenTimeoutMs,
            openCancelled
        );
        if (openResult.timedOut) {
            sendRetireAsync(relay, relayOwner, safeConvId, offerId, relayHeaders);
            return NOOP_SESSION;
        }
        if (openResult.response == null || openResult.response.status() != 200 || !relay.current()) {
            return NOOP_SESSION;
        }
        ParsedReply parsedOpen = parseReply(openResult.response.body());
        if (parsedOpen == null || parsedOpen.request != null || !relay.origin().turnCurrent()) {
            sendRetireAsync(relay, relayOwner, safeConvId, offerId, relayHeaders);
            return NOOP_SESSION;
        }
        ActiveSession session = new ActiveSession(
            relay,
            relayOwner,
            safeConvId,
            offerId,
            relayHeaders,
            operationExecutor,
            safePollTimeoutMs,
            safeResultTimeoutMs,
            effectiveClock.nowMs() + safeMaxSessionMs,
            effectiveClock
        );
        session.start();
        return session;
    }

    private static final class ActiveSession implements Session {
        private final Relay relay;
        private final String relayOwner;
        private final String conversationId;
        private final String offerId;
        private final Map<String, Object> relayHeaders;
        private final OperationExecutor operationExecutor;
        private final long pollTimeoutMs;
        private final long resultTimeoutMs;
        private final long deadlineMs;
        private final Clock clock;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicReference<String> activeCallId = new AtomicReference<>();
        private final Set<String> deliveredIds = new HashSet<>();
        private final byte[] pollBody;
        private volatile Thread pollThread;

        ActiveSession(
            Relay relay,
            String relayOwner,
            String conversationId,
            String offerId,
            Map<String, Object> relayHeaders,
            OperationExecutor operationExecutor,
            long pollTimeoutMs,
            long resultTimeoutMs,
            long deadlineMs,
            Clock clock
        ) {
            this.relay = relay;
            this.relayOwner = relayOwner;
            this.conversationId = conversationId;
            this.offerId = offerId;
            this.relayHeaders = relayHeaders;
            this.operationExecutor = operationExecutor;
            this.pollTimeoutMs = pollTimeoutMs;
            this.resultTimeoutMs = resultTimeoutMs;
            this.deadlineMs = deadlineMs;
            this.clock = clock;
            this.pollBody = buildPhaseBody("poll", conversationId, offerId);
        }

        void start() {
            if (pollBody == null) {
                close();
                return;
            }
            Thread worker = new Thread(this::runPollLoop, "AlphaMapsNavRelay-" + offerId.substring(0, 8));
            worker.setDaemon(true);
            this.pollThread = worker;
            worker.start();
        }

        @Override public boolean isActive() {
            return !closed.get() && relay.current() && relay.origin().turnCurrent();
        }

        @Override public String offerId() {
            return offerId;
        }

        @Override public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            String inflight = activeCallId.getAndSet(null);
            if (inflight != null) {
                relay.abort(relayOwner, inflight);
            }
            Thread worker = pollThread;
            if (worker != null && worker != Thread.currentThread()) {
                worker.interrupt();
            }
            sendRetireAsync(relay, relayOwner, conversationId, offerId, relayHeaders);
        }

        boolean awaitStopped(long timeoutMs) {
            Thread worker = pollThread;
            if (worker == null) return true;
            try {
                worker.join(Math.max(1L, timeoutMs));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return !worker.isAlive();
        }

        private void runPollLoop() {
            try {
                while (isActive() && clock.nowMs() < deadlineMs) {
                    String pollReqId = UUID.randomUUID().toString();
                    activeCallId.set(pollReqId);
                    if (closed.get()) {
                        activeCallId.compareAndSet(pollReqId, null);
                        break;
                    }
                    PostResult pollResult = postRelayBlocking(
                        relay,
                        relayOwner,
                        pollReqId,
                        pollBody,
                        relayHeaders,
                        pollTimeoutMs,
                        closed
                    );
                    activeCallId.compareAndSet(pollReqId, null);
                    if (closed.get() || pollResult.response == null || pollResult.response.status() != 200) {
                        break;
                    }
                    ParsedReply parsed = parseReply(pollResult.response.body());
                    if (parsed == null) {
                        break;
                    }
                    if (parsed.request == null) {
                        continue;
                    }
                    handleRelayedRequest(parsed.request);
                }
            } catch (RuntimeException unexpected) {
                Log.w(TAG, "Maps navigation relay loop ended: " + unexpected.getMessage());
            } finally {
                activeCallId.set(null);
                if (!closed.get()) {
                    close();
                }
            }
        }

        private void handleRelayedRequest(RelayedRequest request) {
            if (!deliveredIds.add(request.id)) {
                return;
            }
            if (Double.isNaN(request.expiresAt) || request.expiresAt <= (double) clock.nowMs()) {
                return;
            }
            if (!isActive()) return;
            AlphaHeadlessViewOpenHandler.MapsNavigationOutcome outcome;
            try {
                outcome = operationExecutor.execute(request.operation);
            } catch (RuntimeException failed) {
                outcome = AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.fail(
                    DEFAULT_FAILURE_CODE,
                    DEFAULT_FAILURE_MESSAGE
                );
            }
            if (closed.get()) {
                return;
            }
            byte[] resultBody = buildResultBody(conversationId, offerId, request.id, outcome);
            if (resultBody == null) {
                return;
            }
            String resultReqId = UUID.randomUUID().toString();
            activeCallId.set(resultReqId);
            if (closed.get()) {
                activeCallId.compareAndSet(resultReqId, null);
                return;
            }
            PostResult posted = postRelayBlocking(
                relay,
                relayOwner,
                resultReqId,
                resultBody,
                relayHeaders,
                resultTimeoutMs,
                closed
            );
            activeCallId.compareAndSet(resultReqId, null);
            if (posted.response == null && !closed.get()) {
                close();
            }
        }
    }

    static boolean awaitStoppedForTest(Session session, long timeoutMs) {
        return !(session instanceof ActiveSession active) || active.awaitStopped(timeoutMs);
    }

    private record PostResult(AgentChannel.Response response, boolean timedOut) {}

    private record RelayedRequest(String id, double expiresAt, JSONObject operation) {}

    private record ParsedReply(RelayedRequest request) {}

    private static PostResult postRelayBlocking(
        Relay relay,
        String relayOwner,
        String reqId,
        byte[] body,
        Map<String, Object> headers,
        long timeoutMs,
        AtomicBoolean cancelled
    ) {
        if (cancelled.get()) {
            return new PostResult(null, false);
        }
        CompletableFuture<AgentChannel.Response> future = new CompletableFuture<>();
        FailCode refused = relay.post(
            relayOwner, reqId, body, headers,
            new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> responseHeaders) {}
                @Override public void chunk(String id, long index, byte[] data) {}
                @Override public void event(String id, long index, JSONObject event) {}

                @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                    if (outcome != null && outcome.kind() == OutcomeKind.RESPONSE) {
                        future.complete(new AgentChannel.Response(
                            (int) outcome.status(),
                            replyBody == null ? new byte[0] : replyBody
                        ));
                    } else {
                        future.complete(null);
                    }
                }
            }
        );
        if (refused != null) {
            return new PostResult(null, false);
        }
        if (cancelled.get()) {
            relay.abort(relayOwner, reqId);
            return new PostResult(null, false);
        }
        try {
            return new PostResult(future.get(timeoutMs, TimeUnit.MILLISECONDS), false);
        } catch (TimeoutException expired) {
            relay.abort(relayOwner, reqId);
            return new PostResult(null, true);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            relay.abort(relayOwner, reqId);
            return new PostResult(null, false);
        } catch (Exception failed) {
            relay.abort(relayOwner, reqId);
            return new PostResult(null, false);
        }
    }

    private static void sendRetireAsync(
        Relay relay,
        String relayOwner,
        String conversationId,
        String offerId,
        Map<String, Object> relayHeaders
    ) {
        byte[] retireBody = buildPhaseBody("retire", conversationId, offerId);
        if (retireBody == null) return;
        try {
            relay.post(relayOwner, UUID.randomUUID().toString(), retireBody, relayHeaders, NOOP_LISTENER);
        } catch (RuntimeException ignored) {
        }
    }

    private static Map<String, Object> extractRelayHeaders(Map<String, ?> turnHeaders) {
        if (turnHeaders == null || turnHeaders.isEmpty()) {
            return Map.of();
        }
        for (Map.Entry<String, ?> entry : turnHeaders.entrySet()) {
            String key = entry.getKey();
            if (key == null || !DEVICE_ID_HEADER.equalsIgnoreCase(key.trim())) {
                continue;
            }
            Object rawValue = entry.getValue();
            if (rawValue instanceof String value) {
                String trimmed = value.trim();
                if (!trimmed.isEmpty()) {
                    return Map.of(DEVICE_ID_HEADER, trimmed);
                }
            }
        }
        return Map.of();
    }

    private static byte[] buildPhaseBody(String phase, String conversationId, String offerId) {
        try {
            JSONObject obj = new JSONObject()
                .put("phase", phase)
                .put("conversationId", conversationId)
                .put("offerId", offerId);
            return obj.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException impossible) {
            return null;
        }
    }

    static byte[] buildResultBody(
        String conversationId,
        String offerId,
        String commandId,
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome outcome
    ) {
        try {
            JSONObject obj = new JSONObject()
                .put("phase", "result")
                .put("conversationId", conversationId)
                .put("offerId", offerId)
                .put("id", commandId);
            if (outcome != null && outcome.failureCode() == null && outcome.status() != null) {
                obj.put("status", outcome.status());
            } else {
                String code = sanitizeFailureCode(outcome == null ? null : outcome.failureCode());
                String message = sanitizeFailureMessage(outcome == null ? null : outcome.failureMessage());
                JSONObject failed = new JSONObject().put("code", code);
                if (!message.isEmpty()) {
                    failed.put("message", message);
                }
                obj.put("failed", failed);
            }
            byte[] encoded = obj.toString().getBytes(StandardCharsets.UTF_8);
            if (encoded.length <= MAX_BODY_BYTES) {
                return encoded;
            }
            JSONObject fallback = new JSONObject()
                .put("phase", "result")
                .put("conversationId", conversationId)
                .put("offerId", offerId)
                .put("id", commandId)
                .put("failed", new JSONObject().put("code", DEFAULT_FAILURE_CODE).put("message", DEFAULT_FAILURE_MESSAGE));
            return fallback.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException impossible) {
            return null;
        }
    }

    private static String sanitizeFailureCode(String rawCode) {
        if (rawCode != null) {
            String trimmed = rawCode.trim();
            if (VALID_FAILURE_CODES.contains(trimmed)) {
                return trimmed;
            }
        }
        return DEFAULT_FAILURE_CODE;
    }

    private static String sanitizeFailureMessage(String rawMessage) {
        if (rawMessage == null) return DEFAULT_FAILURE_MESSAGE;
        String cleaned = rawMessage.replaceAll("[\\u0000-\\u001f\\u007f]", " ").trim();
        if (cleaned.isEmpty()) return DEFAULT_FAILURE_MESSAGE;
        return cleaned.length() <= MAX_FAILURE_MESSAGE_CHARS
            ? cleaned
            : cleaned.substring(0, MAX_FAILURE_MESSAGE_CHARS).trim();
    }

    private static ParsedReply parseReply(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            JSONObject root = new JSONObject(new String(body, StandardCharsets.UTF_8));
            if (root.optInt("protocol", -1) != 1) return null;
            if (!root.has("request") || root.isNull("request")) {
                return new ParsedReply(null);
            }
            JSONObject req = root.optJSONObject("request");
            if (req == null) return null;
            String id = req.optString("id", "").trim();
            if (!isValidUuid(id)) return null;
            double expiresAt = req.optDouble("expiresAt", Double.NaN);
            if (Double.isNaN(expiresAt) || Double.isInfinite(expiresAt)) return null;
            JSONObject operation = req.optJSONObject("operation");
            if (operation == null) return null;
            return new ParsedReply(new RelayedRequest(id, expiresAt, operation));
        } catch (JSONException malformed) {
            return null;
        }
    }
}
