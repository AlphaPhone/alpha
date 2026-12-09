package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMediaEnrollmentPlugin;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.ContactsContract;
import android.util.Log;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Headless Core client-device enrollment and owner-reviewed proposal executor for Ask Alpha.
 *
 * <p>Enrolls this device with {@code /api/client-devices/*} using the shared hardware-backed
 * {@link AlphaMediaEnrollmentPlugin} key slot, attaches {@code x-eliza-device-*} headers to
 * Headless Core turns, and polls pending {@code sms_compose} proposals. Every SMS proposal is
 * strictly gated behind an explicit owner-review card ({@code Open draft} vs {@code Cancel});
 * Headless Core never auto-approves or silently sends SMS messages.
 */
public final class AlphaHeadlessDeviceActionClient {
    private static final String TAG = "AlphaHeadlessDevAct";
    static final String DEVICE_ORIGIN = "https://device.alpha.invalid";
    static final String DEVICE_LABEL = "Alpha Phone";
    static final String HEADER_DEVICE_ID = "x-eliza-device-id";
    static final String HEADER_DEVICE_KEY = "x-eliza-device-key";
    static final String HEADER_DEVICE_CAPABILITIES = "x-eliza-device-capabilities";
    static final String CAP_SMS_COMPOSE_V1 = "sms.compose.v1";
    static final String CAP_SMS_COMPOSE_V2 = "sms.compose.v2";
    static final String CAP_SCREEN_CONTROL_V1 = "screen.control.v1";
    static final String ROUTE_CAPABILITIES = "/api/client-devices/capabilities";
    static final String ROUTE_CONTEXT = "/api/client-devices/context";
    static final String ROUTE_REGISTER = "/api/client-devices/register";
    static final String ROUTE_PROPOSALS = "/api/client-devices/proposals";
    static final String NOT_DISPATCHED_CODE = "DEVICE_NOT_DISPATCHED";
    private static final long RPC_TIMEOUT_MS = 10_000L;
    private static final int MAX_TRACKED_PROPOSALS = 128;
    private static final Pattern HEX_64 = Pattern.compile("^[a-f0-9]{64}$");
    private static final Pattern PROPOSAL_ID_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$");

    /** Minimal HTTP-over-UDS RPC seam carrying {@code x-eliza-device-*} headers. */
    @FunctionalInterface
    public interface Rpc {
        CompletableFuture<AgentChannel.Response> request(
            String method,
            String path,
            byte[] body,
            Map<String, Object> headers
        );
    }

    /** Key custody provider returning a 64-hex enrollment key for {@code slot}. */
    @FunctionalInterface
    public interface KeyProvider {
        String keyForSlot(String slot) throws Exception;
    }

    /** Resolved contact phone lookup result for {@code sms_compose} contact targets. */
    public record ResolvedContact(String displayName, String phoneNumber, boolean ambiguous) {}

    /** Read-only contact resolver used to turn a contact query into a reviewable phone number. */
    @FunctionalInterface
    public interface ContactResolver {
        ResolvedContact resolve(String query);
    }

    /** Native Messages compose-draft launcher seam (always {@code userInitiatedSend = false}). */
    public interface ComposeLauncher {
        boolean isMessagesInstalled();
        boolean openComposeDraft(String phoneNumber, String recipientName, String body);
    }

    /** Visible owner-review UI callback surfacing recipient + message body; {@code choose} takes {@code null} when the owner made no choice. */
    @FunctionalInterface
    public interface ProposalReviewer {
        void review(String title, String detail, String approveLabel, String cancelLabel, Consumer<Boolean> choose);
    }

    /** Active enrolled device identity and headers for the current agent serving epoch. */
    public record EnrollmentState(
        long servingEpoch,
        String agentId,
        String identityId,
        String enrollmentId,
        String key,
        List<String> capabilities,
        Map<String, Object> headers
    ) {}

    /** Parsed {@code sms_compose} operation from a pending client-device proposal. */
    public record SmsComposeOperation(
        String targetKind,
        String targetValue,
        String body,
        boolean draft
    ) {
        public boolean isContactTarget() {
            return "contact".equals(targetKind);
        }

        public boolean opensConversation() {
            return draft && (body == null || body.isBlank());
        }
    }

    /** Pending client-device {@code sms_compose} proposal eligible for owner review. */
    public record PendingSmsProposal(
        String id,
        String digest,
        String enrollmentId,
        String expiresAt,
        SmsComposeOperation operation
    ) {}

    /** Synchronous settlement outcome for deterministic testing and observability. */
    public enum ExecutionOutcome {
        APPLIED,
        REJECTED_BY_OWNER,
        NOT_FOUND,
        AMBIGUOUS,
        UNAVAILABLE,
        ABORTED,
        UNREVIEWED
    }

    private final KeyProvider keyProvider;
    private final ContactResolver contactResolver;
    private final ComposeLauncher composeLauncher;
    private final ExecutorService executor;
    private final String channelOwner = "headless-device-" + UUID.randomUUID();
    private final Object enrollmentLock = new Object();
    private volatile EnrollmentState cachedEnrollment;
    private final Set<String> handledProposalIds = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_TRACKED_PROPOSALS;
            }
        })
    );

    public AlphaHeadlessDeviceActionClient(Context context) {
        Context appContext = context.getApplicationContext();
        this.keyProvider = slot -> AlphaMediaEnrollmentPlugin.keyForSlot(appContext, slot);
        this.contactResolver = query -> resolveAndroidContact(appContext, query);
        this.composeLauncher = createAndroidComposeLauncher(appContext);
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "AlphaHeadlessDeviceAction");
            thread.setDaemon(true);
            return thread;
        });
    }

    AlphaHeadlessDeviceActionClient(
        KeyProvider keyProvider,
        ContactResolver contactResolver,
        ComposeLauncher composeLauncher,
        ExecutorService executor
    ) {
        this.keyProvider = keyProvider;
        this.contactResolver = contactResolver;
        this.composeLauncher = composeLauncher;
        this.executor = executor;
    }

    /** Computes the exact slot identifier shared with {@code media-review.vibe} ({@code device:<sha256>}). */
    public static String slotForDevice(String agentId) {
        String json = formatJsStringArray(DEVICE_ORIGIN, agentId, agentId);
        return "device:" + sha256Hex(json);
    }

    /** Formats a JSON string array matching JS {@code JSON.stringify} without escaping forward slashes. */
    static String formatJsStringArray(String... values) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            appendJsJsonString(sb, values[i] == null ? "" : values[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private static void appendJsJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Returns enrolled {@code x-eliza-device-*} headers for a live Headless Core turn, or an empty map if unavailable. */
    public Map<String, Object> prepareTurnHeaders(AgentChannel channel) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || channel == null) {
            return Map.of();
        }
        long epoch = channel.policy() == null ? 0L : channel.policy().servingEpoch();
        EnrollmentState state = ensureEnrolled(rpcForChannel(channel), epoch);
        return state == null ? Map.of() : state.headers();
    }

    /** Ensures the phone is enrolled for {@code sms.compose.v1}/{@code sms.compose.v2} over {@code rpc}. */
    public EnrollmentState ensureEnrolled(Rpc rpc, long servingEpoch) {
        if (rpc == null || !composeLauncher.isMessagesInstalled()) {
            return null;
        }
        EnrollmentState current = cachedEnrollment;
        if (current != null && current.servingEpoch() == servingEpoch) {
            return current;
        }
        synchronized (enrollmentLock) {
            current = cachedEnrollment;
            if (current != null && current.servingEpoch() == servingEpoch) {
                return current;
            }
            try {
                AgentChannel.Response capResp = rpc.request("GET", ROUTE_CAPABILITIES, null, Map.of())
                    .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (capResp == null || capResp.status() != 200 || capResp.body() == null) {
                    return null;
                }
                JSONObject capJson = new JSONObject(new String(capResp.body(), StandardCharsets.UTF_8));
                String agentId = capJson.optString("agentId", "").trim();
                String identityId = capJson.optString("identityId", "").trim();
                JSONObject deviceActions = capJson.optJSONObject("deviceActions");
                JSONArray offeredArray = deviceActions == null ? null : deviceActions.optJSONArray("capabilities");
                if (agentId.isEmpty() || offeredArray == null) {
                    return null;
                }
                Set<String> offered = new LinkedHashSet<>();
                for (int i = 0; i < offeredArray.length(); i++) {
                    String cap = offeredArray.optString(i, "").trim();
                    if (!cap.isEmpty()) offered.add(cap);
                }
                List<String> negotiated = new ArrayList<>();
                if (offered.contains(CAP_SMS_COMPOSE_V1)) negotiated.add(CAP_SMS_COMPOSE_V1);
                if (offered.contains(CAP_SMS_COMPOSE_V2)) negotiated.add(CAP_SMS_COMPOSE_V2);
                if (negotiated.isEmpty()) {
                    return null;
                }
                String slot = slotForDevice(agentId);
                String key = keyProvider.keyForSlot(slot);
                if (key == null || !HEX_64.matcher(key).matches()) {
                    return null;
                }
                Map<String, Object> headers = new LinkedHashMap<>();
                headers.put(HEADER_DEVICE_ID, agentId);
                headers.put(HEADER_DEVICE_KEY, key);
                headers.put(HEADER_DEVICE_CAPABILITIES, String.join(",", negotiated));
                Map<String, Object> immutableHeaders = Collections.unmodifiableMap(headers);

                String enrollmentId = readContextEnrollmentId(rpc, immutableHeaders, agentId);
                if (enrollmentId == null) {
                    JSONArray regCaps = new JSONArray();
                    for (String cap : negotiated) {
                        regCaps.put(cap);
                    }
                    if (offered.contains(CAP_SCREEN_CONTROL_V1)) {
                        regCaps.put(CAP_SCREEN_CONTROL_V1);
                    }
                    JSONObject regBody = new JSONObject()
                        .put("label", DEVICE_LABEL)
                        .put("capabilities", regCaps);
                    AgentChannel.Response regResp = rpc.request(
                        "POST",
                        ROUTE_REGISTER,
                        regBody.toString().getBytes(StandardCharsets.UTF_8),
                        immutableHeaders
                    ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (regResp == null || regResp.status() != 200 || regResp.body() == null) {
                        return null;
                    }
                    JSONObject regJson = new JSONObject(new String(regResp.body(), StandardCharsets.UTF_8));
                    if (!agentId.equals(regJson.optString("installationId", "").trim())) {
                        return null;
                    }
                    enrollmentId = regJson.optString("enrollmentId", "").trim();
                    if (enrollmentId.isEmpty()) {
                        enrollmentId = readContextEnrollmentId(rpc, immutableHeaders, agentId);
                    }
                }
                if (enrollmentId == null || enrollmentId.isEmpty()) {
                    return null;
                }
                EnrollmentState enrolled = new EnrollmentState(
                    servingEpoch,
                    agentId,
                    identityId,
                    enrollmentId,
                    key,
                    List.copyOf(negotiated),
                    immutableHeaders
                );
                cachedEnrollment = enrolled;
                return enrolled;
            } catch (Exception unavailable) {
                warnQuietly("Client-device enrollment unavailable: " + unavailable.getMessage());
                return null;
            }
        }
    }

    private static String readContextEnrollmentId(Rpc rpc, Map<String, Object> headers, String expectedAgentId) {
        try {
            AgentChannel.Response ctxResp = rpc.request("GET", ROUTE_CONTEXT, null, headers)
                .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (ctxResp == null || ctxResp.status() != 200 || ctxResp.body() == null) {
                return null;
            }
            JSONObject ctxJson = new JSONObject(new String(ctxResp.body(), StandardCharsets.UTF_8));
            String agentId = ctxJson.optString("agentId", "").trim();
            String installationId = ctxJson.optString("installationId", "").trim();
            if (!expectedAgentId.equals(agentId) || !expectedAgentId.equals(installationId)) {
                return null;
            }
            String enrollmentId = ctxJson.optString("enrollmentId", "").trim();
            return enrollmentId.isEmpty() ? null : enrollmentId;
        } catch (Exception unavailable) {
            return null;
        }
    }

    /** Polls {@code GET /api/client-devices/proposals} asynchronously and presents any pending SMS proposal for owner review. */
    public void pollAndReviewPendingProposalsAsync(AgentChannel channel, ProposalReviewer reviewer) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || channel == null || reviewer == null) {
            return;
        }
        long epoch = channel.policy() == null ? 0L : channel.policy().servingEpoch();
        Rpc rpc = rpcForChannel(channel);
        try {
            executor.execute(() -> pollAndReviewPendingProposals(rpc, epoch, reviewer));
        } catch (RejectedExecutionException ignored) {
        }
    }

    /** Polls pending {@code sms_compose} proposals and gates execution strictly behind {@code reviewer}. */
    public List<CompletableFuture<ExecutionOutcome>> pollAndReviewPendingProposals(
        Rpc rpc,
        long servingEpoch,
        ProposalReviewer reviewer
    ) {
        if (rpc == null || reviewer == null) {
            return List.of();
        }
        EnrollmentState state = ensureEnrolled(rpc, servingEpoch);
        if (state == null) {
            return List.of();
        }
        List<PendingSmsProposal> proposals = fetchPendingSmsProposals(rpc, state);
        if (proposals.isEmpty()) {
            return List.of();
        }
        List<CompletableFuture<ExecutionOutcome>> outcomes = new ArrayList<>();
        for (PendingSmsProposal proposal : proposals) {
            if (!handledProposalIds.add(proposal.id())) {
                continue;
            }
            outcomes.add(reviewAndExecuteProposal(rpc, state, proposal, reviewer));
        }
        return outcomes;
    }

    /** Fetches pending {@code sms_compose} proposals matching the active enrollment. */
    public List<PendingSmsProposal> fetchPendingSmsProposals(Rpc rpc, EnrollmentState state) {
        if (rpc == null || state == null) {
            return List.of();
        }
        try {
            AgentChannel.Response resp = rpc.request("GET", ROUTE_PROPOSALS, null, state.headers())
                .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (resp == null) {
                return List.of();
            }
            if (resp.status() == 401) {
                invalidateEnrollment(state);
                return List.of();
            }
            if (resp.status() != 200 || resp.body() == null) {
                return List.of();
            }
            JSONObject root = new JSONObject(new String(resp.body(), StandardCharsets.UTF_8));
            return parsePendingSmsProposals(root.optJSONArray("proposals"), state.enrollmentId(), Instant.now());
        } catch (Exception failed) {
            warnQuietly("Polling client-device proposals failed: " + failed.getMessage());
            return List.of();
        }
    }

    /** Parses pending, unexpired {@code sms_compose} proposals from a {@code GET /proposals} array. */
    public static List<PendingSmsProposal> parsePendingSmsProposals(
        JSONArray proposals,
        String expectedEnrollmentId,
        Instant now
    ) {
        if (proposals == null || proposals.length() == 0) {
            return List.of();
        }
        List<PendingSmsProposal> found = new ArrayList<>();
        for (int i = 0; i < proposals.length(); i++) {
            JSONObject entry = proposals.optJSONObject(i);
            if (entry == null) continue;
            if (!"pending".equals(entry.optString("state", ""))) continue;
            String id = entry.optString("id", "").trim();
            String digest = entry.optString("digest", "").trim();
            if (!PROPOSAL_ID_PATTERN.matcher(id).matches() || !HEX_64.matcher(digest).matches()) {
                continue;
            }
            String expiresAt = entry.optString("expiresAt", "").trim();
            if (!expiresAt.isEmpty() && now != null && isExpired(expiresAt, now)) {
                continue;
            }
            JSONObject payload = entry.optJSONObject("payload");
            if (payload == null) continue;
            String enrollmentId = payload.optString("enrollmentId", "").trim();
            if (expectedEnrollmentId != null && !expectedEnrollmentId.isEmpty()
                && !enrollmentId.isEmpty() && !expectedEnrollmentId.equals(enrollmentId)) {
                continue;
            }
            SmsComposeOperation op = parseSmsComposeOperation(payload.optJSONObject("operation"));
            if (op == null) continue;
            found.add(new PendingSmsProposal(id, digest, enrollmentId, expiresAt, op));
        }
        return found;
    }

    /** Parses an {@code sms_compose} v1 or v2 operation object. */
    public static SmsComposeOperation parseSmsComposeOperation(JSONObject operation) {
        if (operation == null || !"sms_compose".equals(operation.optString("type", ""))) {
            return null;
        }
        String body = operation.has("body") && !operation.isNull("body")
            ? operation.optString("body", "").trim()
            : null;
        if (body != null && body.isEmpty()) {
            body = null;
        }
        if (operation.has("target")) {
            JSONObject target = operation.optJSONObject("target");
            if (target == null) return null;
            String kind = target.optString("kind", "").trim();
            boolean draft = Boolean.TRUE.equals(operation.opt("draft"));
            if (body == null && !draft) {
                return null;
            }
            if ("number".equals(kind)) {
                String number = target.optString("number", "").trim();
                return number.isEmpty() ? null : new SmsComposeOperation("number", number, body, draft);
            }
            if ("contact".equals(kind)) {
                String query = target.optString("query", "").trim();
                return query.isEmpty() ? null : new SmsComposeOperation("contact", query, body, draft);
            }
            return null;
        }
        String query = operation.optString("query", "").trim();
        if (query.isEmpty() || body == null) {
            return null;
        }
        return new SmsComposeOperation("contact", query, body, false);
    }

    /** Surfaces the mandatory owner-review card for {@code proposal} and settles only after owner decision. */
    public CompletableFuture<ExecutionOutcome> reviewAndExecuteProposal(
        Rpc rpc,
        EnrollmentState state,
        PendingSmsProposal proposal,
        ProposalReviewer reviewer
    ) {
        CompletableFuture<ExecutionOutcome> settled = new CompletableFuture<>();
        if (rpc == null || state == null || proposal == null || reviewer == null) {
            settled.complete(ExecutionOutcome.ABORTED);
            return settled;
        }
        SmsComposeOperation op = proposal.operation();
        ResolvedContact resolved = resolveTarget(op);
        String title = op.opensConversation() ? "Open text conversation?" : "Open text message draft?";
        String detail = buildReviewDetail(op, resolved);
        String approveLabel = op.opensConversation() ? "Open Messages" : "Open draft";
        String cancelLabel = "Cancel";
        reviewer.review(title, detail, approveLabel, cancelLabel, approved -> {
            if (approved == null) {
                handledProposalIds.remove(proposal.id());
                settled.complete(ExecutionOutcome.UNREVIEWED);
                return;
            }
            try {
                executor.execute(() -> {
                    ExecutionOutcome outcome = settleOwnerDecision(
                        rpc,
                        state,
                        proposal,
                        resolved,
                        approved
                    );
                    settled.complete(outcome);
                });
            } catch (RejectedExecutionException closed) {
                settled.complete(ExecutionOutcome.ABORTED);
            }
        });
        return settled;
    }

    private ExecutionOutcome settleOwnerDecision(
        Rpc rpc,
        EnrollmentState state,
        PendingSmsProposal proposal,
        ResolvedContact resolved,
        boolean approved
    ) {
        try {
            if (!approved) {
                postDecision(rpc, state, proposal.id(), proposal.digest(), "reject");
                return ExecutionOutcome.REJECTED_BY_OWNER;
            }
            if (!postDecision(rpc, state, proposal.id(), proposal.digest(), "approve")) {
                return ExecutionOutcome.ABORTED;
            }
            String attemptId = postClaim(rpc, state, proposal.id(), proposal.digest());
            if (attemptId == null || attemptId.isEmpty()) {
                return ExecutionOutcome.ABORTED;
            }
            SmsComposeOperation op = proposal.operation();
            if (resolved == null || resolved.phoneNumber() == null || resolved.phoneNumber().isBlank()) {
                if (resolved != null && resolved.ambiguous()) {
                    if (op.opensConversation() && op.isContactTarget()) {
                        postSmsComposeReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId, "failed", "ambiguous");
                    } else {
                        postNotDispatchedReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId);
                    }
                    return ExecutionOutcome.AMBIGUOUS;
                }
                if (op.isContactTarget()) {
                    postSmsComposeReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId, "failed", "not-found");
                } else {
                    postNotDispatchedReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId);
                }
                return ExecutionOutcome.NOT_FOUND;
            }
            boolean opened = composeLauncher.openComposeDraft(
                resolved.phoneNumber(),
                resolved.displayName(),
                op.body() == null ? "" : op.body()
            );
            if (!opened) {
                postNotDispatchedReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            String resultStatus = op.opensConversation() ? "opened" : "drafted";
            postSmsComposeReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId, "applied", resultStatus);
            return ExecutionOutcome.APPLIED;
        } catch (Exception failed) {
            warnQuietly("Settling client-device proposal failed: " + failed.getMessage());
            return ExecutionOutcome.ABORTED;
        }
    }

    private ResolvedContact resolveTarget(SmsComposeOperation op) {
        if (!op.isContactTarget()) {
            String number = op.targetValue();
            return new ResolvedContact(number, number, false);
        }
        return contactResolver == null ? null : contactResolver.resolve(op.targetValue());
    }

    static String buildReviewDetail(SmsComposeOperation op, ResolvedContact resolved) {
        StringBuilder sb = new StringBuilder();
        sb.append("To: ");
        if (resolved != null && !resolved.ambiguous()
            && resolved.phoneNumber() != null && !resolved.phoneNumber().isBlank()) {
            String name = resolved.displayName() == null ? "" : resolved.displayName().trim();
            String phone = resolved.phoneNumber().trim();
            if (!name.isEmpty() && !name.equals(phone)) {
                sb.append(name).append(" (").append(phone).append(')');
            } else {
                sb.append(phone);
            }
        } else {
            sb.append(op.targetValue());
            if (resolved != null && resolved.ambiguous()) {
                sb.append(" (multiple matching contacts)");
            } else if (op.isContactTarget()) {
                sb.append(" (no phone number found)");
            }
        }
        if (op.body() != null && !op.body().isBlank()) {
            sb.append("\n\n").append(op.body());
        }
        return sb.toString();
    }

    private static boolean postDecision(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String decision
    ) throws Exception {
        JSONObject body = new JSONObject()
            .put("digest", digest)
            .put("decision", decision);
        AgentChannel.Response resp = rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/decision",
            body.toString().getBytes(StandardCharsets.UTF_8),
            state.headers()
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        return resp != null && resp.status() == 200;
    }

    private static String postClaim(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest
    ) throws Exception {
        JSONObject body = new JSONObject().put("digest", digest);
        AgentChannel.Response resp = rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/claim",
            body.toString().getBytes(StandardCharsets.UTF_8),
            state.headers()
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (resp == null || resp.status() != 200 || resp.body() == null) {
            return null;
        }
        JSONObject json = new JSONObject(new String(resp.body(), StandardCharsets.UTF_8));
        JSONObject proposal = json.optJSONObject("proposal");
        JSONObject execution = proposal == null ? null : proposal.optJSONObject("execution");
        String attemptId = execution == null ? "" : execution.optString("attemptId", "").trim();
        if (attemptId.isEmpty()) {
            attemptId = json.optString("attemptId", "").trim();
        }
        return attemptId.isEmpty() ? null : attemptId;
    }

    private static void postSmsComposeReceipt(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId,
        String outcome,
        String status
    ) throws Exception {
        JSONObject result = new JSONObject()
            .put("kind", "sms-compose")
            .put("status", status);
        JSONObject receipt = new JSONObject()
            .put("outcome", outcome)
            .put("operationId", proposalId)
            .put("result", result);
        JSONObject body = new JSONObject()
            .put("digest", digest)
            .put("attemptId", attemptId)
            .put("receipt", receipt);
        rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/receipt",
            body.toString().getBytes(StandardCharsets.UTF_8),
            state.headers()
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private static void postNotDispatchedReceipt(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId
    ) throws Exception {
        JSONObject receipt = new JSONObject()
            .put("outcome", "failed")
            .put("code", NOT_DISPATCHED_CODE);
        JSONObject body = new JSONObject()
            .put("digest", digest)
            .put("attemptId", attemptId)
            .put("receipt", receipt);
        rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/receipt",
            body.toString().getBytes(StandardCharsets.UTF_8),
            state.headers()
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void invalidateEnrollment(EnrollmentState failedState) {
        synchronized (enrollmentLock) {
            if (cachedEnrollment == failedState) {
                cachedEnrollment = null;
            }
        }
    }

    private static boolean isExpired(String expiresAtIso, Instant now) {
        try {
            return !Instant.parse(expiresAtIso).isAfter(now);
        } catch (Exception unparseable) {
            return false;
        }
    }

    private Rpc rpcForChannel(AgentChannel channel) {
        return (method, path, body, headers) -> {
            CompletableFuture<AgentChannel.Response> future = new CompletableFuture<>();
            String reqId = UUID.randomUUID().toString();
            Map<String, Object> safeHeaders = headers == null ? Map.of() : headers;
            FailCode refused = channel.ask(
                CallerKind.RENDERER,
                channelOwner,
                reqId,
                method,
                path,
                false,
                body,
                safeHeaders,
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
                future.complete(null);
            }
            return future;
        };
    }

    /** Builds the {@code alpha://messages/compose} URI targeting native Messages with {@code userInitiatedSend = false}. */
    static String buildMessagesComposeUri(String phoneNumber, String recipientName, String body) {
        StringBuilder uri = new StringBuilder(AlphaIpcContract.SCHEME_ALPHA)
            .append("://messages/compose?to=")
            .append(urlEncode(phoneNumber == null ? "" : phoneNumber.trim()));
        if (recipientName != null && !recipientName.isBlank()) {
            uri.append("&name=").append(urlEncode(recipientName.trim()));
        }
        if (body != null && !body.isBlank()) {
            uri.append("&body=").append(urlEncode(body));
        }
        return uri.toString();
    }

    private static String urlEncode(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static ComposeLauncher createAndroidComposeLauncher(Context appContext) {
        return new ComposeLauncher() {
            @Override public boolean isMessagesInstalled() {
                AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
                List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "messages");
                for (AlphaSuitePolicy.AppRule rule : candidates) {
                    if (AlphaIpcContract.hasCoreSignature(appContext, rule.applicationId())) {
                        return true;
                    }
                }
                return false;
            }

            @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                if (phoneNumber == null || phoneNumber.isBlank()) return false;
                AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
                List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "messages");
                AlphaHeadlessViewOpenHandler.LaunchExecutor launcher =
                    AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext);
                String deepUri = buildMessagesComposeUri(phoneNumber, recipientName, body);
                String payloadJson;
                try {
                    JSONObject payload = new JSONObject()
                        .put("view", "Messages")
                        .put("to", phoneNumber.trim());
                    if (recipientName != null && !recipientName.isBlank()) {
                        payload.put("name", recipientName.trim());
                    }
                    if (body != null && !body.isBlank()) {
                        payload.put("body", body);
                    }
                    payloadJson = payload.toString();
                } catch (JSONException ignored) {
                    payloadJson = "";
                }
                for (AlphaSuitePolicy.AppRule rule : candidates) {
                    String pkg = rule.applicationId();
                    if (!launcher.isSignedAlphaInstalled(pkg)) continue;
                    if (launcher.launchAgentOpen(pkg, deepUri, null, payloadJson, null)) {
                        launcher.collapseOverlay();
                        return true;
                    }
                }
                return false;
            }
        };
    }

    private static ResolvedContact resolveAndroidContact(Context appContext, String rawQuery) {
        if (appContext == null || rawQuery == null || rawQuery.isBlank()) return null;
        if (appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        String queryFold = normalizeName(rawQuery);
        if (queryFold.isEmpty()) return null;
        String[] projection = new String[] {
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
        };
        Map<Long, ContactCandidate> exact = new LinkedHashMap<>();
        Map<Long, ContactCandidate> partial = new LinkedHashMap<>();
        try (Cursor cursor = appContext.getContentResolver().query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            null
        )) {
            if (cursor == null) return null;
            int idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID);
            int nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
            int numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
            int superCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY);
            int primCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_PRIMARY);
            int scanned = 0;
            while (cursor.moveToNext() && scanned < 2_000) {
                scanned++;
                if (idCol < 0 || nameCol < 0 || numCol < 0) break;
                long contactId = cursor.getLong(idCol);
                String name = cursor.getString(nameCol);
                String number = cursor.getString(numCol);
                if (name == null || number == null || number.isBlank()) continue;
                String nameFold = normalizeName(name);
                if (nameFold.isEmpty()) continue;
                int rank = (superCol >= 0 && cursor.getInt(superCol) > 0) ? 2
                    : ((primCol >= 0 && cursor.getInt(primCol) > 0) ? 1 : 0);
                if (nameFold.equals(queryFold)) {
                    recordContactCandidate(exact, contactId, name.trim(), number.trim(), rank);
                } else if (matchesNameQuery(nameFold, queryFold)) {
                    recordContactCandidate(partial, contactId, name.trim(), number.trim(), rank);
                }
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
        if (exact.size() == 1) {
            ContactCandidate winner = exact.values().iterator().next();
            return new ResolvedContact(winner.displayName, winner.phoneNumber, false);
        }
        if (exact.size() > 1) {
            return new ResolvedContact("", "", true);
        }
        if (partial.size() == 1) {
            ContactCandidate winner = partial.values().iterator().next();
            return new ResolvedContact(winner.displayName, winner.phoneNumber, false);
        }
        if (partial.size() > 1) {
            return new ResolvedContact("", "", true);
        }
        return null;
    }

    private record ContactCandidate(String displayName, String phoneNumber, int rank) {}

    private static void recordContactCandidate(
        Map<Long, ContactCandidate> map,
        long contactId,
        String displayName,
        String phoneNumber,
        int rank
    ) {
        ContactCandidate existing = map.get(contactId);
        if (existing == null || rank > existing.rank()) {
            map.put(contactId, new ContactCandidate(displayName, phoneNumber, rank));
        }
    }

    private static String normalizeName(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim().replaceAll("\\s+", " ");
    }

    private static boolean matchesNameQuery(String nameFold, String queryFold) {
        if (nameFold.startsWith(queryFold + " ") || nameFold.endsWith(" " + queryFold)) {
            return true;
        }
        String[] tokens = nameFold.split(" ");
        for (String token : tokens) {
            if (token.equals(queryFold)) return true;
        }
        return false;
    }

    public void close() {
        executor.shutdownNow();
    }

    private static void warnQuietly(String message) {
        try {
            Log.w(TAG, message);
        } catch (RuntimeException ignored) {
        }
    }
}
