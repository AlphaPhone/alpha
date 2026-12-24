package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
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
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.ContactsContract;
import android.util.Log;
import androidx.core.content.ContextCompat;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Headless Core review coordinator handling {@code INBOX_COMPOSE_EMAIL} drafts,
 * {@code /api/approvals} and Slack/Telegram/Signal proposal cards, and pre-turn
 * {@code metadata.pendingReviews} / {@code DECIDE_PENDING_REVIEW} resolution.
 *
 * <p>Hard security invariants:
 * <ul>
 *   <li>Email compose NEVER sends silently: approval strictly opens the signed native Inbox
 *       composer prefilled via {@code alpha://inbox/compose}.</li>
 *   <li>Wallet transfer requests ({@code /api/wallet/requests} or any wallet-related approval)
 *       are NEVER polled, surfaced in overlay, or admitted into {@code pendingReviews}.</li>
 *   <li>{@code DECIDE_PENDING_REVIEW} decisions are admitted strictly against a snapshot captured
 *       BEFORE sending the turn, preventing same-turn self-approval.</li>
 *   <li>Dismissing the overlay sheet ({@code choose.accept(null)}) removes the local card without
 *       approving or rejecting the backend record.</li>
 * </ul>
 */
public final class AlphaHeadlessReviewCoordinator {
    private static final String TAG = "AlphaHeadlessReview";

    static final String ACTION_INBOX_COMPOSE_EMAIL = "INBOX_COMPOSE_EMAIL";
    static final String ACTION_DECIDE_PENDING_REVIEW = "DECIDE_PENDING_REVIEW";

    static final String ROUTE_APPROVALS_PENDING = "/api/approvals?state=pending&limit=50";
    static final String ROUTE_APPROVALS_PREFIX = "/api/approvals/";
    static final String ROUTE_SLACK_DRAFTS = "/api/slack/drafts";
    static final String ROUTE_TELEGRAM_PROPOSALS = "/api/telegram/account/proposals";
    static final String ROUTE_TELEGRAM_APPROVE = "/api/telegram/account/proposals/approve";
    static final String ROUTE_TELEGRAM_DECLINE = "/api/telegram/account/proposals/decline";
    static final String ROUTE_SIGNAL_PROPOSALS = "/api/signal/account/proposals";
    static final String ROUTE_SIGNAL_APPROVE = "/api/signal/account/proposals/approve";
    static final String ROUTE_SIGNAL_DECLINE = "/api/signal/account/proposals/decline";

    static final int MAX_PENDING_REVIEWS = 8;
    private static final int MAX_TITLE_CHARS = 160;
    private static final int MAX_DETAIL_CHARS = 800;
    private static final int MAX_RECIPIENTS = 20;
    private static final int MAX_EMAIL_SUBJECT_CHARS = 300;
    private static final int MAX_EMAIL_BODY_CHARS = 8_000;
    private static final int MAX_SEEN_EMAIL_DRAFTS = 128;
    private static final long RPC_TIMEOUT_MS = 10_000L;

    private static final Pattern REVIEW_ID_PATTERN =
        Pattern.compile("^[a-z][a-z0-9_-]{0,31}:[A-Za-z0-9._:@=+-]{1,256}$");
    private static final Pattern REVIEW_TOKEN_DISALLOWED = Pattern.compile("[^A-Za-z0-9._:@=+-]");
    private static final Pattern CONTROL_SINGLE_LINE = Pattern.compile("[\\p{Cc}\\u2028\\u2029]+");
    private static final Pattern CONTROL_MULTI_LINE = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");
    private static final Pattern WALLET_BLOCKED_PATTERN = Pattern.compile(
        "wallet|solana|ethereum|blockchain|token_?transfer|send_?token|transfer_?funds|spend_?limit|(?:^|[^a-z])crypto(?:$|[^a-z])",
        Pattern.CASE_INSENSITIVE
    );

    private static final Set<String> CALENDAR_CHANGE_KEYS = Set.of(
        "action", "account", "source", "target", "scope", "fields", "recurrence", "response", "notifyAttendees");
    private static final Set<String> CALENDAR_FIELD_KEYS = Set.of(
        "title", "description", "location", "startAt", "endAt", "isAllDay", "timeZone", "attendees");
    private static final Set<String> CALENDAR_RECURRENCE_KEYS = Set.of("rule", "until", "excluded");
    private static final DateTimeFormatter CALENDAR_DATE = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.US);
    private static final DateTimeFormatter CALENDAR_TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

    private static final Set<String> ALLOWED_PENDING_REVIEW_KINDS = Set.of(
        "sms",
        "email",
        "contact",
        "call",
        "calendar",
        "telegram",
        "slack",
        "files",
        "browser",
        "screen",
        "notes",
        "photos",
        "recording_summary",
        "device_action"
    );

    /** Minimal async RPC seam for Resident Agent approval and messaging proposal routes. */
    @FunctionalInterface
    public interface Rpc {
        CompletableFuture<AgentChannel.Response> request(String method, String path, byte[] body);
    }

    /** Read-only contact email resolver for named recipients in {@code INBOX_COMPOSE_EMAIL}. */
    @FunctionalInterface
    public interface EmailContactResolver {
        ResolvedEmailContact resolve(String query);
    }

    /** Launches the signed native Inbox compose screen with a prefilled draft (never sends). */
    @FunctionalInterface
    public interface InboxComposeLauncher {
        boolean openComposeDraft(List<String> to, String cc, String subject, String body);
    }

    /** Overlay UI callback presenting tracked review cards and dismissing them on voice resolution. */
    public interface ReviewPresenter {
        void showReview(
            String reviewId,
            String kind,
            String title,
            String detail,
            String approveLabel,
            String cancelLabel,
            Consumer<Boolean> choose
        );

        default boolean isCurrent() { return true; }

        default boolean mayOffer() { return isCurrent(); }

        default void dismissReview(String reviewId) {}

        /** Tells the owner how something they approved ended, on a card with nothing left to approve. */
        default void showOutcome(String reviewId, String title, String detail) {
            showReview("outcome:" + reviewId, AlphaHeadlessDeviceActionClient.FILES_NOTICE, title, detail, "", "Close", closed -> {});
        }

        /** Holds while the owner signed in now stays signed in, whichever chat they are in. */
        default BooleanSupplier ownerVisit() { return () -> true; }

        default void pruneInactiveReviews() {}
    }

    /** Contact email lookup result for {@code INBOX_COMPOSE_EMAIL} contact names. */
    public record ResolvedEmailContact(String displayName, String emailAddress, boolean ambiguous) {}

    /** Parsed {@code INBOX_COMPOSE_EMAIL} local draft handoff from {@code actionResults}. */
    public record EmailDraft(
        String requestMessageId,
        List<String> to,
        List<String> contacts,
        String subject,
        String body
    ) {}

    /** Parsed {@code DECIDE_PENDING_REVIEW} structured decision from {@code actionResults}. */
    public record PendingReviewDecision(
        String reviewId,
        String decision
    ) {}

    /** Validated summary entry carried in {@code metadata.pendingReviews}. */
    public record PendingReviewSummary(
        String id,
        String kind,
        String title,
        String detail,
        String status
    ) {
        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id)
                    .put("kind", kind)
                    .put("title", title)
                    .put("detail", detail)
                    .put("status", status);
            } catch (JSONException ignored) {
            }
            return obj;
        }
    }

    /** Immutable pre-turn snapshot of active review cards preventing same-turn self-approval. */
    public record PendingReviewsSnapshot(
        List<PendingReviewSummary> summaries,
        Map<String, UUID> bindings
    ) {
        public static final PendingReviewsSnapshot EMPTY = new PendingReviewsSnapshot(List.of(), Map.of());

        public boolean isEmpty() {
            return summaries == null || summaries.isEmpty();
        }

        public boolean containsId(String reviewId) {
            return reviewId != null && bindings != null && bindings.containsKey(reviewId);
        }

        public JSONArray toJsonArray() {
            JSONArray array = new JSONArray();
            if (summaries != null) {
                for (PendingReviewSummary summary : summaries) {
                    array.put(summary.toJson());
                }
            }
            return array;
        }
    }

    /** Parsed {@code /api/approvals} pending request (non-Wallet). */
    public record ApprovalItem(
        String id,
        String revision,
        String reviewId,
        JSONObject payload
    ) {}

    /** What the owner sees of a Calendar change; one that is not {@code whole} can only be declined. */
    private record CalendarCard(String title, String detail, boolean whole) {}

    /** Parsed open Slack send draft from {@code /api/slack/drafts}. */
    public record SlackDraftItem(
        String id,
        int revision,
        String reviewId,
        String title,
        String detail
    ) {}

    /** Parsed pending Telegram send proposal from {@code /api/telegram/account/proposals}. */
    public record TelegramProposalItem(
        long id,
        int revision,
        String reviewId,
        String title,
        String detail
    ) {}

    /** Parsed pending Signal send proposal from {@code /api/signal/account/proposals}. */
    public record SignalProposalItem(
        long id,
        int revision,
        String reviewId,
        String title,
        String detail
    ) {}

    private static final class ActiveReviewEntry {
        final UUID binding = UUID.randomUUID();
        final String reviewId;
        final String kind;
        final String revisionKey;
        final String title;
        final String detail;
        final AtomicBoolean settled = new AtomicBoolean(false);
        final Consumer<Boolean> executor;
        final Runnable onDismissWithoutDecision;
        ReviewPresenter presenter;

        ActiveReviewEntry(
            String reviewId,
            String kind,
            String revisionKey,
            String title,
            String detail,
            Consumer<Boolean> executor
        ) {
            this(reviewId, kind, revisionKey, title, detail, executor, null);
        }

        ActiveReviewEntry(
            String reviewId,
            String kind,
            String revisionKey,
            String title,
            String detail,
            Consumer<Boolean> executor,
            Runnable onDismissWithoutDecision
        ) {
            this.reviewId = reviewId;
            this.kind = kind;
            this.revisionKey = revisionKey;
            this.title = title;
            this.detail = detail;
            this.executor = executor;
            this.onDismissWithoutDecision = onDismissWithoutDecision;
        }

        boolean settle(boolean approved) {
            if (!settled.compareAndSet(false, true)) {
                return false;
            }
            if (!presenter.isCurrent()) {
                if (onDismissWithoutDecision != null) {
                    onDismissWithoutDecision.run();
                }
                return false;
            }
            executor.accept(approved);
            return true;
        }

        boolean dismissWithoutDecision() {
            if (!settled.compareAndSet(false, true)) {
                return false;
            }
            if (onDismissWithoutDecision != null) {
                onDismissWithoutDecision.run();
            }
            return true;
        }
    }

    private final boolean enabled;
    private final EmailContactResolver contactResolver;
    private final InboxComposeLauncher inboxComposeLauncher;
    private final ExecutorService executor;
    private final String channelOwner = "headless-review-" + UUID.randomUUID();
    private final Map<String, ActiveReviewEntry> activeReviews = new LinkedHashMap<>();
    private final Set<String> seenEmailDraftKeys = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_SEEN_EMAIL_DRAFTS;
            }
        })
    );
    private final Set<String> recentlyDecidedKeys = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public AlphaHeadlessReviewCoordinator(Context context) {
        Context appContext = context.getApplicationContext();
        this.enabled = BuildConfig.ALPHA_CORE_HEADLESS;
        this.contactResolver = query -> resolveAndroidEmailContact(appContext, query);
        this.inboxComposeLauncher = createAndroidInboxComposeLauncher(appContext);
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "AlphaHeadlessReview");
            thread.setDaemon(true);
            return thread;
        });
    }

    AlphaHeadlessReviewCoordinator(
        boolean enabled,
        EmailContactResolver contactResolver,
        InboxComposeLauncher inboxComposeLauncher,
        ExecutorService executor
    ) {
        this.enabled = enabled;
        this.contactResolver = contactResolver != null ? contactResolver : query -> null;
        this.inboxComposeLauncher = inboxComposeLauncher != null ? inboxComposeLauncher : (to, cc, subject, body) -> false;
        this.executor = executor != null ? executor : Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "AlphaHeadlessReviewTest");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Captures an immutable pre-turn snapshot of active non-Wallet review cards for {@code metadata.pendingReviews}. */
    public PendingReviewsSnapshot captureSnapshot(boolean sensitive) {
        if (!enabled || closed.get() || sensitive) {
            return PendingReviewsSnapshot.EMPTY;
        }
        List<PendingReviewSummary> summaries = new ArrayList<>();
        Map<String, UUID> bindings = new LinkedHashMap<>();
        List<ActiveReviewEntry> candidates;
        synchronized (activeReviews) {
            candidates = List.copyOf(activeReviews.values());
        }
        for (ActiveReviewEntry entry : candidates) {
            if (entry.settled.get()) continue;
            if (!entry.presenter.isCurrent()) {
                synchronized (activeReviews) {
                    if (activeReviews.remove(entry.reviewId, entry) && entry.dismissWithoutDecision()) {
                        entry.presenter.dismissReview(entry.reviewId);
                    }
                }
                continue;
            }
            if (summaries.size() >= MAX_PENDING_REVIEWS) continue;
            if (!isValidReviewId(entry.reviewId) || !ALLOWED_PENDING_REVIEW_KINDS.contains(entry.kind)) continue;
            String title = cleanSingleLine(entry.title, MAX_TITLE_CHARS);
            if (title.isEmpty()) continue;
            String detail = cleanMultiLine(entry.detail, MAX_DETAIL_CHARS);
            summaries.add(new PendingReviewSummary(
                entry.reviewId,
                entry.kind,
                title,
                detail,
                "awaiting_decision"
            ));
            bindings.put(entry.reviewId, entry.binding);
        }
        if (summaries.isEmpty()) {
            return PendingReviewsSnapshot.EMPTY;
        }
        return new PendingReviewsSnapshot(
            Collections.unmodifiableList(summaries),
            Collections.unmodifiableMap(bindings)
        );
    }

    /** Dismisses and removes active review entries whose presenter is no longer current. */
    public void pruneInactiveReviews() {
        List<ActiveReviewEntry> candidates;
        synchronized (activeReviews) {
            candidates = List.copyOf(activeReviews.values());
        }
        for (ActiveReviewEntry entry : candidates) {
            if (entry.settled.get() || entry.presenter == null || entry.presenter.isCurrent()) continue;
            boolean removed;
            synchronized (activeReviews) {
                removed = activeReviews.remove(entry.reviewId, entry);
            }
            if (removed && entry.dismissWithoutDecision()) {
                entry.presenter.dismissReview(entry.reviewId);
            }
        }
    }

    /** Attaches {@code metadata.pendingReviews} to an outgoing turn payload when active cards exist. */
    public static void attachPendingReviewsMetadata(JSONObject payload, PendingReviewsSnapshot snapshot) {
        if (payload == null || snapshot == null || snapshot.isEmpty()) return;
        try {
            JSONObject metadata = payload.optJSONObject("metadata");
            if (metadata == null) {
                metadata = new JSONObject();
                payload.put("metadata", metadata);
            }
            metadata.put("pendingReviews", snapshot.toJsonArray());
        } catch (JSONException ignored) {
        }
    }

    /** Extracts the last valid {@code INBOX_COMPOSE_EMAIL} local-compose draft from {@code actionResults}. */
    public static EmailDraft extractEmailDraft(JSONArray actionResults, String fallbackTurnKey) {
        if (actionResults == null || actionResults.length() == 0) return null;
        EmailDraft matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null || !ACTION_INBOX_COMPOSE_EMAIL.equals(entry.optString("action", ""))) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject values = data.optJSONObject("values");
            if (values == null) continue;
            if (!"local-compose".equals(values.optString("mode", ""))) continue;
            if (!"inbox".equals(values.optString("targetId", ""))) continue;
            JSONObject draft = values.optJSONObject("emailDraft");
            if (draft == null) continue;
            String requestMessageId = draft.optString("requestMessageId", "").trim();
            if (requestMessageId.isEmpty()) {
                requestMessageId = fallbackTurnKey == null ? "" : fallbackTurnKey.trim();
            }
            if (requestMessageId.isEmpty()) {
                requestMessageId = UUID.randomUUID().toString();
            }
            List<String> to = parseStringList(draft.optJSONArray("to"), true);
            List<String> contacts = parseStringList(draft.optJSONArray("contacts"), false);
            String subject = cleanSingleLine(draft.optString("subject", ""), MAX_EMAIL_SUBJECT_CHARS);
            String body = cleanMultiLine(draft.optString("body", ""), MAX_EMAIL_BODY_CHARS);
            if (to.isEmpty() && contacts.isEmpty() && subject.isEmpty() && body.isEmpty()) continue;
            matched = new EmailDraft(
                requestMessageId,
                Collections.unmodifiableList(to),
                Collections.unmodifiableList(contacts),
                subject,
                body
            );
        }
        return matched;
    }

    /** Extracts valid structured {@code DECIDE_PENDING_REVIEW} decisions from {@code actionResults}. */
    public static List<PendingReviewDecision> extractPendingReviewDecisions(JSONArray actionResults) {
        if (actionResults == null || actionResults.length() == 0) return List.of();
        List<PendingReviewDecision> decisions = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null || !ACTION_DECIDE_PENDING_REVIEW.equals(entry.optString("action", ""))) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            String errorCode = data.optString("code", "").trim();
            if (!errorCode.isEmpty()) continue;
            String reviewId = data.optString("reviewId", "").trim();
            String decision = data.optString("decision", "").trim();
            if (reviewId.isEmpty() || !isValidReviewId(reviewId) || !seen.add(reviewId)) continue;
            if (!"approve".equals(decision) && !"decline".equals(decision)) continue;
            decisions.add(new PendingReviewDecision(reviewId, decision));
        }
        return Collections.unmodifiableList(decisions);
    }

    /** Builds the {@code alpha://inbox/compose} deep-link URI matching native {@code InboxAgentOpenHandler}. */
    public static String buildInboxComposeUri(List<String> to, String cc, String subject, String body) {
        StringBuilder uri = new StringBuilder(AlphaIpcContract.SCHEME_ALPHA).append("://inbox/compose");
        boolean hasQuery = false;
        String joinedTo = to == null ? "" : String.join(", ", to);
        if (!joinedTo.isBlank()) {
            uri.append("?to=").append(urlEncode(joinedTo));
            hasQuery = true;
        }
        if (cc != null && !cc.isBlank()) {
            uri.append(hasQuery ? "&cc=" : "?cc=").append(urlEncode(cc.trim()));
            hasQuery = true;
        }
        if (subject != null && !subject.isBlank()) {
            uri.append(hasQuery ? "&subject=" : "?subject=").append(urlEncode(subject));
            hasQuery = true;
        }
        if (body != null && !body.isBlank()) {
            uri.append(hasQuery ? "&body=" : "?body=").append(urlEncode(body));
        }
        return uri.toString();
    }

    /** Applies returned {@code DECIDE_PENDING_REVIEW} decisions strictly against the pre-turn snapshot. */
    public Set<String> applyDecisions(
        PendingReviewsSnapshot preTurnSnapshot,
        List<PendingReviewDecision> decisions,
        ReviewPresenter presenter
    ) {
        if (!enabled || closed.get() || preTurnSnapshot == null || preTurnSnapshot.isEmpty()
            || decisions == null || decisions.isEmpty()) {
            return Set.of();
        }
        Set<String> appliedIds = new LinkedHashSet<>();
        for (PendingReviewDecision decision : decisions) {
            if (decision == null || !preTurnSnapshot.containsId(decision.reviewId())) {
                continue;
            }
            if (!"approve".equals(decision.decision()) && !"decline".equals(decision.decision())) {
                continue;
            }
            boolean approved = "approve".equals(decision.decision());
            if (presenter != null && !presenter.mayOffer()) break;
            ActiveReviewEntry entry;
            synchronized (activeReviews) {
                entry = activeReviews.get(decision.reviewId());
                if (entry == null || !entry.binding.equals(preTurnSnapshot.bindings().get(decision.reviewId()))) {
                    continue;
                }
                activeReviews.remove(decision.reviewId());
            }
            if (presenter != null) {
                presenter.dismissReview(decision.reviewId());
            }
            if (entry.settle(approved)) {
                appliedIds.add(decision.reviewId());
            }
        }
        return Collections.unmodifiableSet(appliedIds);
    }

    /** Presents an {@code INBOX_COMPOSE_EMAIL} owner-review card asynchronously. */
    public void presentEmailDraftAsync(EmailDraft draft, ReviewPresenter presenter) {
        if (!enabled || closed.get() || draft == null || presenter == null) return;
        executor.execute(() -> presentEmailDraft(draft, presenter));
    }

    /** Presents an {@code INBOX_COMPOSE_EMAIL} owner-review card and opens signed native Inbox on tap. */
    public boolean presentEmailDraft(EmailDraft draft, ReviewPresenter presenter) {
        if (!enabled || closed.get() || draft == null || presenter == null || !presenter.mayOffer()) return false;
        String reviewId = makeReviewId("email", draft.requestMessageId());
        if (reviewId == null) return false;
        String dedupKey = draft.requestMessageId() + "|" + String.join(",", draft.to())
            + "|" + String.join(",", draft.contacts()) + "|" + draft.subject();
        if (!seenEmailDraftKeys.add(dedupKey)) {
            return false;
        }
        List<String> resolvedAddresses = new ArrayList<>(draft.to());
        List<String> unaddressed = new ArrayList<>();
        for (String contactName : draft.contacts()) {
            ResolvedEmailContact resolved = contactResolver.resolve(contactName);
            if (resolved != null && !resolved.ambiguous()
                && resolved.emailAddress() != null && !resolved.emailAddress().isBlank()) {
                if (!resolvedAddresses.contains(resolved.emailAddress())) {
                    resolvedAddresses.add(resolved.emailAddress());
                }
            } else {
                unaddressed.add(contactName);
            }
        }
        List<String> displayRecipients = new ArrayList<>(resolvedAddresses);
        displayRecipients.addAll(unaddressed);
        String cardTitle = displayRecipients.isEmpty()
            ? "Review email"
            : "Email to " + String.join(", ", displayRecipients);
        String detail = buildEmailReviewDetail(resolvedAddresses, unaddressed, draft.subject(), draft.body());
        List<String> finalAddresses = Collections.unmodifiableList(resolvedAddresses);

        ActiveReviewEntry entry = new ActiveReviewEntry(
            reviewId,
            "email",
            draft.requestMessageId(),
            cardTitle,
            detail,
            approved -> {
                if (approved) {
                    inboxComposeLauncher.openComposeDraft(finalAddresses, "", draft.subject(), draft.body());
                }
            }
        );
        if (registerAndPresent(entry, "Open email draft", "Cancel", presenter)) return true;
        seenEmailDraftKeys.remove(dedupKey);
        return false;
    }

    /** Polls {@code /api/approvals}, Slack drafts, Telegram proposals, and Signal proposals asynchronously. */
    public void pollAndReviewPendingAsync(
        AgentChannel channel,
        ReviewPresenter presenter,
        Set<String> skipReviewIds
    ) {
        if (!enabled || closed.get() || channel == null || presenter == null) return;
        Set<String> safeSkip = skipReviewIds == null ? Set.of() : Set.copyOf(skipReviewIds);
        Rpc rpc = rpcForChannel(channel);
        Rpc currentRpc = (method, path, body) -> {
            synchronized (channel.policy()) {
                if (closed.get() || !presenter.isCurrent()) return CompletableFuture.completedFuture(null);
                return rpc.request(method, path, body);
            }
        };
        executor.execute(() -> pollAndReviewPending(currentRpc, presenter, safeSkip, Instant.now()));
    }

    /** Polls pending Calendar approvals and messaging drafts/proposals and presents owner-review cards. */
    public int pollAndReviewPending(
        Rpc rpc,
        ReviewPresenter presenter,
        Set<String> skipReviewIds,
        Instant now
    ) {
        if (!enabled || closed.get() || rpc == null || presenter == null) return 0;
        Instant effectiveNow = now != null ? now : Instant.now();
        Set<String> skip = skipReviewIds == null ? Set.of() : skipReviewIds;
        int presented = 0;

        if (!presenter.mayOffer()) return presented;
        JSONObject approvalsRoot = fetchJson(rpc, ROUTE_APPROVALS_PENDING);
        if (approvalsRoot != null) {
            for (ApprovalItem item : parsePendingApprovals(approvalsRoot.optJSONArray("approvals"), effectiveNow)) {
                if (skip.contains(item.reviewId())) continue;
                String revKey = item.reviewId() + "@" + item.revision();
                if (recentlyDecidedKeys.contains(revKey) || awaitsDecision(item)) continue;
                String feedRoute = calendarFeedRoute(item.payload());
                CalendarCard card = calendarCard(item.payload(), feedRoute == null ? null : fetchJson(rpc, feedRoute));
                ActiveReviewEntry entry = new ActiveReviewEntry(
                    item.reviewId(),
                    card.whole() ? "calendar" : AlphaHeadlessDeviceActionClient.FILES_NOTICE,
                    card.whole() ? item.revision() : item.revision() + " incomplete",
                    card.title(),
                    card.detail(),
                    approved -> resolveApprovalAsync(rpc, item, approved, revKey)
                );
                if (registerAndPresent(entry, card.whole() ? "Approve" : "", "Decline", presenter)) {
                    presented++;
                }
            }
        }

        if (!presenter.mayOffer()) return presented;
        JSONObject slackRoot = fetchJson(rpc, ROUTE_SLACK_DRAFTS);
        if (slackRoot != null) {
            for (SlackDraftItem draft : parseSlackDrafts(slackRoot.optJSONArray("drafts"))) {
                if (skip.contains(draft.reviewId())) continue;
                String revKey = draft.reviewId() + "@" + draft.revision();
                if (recentlyDecidedKeys.contains(revKey)) continue;
                ActiveReviewEntry entry = new ActiveReviewEntry(
                    draft.reviewId(),
                    "slack",
                    String.valueOf(draft.revision()),
                    draft.title(),
                    draft.detail(),
                    approved -> resolveSlackDraftAsync(rpc, draft, approved, revKey, presenter)
                );
                if (registerAndPresent(entry, "Send", "Decline", presenter)) {
                    presented++;
                }
            }
        }

        if (!presenter.mayOffer()) return presented;
        JSONObject telegramRoot = fetchJson(rpc, ROUTE_TELEGRAM_PROPOSALS);
        if (telegramRoot != null) {
            TelegramProposalItem proposal = parseTelegramProposal(telegramRoot.optJSONObject("pending"));
            if (proposal != null && !skip.contains(proposal.reviewId())) {
                String revKey = proposal.reviewId() + "@" + proposal.revision();
                if (!recentlyDecidedKeys.contains(revKey)) {
                    ActiveReviewEntry entry = new ActiveReviewEntry(
                        proposal.reviewId(),
                        "telegram",
                        String.valueOf(proposal.revision()),
                        proposal.title(),
                        proposal.detail(),
                        approved -> resolveTelegramProposalAsync(rpc, proposal, approved, revKey, presenter)
                    );
                    if (registerAndPresent(entry, "Send", "Decline", presenter)) {
                        presented++;
                    }
                }
            }
        }

        if (!presenter.mayOffer()) return presented;
        JSONObject signalRoot = fetchJson(rpc, ROUTE_SIGNAL_PROPOSALS);
        if (signalRoot != null) {
            SignalProposalItem proposal = parseSignalProposal(signalRoot.optJSONObject("pending"));
            if (proposal != null && !skip.contains(proposal.reviewId())) {
                String revKey = proposal.reviewId() + "@" + proposal.revision();
                if (!recentlyDecidedKeys.contains(revKey)) {
                    ActiveReviewEntry entry = new ActiveReviewEntry(
                        proposal.reviewId(),
                        "device_action",
                        String.valueOf(proposal.revision()),
                        proposal.title(),
                        proposal.detail(),
                        approved -> resolveSignalProposalAsync(rpc, proposal, approved, revKey, presenter)
                    );
                    String approveLabel = isSignalSendTitle(proposal.title())
                        ? "Send"
                        : "Approve";
                    if (registerAndPresent(entry, approveLabel, "Decline", presenter)) {
                        presented++;
                    }
                }
            }
        }

        return presented;
    }

    /** Parses pending Calendar change approvals from {@code GET /api/approvals}; every other action stays tap-only. */
    public static List<ApprovalItem> parsePendingApprovals(JSONArray approvals, Instant now) {
        if (approvals == null || approvals.length() == 0) return List.of();
        List<ApprovalItem> result = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        for (int index = 0; index < approvals.length(); index++) {
            JSONObject row = approvals.optJSONObject(index);
            if (row == null) continue;
            if (!"pending".equals(row.optString("state", "").trim())) continue;
            String id = row.optString("id", "").trim();
            String revision = row.optString("revision", "").trim();
            if (id.isEmpty() || revision.isEmpty() || !seenIds.add(id)) continue;
            String expiresAt = row.optString("expiresAt", "").trim();
            if (!expiresAt.isEmpty() && isExpired(expiresAt, now)) continue;
            if (isWalletOrBlockedApproval(row)) continue;

            JSONObject payload = row.optJSONObject("payload");
            JSONObject change = payload == null ? null : payload.optJSONObject("change");
            if (change == null || !isCalendarChangeAction(change.optString("action", ""))) continue;
            String reviewId = makeReviewId("calendar", id);
            if (reviewId == null) continue;
            result.add(new ApprovalItem(id, revision, reviewId, payload));
        }
        return Collections.unmodifiableList(result);
    }

    /** Parses open Slack send drafts from {@code GET /api/slack/drafts}. */
    public static List<SlackDraftItem> parseSlackDrafts(JSONArray drafts) {
        if (drafts == null || drafts.length() == 0) return List.of();
        List<SlackDraftItem> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < drafts.length(); index++) {
            JSONObject row = drafts.optJSONObject(index);
            if (row == null) continue;
            String phase = row.optString("phase", "open").trim();
            if (!"open".equals(phase)) continue;
            String id = row.optString("id", "").trim();
            String channel = row.optString("channel", "").trim();
            if (id.isEmpty() || channel.isEmpty() || !seen.add(id)) continue;
            int revision = row.optInt("revision", 1);
            if (revision < 0) continue;
            String destination = normalizeSlackSystemLabel(firstNonBlank(row.optString("destination", ""), channel));
            String teamName = firstNonBlank(row.optString("teamName", ""), row.optString("accountId", ""));
            String text = cleanMultiLine(row.optString("text", ""));
            String reviewId = makeReviewId("slack", id);
            if (reviewId == null) continue;
            String title = teamName.isEmpty()
                ? "Slack message to " + destination
                : "Slack message to " + destination + " (" + teamName + ")";
            result.add(new SlackDraftItem(id, revision, reviewId, cleanSingleLine(title, MAX_TITLE_CHARS), text));
        }
        return Collections.unmodifiableList(result);
    }

    /** Parses a pending Telegram send proposal from {@code GET /api/telegram/account/proposals}. */
    public static TelegramProposalItem parseTelegramProposal(JSONObject pending) {
        if (pending == null || !pending.has("id") || !pending.has("revision")) return null;
        long id = pending.optLong("id", -1L);
        int revision = pending.optInt("revision", -1);
        String chat = pending.optString("chat", "").trim();
        String text = cleanMultiLine(pending.optString("text", ""));
        if (id < 0L || revision < 0 || chat.isEmpty() || text.isEmpty()) return null;
        String destination = firstNonBlank(pending.optString("title", ""), chat);
        String reviewId = makeReviewId("telegram", String.valueOf(id));
        if (reviewId == null) return null;
        String title = cleanSingleLine("Telegram message to " + destination, MAX_TITLE_CHARS);
        return new TelegramProposalItem(id, revision, reviewId, title, text);
    }

    /** Parses a pending Signal proposal from {@code GET /api/signal/account/proposals}. */
    public static SignalProposalItem parseSignalProposal(JSONObject pending) {
        if (pending == null || !pending.has("id") || !pending.has("revision")) return null;
        long id = pending.optLong("id", -1L);
        int revision = pending.optInt("revision", -1);
        String chatId = firstNonBlank(pending.optString("chat", ""), pending.optString("chatId", ""));
        String opKind = pending.optString("opKind", "").trim();
        long targetMsg = pending.optLong("targetMsg", 0L);
        String text = cleanMultiLine(pending.optString("text", ""));
        if (id < 0L || revision < 0 || !isSupportedSignalOpKind(opKind)) return null;
        boolean chatOptional = isSignalChatOptionalOp(opKind);
        if (!chatOptional && chatId.isEmpty()) return null;
        String destination = firstNonBlank(
            pending.optString("title", ""),
            pending.optString("chatTitle", ""),
            chatId,
            defaultSignalDestination(opKind)
        );
        if (text.isEmpty()) {
            if (opKind.isEmpty()
                || "SendText".equals(opKind)
                || "ReplyText".equals(opKind)
                || "EditMsg".equals(opKind)
                || "SendMessage".equals(opKind)
                || "ReplyMessage".equals(opKind)
                || "EditMessage".equals(opKind)) {
                return null;
            }
            text = describeNonTextSignalProposal(opKind, destination, targetMsg);
        }
        String reviewId = makeReviewId("signal", String.valueOf(id));
        if (reviewId == null) return null;
        String title = cleanSingleLine(formatSignalProposalTitle(opKind, destination), MAX_TITLE_CHARS);
        return new SignalProposalItem(id, revision, reviewId, title, text);
    }

    private static boolean isSupportedSignalOpKind(String opKind) {
        return opKind.isEmpty()
            || "SendText".equals(opKind)
            || "ReplyText".equals(opKind)
            || "ForwardMsg".equals(opKind)
            || "React".equals(opKind)
            || "EditMsg".equals(opKind)
            || "DeleteMsg".equals(opKind)
            || "SetTimer".equals(opKind)
            || "ManageChat".equals(opKind)
            || "ManageGroup".equals(opKind)
            || "VerifySafety".equals(opKind)
            || "LinkCompanion".equals(opKind)
            || "UnlinkDevice".equals(opKind)
            || "ChangePolicy".equals(opKind)
            || "SendMessage".equals(opKind)
            || "ReplyMessage".equals(opKind)
            || "ReactMessage".equals(opKind)
            || "EditMessage".equals(opKind)
            || "DeleteMessage".equals(opKind)
            || "VerifySafetyNumber".equals(opKind)
            || "ManageDevices".equals(opKind);
    }

    private static boolean isSignalChatOptionalOp(String opKind) {
        return "LinkCompanion".equals(opKind)
            || "UnlinkDevice".equals(opKind)
            || "ManageDevices".equals(opKind)
            || "ChangePolicy".equals(opKind);
    }

    private static String defaultSignalDestination(String opKind) {
        return "ChangePolicy".equals(opKind) ? "Signal settings" : "Signal devices";
    }

    private static boolean isSignalSendTitle(String title) {
        return title.startsWith("Signal message")
            || title.startsWith("Signal reply")
            || title.startsWith("Forward Signal message");
    }

    private static String normalizeSlackSystemLabel(String label) {
        if ("USLACK".equals(label)) return "Slack";
        if ("USLACKBOT".equals(label)) return "Slackbot";
        return label;
    }

    private static String formatSignalProposalTitle(String opKind, String destination) {
        return switch (opKind) {
            case "ReplyText", "ReplyMessage" -> "Signal reply to " + destination;
            case "ForwardMsg" -> "Forward Signal message to " + destination;
            case "React", "ReactMessage" -> "Signal reaction in " + destination;
            case "EditMsg", "EditMessage" -> "Edit Signal message in " + destination;
            case "DeleteMsg", "DeleteMessage" -> "Delete Signal message in " + destination;
            case "SetTimer" -> "Signal disappearing timer: " + destination;
            case "ManageChat" -> "Signal chat update: " + destination;
            case "ManageGroup" -> "Signal group update: " + destination;
            case "VerifySafety", "VerifySafetyNumber" -> "Verify Signal safety number: " + destination;
            case "LinkCompanion" -> "Link Signal companion device";
            case "UnlinkDevice" -> "Unlink Signal device";
            case "ManageDevices" -> "Manage Signal devices";
            case "ChangePolicy" -> "Update Signal Ask Alpha policy";
            default -> "Signal message to " + destination;
        };
    }

    private static String describeNonTextSignalProposal(String opKind, String destination, long targetMsg) {
        String msgSuffix = targetMsg > 0L ? " #" + targetMsg : "";
        return switch (opKind) {
            case "ForwardMsg" -> "Forward message" + msgSuffix + " to " + destination;
            case "React", "ReactMessage" -> "React to message" + msgSuffix + " in " + destination;
            case "DeleteMsg", "DeleteMessage" -> "Delete message" + msgSuffix + " in " + destination;
            case "SetTimer" -> "Update disappearing messages in " + destination;
            case "ManageChat" -> "Update chat settings for " + destination;
            case "ManageGroup" -> "Update group settings for " + destination;
            case "VerifySafety", "VerifySafetyNumber" -> "Verify safety number for " + destination;
            case "LinkCompanion" -> "Link a companion device";
            case "UnlinkDevice" -> "Unlink linked device" + msgSuffix;
            case "ManageDevices" -> "Manage linked Signal devices";
            case "ChangePolicy" -> "Update Ask Alpha Signal settings";
            default -> "Signal " + opKind + " for " + destination;
        };
    }

    /** True when an approval record touches Wallet or transfer operations and must stay tap-only in Wallet. */
    static boolean isWalletOrBlockedApproval(JSONObject row) {
        if (row == null) return true;
        if (containsWalletToken(row.optString("action", ""))
            || containsWalletToken(row.optString("reason", ""))
            || containsWalletToken(row.optString("kind", ""))
            || containsWalletToken(row.optString("domain", ""))) {
            return true;
        }
        JSONObject payload = row.optJSONObject("payload");
        if (payload != null) {
            if (containsWalletToken(payload.optString("kind", ""))
                || containsWalletToken(payload.optString("action", ""))
                || containsWalletToken(payload.optString("domain", ""))
                || payload.has("walletId")
                || payload.has("asset") && payload.has("amount") && payload.has("recipient")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns a {@link AlphaHeadlessDeviceActionClient.TrackedProposalReviewer} that registers
     * server-backed {@code device-proposal:*} review cards in {@link #activeReviews} so subsequent
     * turns include them in {@code metadata.pendingReviews} and {@code DECIDE_PENDING_REVIEW} can
     * approve or decline them by chat/voice.
     */
    public AlphaHeadlessDeviceActionClient.TrackedProposalReviewer trackedProposalReviewer(ReviewPresenter presenter) {
        if (presenter == null) {
            return (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                if (choose != null) choose.accept(null);
            };
        }
        return (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
            if (!enabled || closed.get() || !isValidReviewId(reviewId) || !ALLOWED_PENDING_REVIEW_KINDS.contains(kind)) {
                presenter.showReview(reviewId, kind, title, detail, approveLabel, cancelLabel, choose);
                return;
            }
            String cleanTitle = cleanSingleLine(title, MAX_TITLE_CHARS);
            if (cleanTitle.isEmpty()) {
                presenter.showReview(reviewId, kind, title, detail, approveLabel, cancelLabel, choose);
                return;
            }
            String cleanDetail = cleanMultiLine(detail);
            ActiveReviewEntry entry = new ActiveReviewEntry(
                reviewId,
                kind,
                reviewId,
                cleanTitle,
                cleanDetail,
                approved -> {
                    if (choose != null) choose.accept(approved);
                },
                () -> {
                    if (choose != null) choose.accept(null);
                }
            );
            if (!registerAndPresent(entry, approveLabel, cancelLabel, presenter) && choose != null) {
                choose.accept(null);
            }
        };
    }

    /** Removes a locally tracked review card dismissed outside a decision without approving/declining it. */
    public void unregisterTrackedReview(String reviewId) {
        if (reviewId == null || reviewId.isBlank()) return;
        ActiveReviewEntry removed;
        synchronized (activeReviews) {
            removed = activeReviews.remove(reviewId);
        }
        if (removed != null) {
            removed.dismissWithoutDecision();
        }
    }

    /** Clears locally tracked active cards without approving or declining backend proposals. */
    public void clearLocalTracking() {
        List<ActiveReviewEntry> cleared;
        synchronized (activeReviews) {
            cleared = new ArrayList<>(activeReviews.values());
            activeReviews.clear();
        }
        seenEmailDraftKeys.clear();
        recentlyDecidedKeys.clear();
        for (ActiveReviewEntry entry : cleared) {
            if (entry.dismissWithoutDecision() && entry.presenter != null) {
                entry.presenter.dismissReview(entry.reviewId);
            }
        }
    }

    /** Shuts down the coordinator worker executor cleanly. */
    public void close() {
        if (closed.compareAndSet(false, true)) {
            clearLocalTracking();
            executor.shutdownNow();
        }
    }

    private boolean awaitsDecision(ApprovalItem item) {
        synchronized (activeReviews) {
            ActiveReviewEntry shown = activeReviews.get(item.reviewId());
            return shown != null && !shown.settled.get() && shown.revisionKey.equals(item.revision()) && shown.presenter.isCurrent();
        }
    }

    private boolean registerAndPresent(
        ActiveReviewEntry entry,
        String approveLabel,
        String cancelLabel,
        ReviewPresenter presenter
    ) {
        ActiveReviewEntry existing;
        synchronized (activeReviews) {
            existing = activeReviews.get(entry.reviewId);
        }
        if (existing != null && !existing.settled.get() && existing.revisionKey.equals(entry.revisionKey)
            && existing.presenter.isCurrent()) return false;
        if (!presenter.mayOffer()) return false;
        synchronized (activeReviews) {
            if (closed.get() || activeReviews.get(entry.reviewId) != existing) return false;
            if (existing != null) {
                existing.dismissWithoutDecision();
                presenter.dismissReview(existing.reviewId);
            }
            entry.presenter = presenter;
            activeReviews.put(entry.reviewId, entry);
        }
        presenter.showReview(
            entry.reviewId,
            entry.kind,
            entry.title,
            entry.detail,
            approveLabel,
            cancelLabel,
            choice -> {
                synchronized (activeReviews) {
                    if (!activeReviews.remove(entry.reviewId, entry)) return;
                }
                if (choice == null) {
                    entry.dismissWithoutDecision();
                } else {
                    entry.settle(choice);
                }
            }
        );
        return true;
    }

    private void resolveApprovalAsync(Rpc rpc, ApprovalItem item, boolean approved, String revKey) {
        recentlyDecidedKeys.add(revKey);
        Runnable work = () -> {
            try {
                JSONObject body = new JSONObject()
                    .put("decision", approved ? "approve" : "reject")
                    .put("revision", item.revision());
                String path = ROUTE_APPROVALS_PREFIX + urlEncode(item.id()) + "/resolve";
                AgentChannel.Response resp = rpc.request(
                    "POST",
                    path,
                    body.toString().getBytes(StandardCharsets.UTF_8)
                ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (resp == null || resp.status() < 200 || resp.status() >= 300) {
                    recentlyDecidedKeys.remove(revKey);
                }
            } catch (Exception failed) {
                recentlyDecidedKeys.remove(revKey);
                warnQuietly("Resolving approval " + item.id() + " failed: " + failed.getMessage());
            }
        };
        submitResolution(work);
    }

    private void resolveSlackDraftAsync(
        Rpc rpc, SlackDraftItem draft, boolean approved, String revKey, ReviewPresenter presenter
    ) {
        recentlyDecidedKeys.add(revKey);
        Runnable work = () -> {
            try {
                String encodedId = urlEncode(draft.id());
                String path = ROUTE_SLACK_DRAFTS + "/" + encodedId + (approved ? "/approve" : "/decline");
                JSONObject body = new JSONObject();
                if (approved) {
                    body.put("revision", draft.revision());
                }
                AgentChannel.Response resp = rpc.request(
                    "POST",
                    path,
                    body.toString().getBytes(StandardCharsets.UTF_8)
                ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (resp == null || resp.status() < 200 || resp.status() >= 300) {
                    recentlyDecidedKeys.remove(revKey);
                }
                if (approved) showSendOutcome(presenter, draft.reviewId(), draft.title(), resp);
            } catch (Exception failed) {
                recentlyDecidedKeys.remove(revKey);
                warnQuietly("Resolving Slack draft " + draft.id() + " failed: " + failed.getMessage());
                if (approved) showSendOutcome(presenter, draft.reviewId(), draft.title(), null);
            }
        };
        submitResolution(work);
    }

    /** Tells the owner when what they approved was not sent, or could not be confirmed. */
    private static void showSendOutcome(ReviewPresenter presenter, String reviewId, String title, AgentChannel.Response reply) {
        String ended = "";
        if (reply != null && reply.status() >= 200 && reply.status() < 300) {
            try {
                JSONObject body = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
                ended = body.optString("phase", body.optString("told", ""));
            } catch (JSONException unreadable) {
                warnQuietly("The outcome of " + reviewId + " was unreadable");
            }
        } else if (reply != null && reply.status() >= 400 && reply.status() < 500) {
            ended = "Stale";
        }
        String done = reviewId.startsWith("signal:") && !isSignalSendTitle(title) ? "done" : "sent";
        switch (ended) {
            case "sent", "Delivered" -> {}
            case "not_sent", "NotDelivered" -> presenter.showOutcome(reviewId, title, "This was not " + done + ".");
            case "Stale" -> presenter.showOutcome(reviewId, title,
                "This changed or was already decided, so your approval did nothing. Check before trying again.");
            default -> presenter.showOutcome(reviewId, title,
                "Alpha couldn’t confirm this was " + done + ". Check before trying again.");
        }
    }

    private void resolveTelegramProposalAsync(
        Rpc rpc, TelegramProposalItem proposal, boolean approved, String revKey, ReviewPresenter presenter
    ) {
        recentlyDecidedKeys.add(revKey);
        Runnable work = () -> {
            try {
                JSONObject body = new JSONObject().put("id", proposal.id());
                if (approved) {
                    body.put("revision", proposal.revision());
                }
                String path = approved ? ROUTE_TELEGRAM_APPROVE : ROUTE_TELEGRAM_DECLINE;
                AgentChannel.Response resp = rpc.request(
                    "POST",
                    path,
                    body.toString().getBytes(StandardCharsets.UTF_8)
                ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (resp == null || resp.status() < 200 || resp.status() >= 300) {
                    recentlyDecidedKeys.remove(revKey);
                }
                if (approved) showSendOutcome(presenter, proposal.reviewId(), proposal.title(), resp);
            } catch (Exception failed) {
                recentlyDecidedKeys.remove(revKey);
                warnQuietly("Resolving Telegram proposal " + proposal.id() + " failed: " + failed.getMessage());
                if (approved) showSendOutcome(presenter, proposal.reviewId(), proposal.title(), null);
            }
        };
        submitResolution(work);
    }

    private void resolveSignalProposalAsync(
        Rpc rpc, SignalProposalItem proposal, boolean approved, String revKey, ReviewPresenter presenter
    ) {
        recentlyDecidedKeys.add(revKey);
        Runnable work = () -> {
            try {
                JSONObject body = new JSONObject().put("id", proposal.id());
                if (approved) {
                    body.put("revision", proposal.revision());
                }
                String path = approved ? ROUTE_SIGNAL_APPROVE : ROUTE_SIGNAL_DECLINE;
                AgentChannel.Response resp = rpc.request(
                    "POST",
                    path,
                    body.toString().getBytes(StandardCharsets.UTF_8)
                ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (resp == null || resp.status() < 200 || resp.status() >= 300) {
                    recentlyDecidedKeys.remove(revKey);
                }
                if (approved) showSendOutcome(presenter, proposal.reviewId(), proposal.title(), resp);
            } catch (Exception failed) {
                recentlyDecidedKeys.remove(revKey);
                warnQuietly("Resolving Signal proposal " + proposal.id() + " failed: " + failed.getMessage());
                if (approved) showSendOutcome(presenter, proposal.reviewId(), proposal.title(), null);
            }
        };
        submitResolution(work);
    }

    private void submitResolution(Runnable work) {
        if (closed.get()) return;
        try {
            executor.execute(work);
        } catch (RuntimeException rejected) {
            warnQuietly("Could not schedule review resolution: " + rejected.getMessage());
        }
    }

    private JSONObject fetchJson(Rpc rpc, String path) {
        try {
            AgentChannel.Response resp = rpc.request("GET", path, null).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (resp == null || resp.status() < 200 || resp.status() >= 300) {
                return null;
            }
            String text = new String(resp.body(), StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return null;
            return new JSONObject(text);
        } catch (Exception ignored) {
            return null;
        }
    }

    AlphaDriveReview driveReview(AgentChannel channel, String turn, String room, java.util.function.BooleanSupplier current, ReviewPresenter presenter) {
        if (!enabled || closed.get() || room.isBlank()) return null;
        return new AlphaDriveReview(turn, room, () -> !closed.get() && current.getAsBoolean(), (method, path, body) -> {
            synchronized (channel.policy()) {
                if (closed.get() || !current.getAsBoolean()) return CompletableFuture.completedFuture(null);
                return channel.request(CallerKind.NATIVE, method, path, body);
            }
        }, presenter);
    }

    private Rpc rpcForChannel(AgentChannel channel) {
        return (method, path, body) -> {
            CompletableFuture<AgentChannel.Response> future = new CompletableFuture<>();
            String reqId = UUID.randomUUID().toString();
            FailCode refused = channel.ask(
                CallerKind.RENDERER,
                channelOwner,
                reqId,
                method,
                path,
                false,
                body,
                Map.of(),
                new AgentChannel.Listener() {
                    @Override public void head(String id, long index, int status, Map<String, String> headers) {}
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

    private static boolean isCalendarChangeAction(String action) {
        return "schedule_event".equals(action)
            || "modify_event".equals(action)
            || "cancel_event".equals(action)
            || "respond_invitation".equals(action);
    }

    /** The calendar feed of the days around the event a change names, or around the one it creates. */
    private static String calendarFeedRoute(JSONObject payload) {
        JSONObject fields = payload.optJSONObject("change").optJSONObject("fields");
        String at = firstNonBlank(calendarText(payload, "targetStartAt"), calendarText(fields, "startAt"));
        try {
            LocalDate day = calendarDate(at);
            return "/api/calendar/feed?timeMin=" + urlEncode(day.minusDays(1) + "T00:00:00.000Z")
                + "&timeMax=" + urlEncode(day.plusDays(2) + "T00:00:00.000Z");
        } catch (DateTimeException undated) {
            return null;
        }
    }

    // spec/app/calendar/agent.md, "A card that leaves out a field its change would set can be declined, never approved"
    private static CalendarCard calendarCard(JSONObject payload, JSONObject feed) {
        JSONObject change = payload.optJSONObject("change");
        String action = change.optString("action", "");
        JSONObject fields = change.optJSONObject("fields");
        JSONObject target = change.optJSONObject("target");
        JSONObject source = target == null ? change.optJSONObject("source") : target.optJSONObject("source");
        JSONObject event = calendarEvent(feed, target, source);
        boolean creates = "schedule_event".equals(action);
        boolean modifies = "modify_event".equals(action);
        JSONObject shown = creates || modifies ? fields : event;
        String when = calendarWhen(shown);
        String eventTitle = cleanSingleLine(
            firstNonBlank(calendarText(shown, "title"), shown == null || shown == fields ? "" : "Untitled event"), Integer.MAX_VALUE);
        String prefix = switch (action) {
            case "schedule_event" -> "Create calendar event";
            case "modify_event" -> "Update calendar event";
            case "cancel_event" -> "Delete calendar event";
            default -> "Respond to calendar invite";
        };
        boolean whole = !eventTitle.isEmpty() && when != null && (creates || event != null)
            && names(change, CALENDAR_CHANGE_KEYS) && (fields == null || names(fields, CALENDAR_FIELD_KEYS));

        List<String> lines = new ArrayList<>();
        if (prefix.length() + 2 + eventTitle.length() > MAX_TITLE_CHARS) lines.add("Title: " + eventTitle);
        if (modifies && event != null) {
            lines.add("Now: " + calendarText(event, "title") + ", " + firstNonBlank(calendarWhen(event), calendarText(event, "startAt")));
        }
        String at = firstNonBlank(when, calendarText(fields, "startAt"), calendarText(payload, "targetStartAt"));
        if (!at.isEmpty()) lines.add("When: " + at);
        if (fields != null) {
            addCalendarText(lines, "Location", fields, event, "location");
            addCalendarText(lines, "Notes", fields, event, "description");
        }
        JSONArray attendees = fields == null ? null : fields.optJSONArray("attendees");
        if (attendees != null) {
            List<String> guests = new ArrayList<>();
            for (int index = 0; index < attendees.length(); index++) guests.add(attendees.optString(index));
            if (!guests.isEmpty() || modifies) lines.add("Guests: " + (guests.isEmpty() ? "none" : String.join(", ", guests)));
        }
        if (change.optBoolean("notifyAttendees", false)) {
            lines.add("Guests are told about this change.");
        } else if (attendees != null && attendees.length() > 0) {
            lines.add("No invitations are sent.");
        }
        if (!change.isNull("recurrence")) {
            String repeats = calendarRepeats(change.optJSONObject("recurrence"), calendarZone(fields));
            if (repeats == null) whole = false;
            else lines.add("Repeats: " + repeats);
        }
        if (target != null) {
            String scope = switch (change.optString("scope", "")) {
                case "instance" -> "Only this event";
                case "this_and_following" -> "This and every following event of the series";
                case "series" -> "Every event of the series";
                default -> "";
            };
            if (scope.isEmpty()) whole = false;
            else lines.add("Applies to: " + scope);
        }
        String response = calendarText(change, "response");
        if (!response.isEmpty()) lines.add("Response: " + response);
        String calendar = calendarName(feed, source);
        if (!calendar.isEmpty()) lines.add("Calendar: " + calendar);
        if (!whole) lines.add("Alpha can’t show this whole change, so it can only be declined.");
        String title = eventTitle.isEmpty() ? prefix : cleanSingleLine(prefix + ": " + eventTitle, MAX_TITLE_CHARS);
        return new CalendarCard(title, cleanMultiLine(String.join("\n", lines)), whole);
    }

    /** The one event of the feed a change names, on the calendar it names. */
    private static JSONObject calendarEvent(JSONObject feed, JSONObject target, JSONObject source) {
        JSONArray events = feed == null || target == null || source == null ? null : feed.optJSONArray("events");
        if (events == null) return null;
        String eventId = calendarText(target, "eventId");
        JSONObject found = null;
        for (int index = 0; index < events.length(); index++) {
            JSONObject event = events.optJSONObject(index);
            if (event == null || eventId.isEmpty() || !eventId.equals(calendarText(event, "id"))
                || !calendarText(source, "calendarId").equals(calendarText(event, "calendarId"))
                || (!event.isNull("grantId") && !calendarText(source, "grantId").equals(calendarText(event, "grantId")))) continue;
            if (found != null) return null;
            found = event;
        }
        return found;
    }

    private static String calendarName(JSONObject feed, JSONObject source) {
        String calendarId = calendarText(source, "calendarId");
        JSONArray sources = feed == null ? null : feed.optJSONArray("sources");
        for (int index = 0; sources != null && index < sources.length(); index++) {
            JSONObject listed = sources.optJSONObject(index);
            JSONObject key = listed == null ? null : listed.optJSONObject("key");
            if (calendarId.equals(calendarText(key, "calendarId"))) return firstNonBlank(calendarText(listed, "summary"), calendarId);
        }
        return calendarId;
    }

    private static void addCalendarText(List<String> lines, String label, JSONObject fields, JSONObject event, String key) {
        String value = calendarText(fields, key);
        if (!value.isEmpty()) {
            lines.add(label + ": " + value);
        } else if (!calendarText(event, key).isEmpty()) {
            lines.add(label + ": none");
        }
    }

    /** An event's days, or its times in its own time zone; null where it names no ordered span. */
    private static String calendarWhen(JSONObject event) {
        String startAt = calendarText(event, "startAt");
        String endAt = calendarText(event, "endAt");
        try {
            if (event != null && event.optBoolean("isAllDay", false)) {
                LocalDate first = calendarDate(startAt);
                LocalDate last = calendarDate(endAt).minusDays(1);
                if (last.isBefore(first)) return null;
                return CALENDAR_DATE.format(first) + (last.equals(first) ? "" : " to " + CALENDAR_DATE.format(last)) + ", all day";
            }
            ZoneId zone = calendarZone(event);
            ZonedDateTime start = OffsetDateTime.parse(startAt).atZoneSameInstant(zone);
            ZonedDateTime end = OffsetDateTime.parse(endAt).atZoneSameInstant(zone);
            if (end.isBefore(start)) return null;
            boolean sameDay = start.toLocalDate().equals(end.toLocalDate());
            return CALENDAR_DATE.format(start) + ", " + CALENDAR_TIME.format(start) + " to "
                + (sameDay ? "" : CALENDAR_DATE.format(end) + ", ") + CALENDAR_TIME.format(end) + " (" + zone.getId() + ")";
        } catch (DateTimeException undated) {
            return null;
        }
    }

    private static String calendarRepeats(JSONObject recurrence, ZoneId zone) {
        String repeats = switch (calendarText(recurrence, "rule")) {
            case "daily" -> "every day";
            case "weekdays" -> "every weekday";
            case "weekly" -> "every week";
            default -> null;
        };
        if (repeats == null || !names(recurrence, CALENDAR_RECURRENCE_KEYS)) return null;
        try {
            String until = calendarText(recurrence, "until");
            if (!until.isEmpty()) repeats += " until " + CALENDAR_DATE.format(OffsetDateTime.parse(until).atZoneSameInstant(zone));
            JSONArray excluded = recurrence.optJSONArray("excluded");
            for (int index = 0; excluded != null && index < excluded.length(); index++) {
                repeats += (index == 0 ? ", except " : "; ")
                    + CALENDAR_DATE.format(OffsetDateTime.parse(excluded.optString(index)).atZoneSameInstant(zone));
            }
            return repeats;
        } catch (DateTimeException undated) {
            return null;
        }
    }

    private static ZoneId calendarZone(JSONObject event) {
        try {
            return ZoneId.of(firstNonBlank(calendarText(event, "timeZone"), calendarText(event, "timezone")));
        } catch (DateTimeException unknown) {
            return ZoneId.systemDefault();
        }
    }

    private static LocalDate calendarDate(String value) {
        return LocalDate.parse(value.substring(0, Math.min(10, value.length())));
    }

    private static String calendarText(JSONObject record, String key) {
        return record == null || record.isNull(key) ? "" : record.optString(key, "").trim();
    }

    private static boolean names(JSONObject record, Set<String> known) {
        for (Iterator<String> keys = record.keys(); keys.hasNext();) {
            if (!known.contains(keys.next())) return false;
        }
        return true;
    }

    private static String buildEmailReviewDetail(
        List<String> resolvedAddresses,
        List<String> unaddressed,
        String subject,
        String body
    ) {
        List<String> parts = new ArrayList<>();
        if (!resolvedAddresses.isEmpty()) {
            parts.add("To: " + String.join(", ", resolvedAddresses));
        }
        if (!unaddressed.isEmpty()) {
            parts.add("No single email in Contacts for: " + String.join(", ", unaddressed));
        }
        if (subject != null && !subject.isBlank()) {
            parts.add("Subject: " + subject.trim());
        }
        if (body != null && !body.isBlank()) {
            parts.add(body.trim());
        }
        return cleanMultiLine(String.join("\n", parts));
    }

    private static List<String> parseStringList(JSONArray arr, boolean requireEmailAt) {
        if (arr == null || arr.length() == 0) return List.of();
        List<String> out = new ArrayList<>();
        for (int index = 0; index < arr.length() && out.size() < MAX_RECIPIENTS; index++) {
            String item = cleanSingleLine(arr.optString(index, ""), 254);
            if (item.isEmpty()) continue;
            if (requireEmailAt && !item.contains("@")) continue;
            if (!out.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    private static boolean containsWalletToken(String raw) {
        return raw != null && !raw.isBlank() && WALLET_BLOCKED_PATTERN.matcher(raw).find();
    }

    private static boolean isExpired(String expiresAtIso, Instant now) {
        try {
            return !Instant.parse(expiresAtIso).isAfter(now);
        } catch (Exception unparseable) {
            return false;
        }
    }

    static String makeReviewId(String prefix, String rawToken) {
        if (prefix == null || rawToken == null) return null;
        String cleanPrefix = prefix.trim().toLowerCase(Locale.ROOT);
        String cleanToken = REVIEW_TOKEN_DISALLOWED.matcher(rawToken.trim()).replaceAll("_");
        if (cleanToken.length() > 200) {
            cleanToken = cleanToken.substring(0, 200);
        }
        String candidate = cleanPrefix + ":" + cleanToken;
        return isValidReviewId(candidate) ? candidate : null;
    }

    static boolean isValidReviewId(String reviewId) {
        return reviewId != null && REVIEW_ID_PATTERN.matcher(reviewId).matches();
    }

    private static String cleanSingleLine(String raw, int maxChars) {
        if (raw == null) return "";
        String cleaned = CONTROL_SINGLE_LINE.matcher(raw).replaceAll(" ").trim();
        return cleaned.length() <= maxChars ? cleaned : cleaned.substring(0, maxChars);
    }

    private static String cleanMultiLine(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replace("\r\n", "\n").replace('\r', '\n')
            .replace('\u2028', '\n').replace('\u2029', '\n');
        return CONTROL_MULTI_LINE.matcher(cleaned).replaceAll(" ").trim();
    }

    private static String cleanMultiLine(String raw, int maxChars) {
        String cleaned = cleanMultiLine(raw);
        return cleaned.length() <= maxChars ? cleaned : cleaned.substring(0, maxChars);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return "";
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String urlEncode(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static ResolvedEmailContact resolveAndroidEmailContact(Context appContext, String query) {
        if (appContext == null || query == null || query.isBlank()) return null;
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        return resolveAndroidEmailContact(appContext.getContentResolver(), query);
    }

    static ResolvedEmailContact resolveAndroidEmailContact(ContentResolver resolver, String query) {
        if (resolver == null || query == null || query.isBlank()) return null;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        // ContactsContract.CommonDataKinds.Email.DISPLAY_NAME shadows ContactsColumns.DISPLAY_NAME
        // and maps to "data4" (per-email RFC-2822 override, null on standard Android contacts).
        // Query ContactsContract.Contacts.DISPLAY_NAME_PRIMARY ("display_name") explicitly.
        String[] projection = new String[] {
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Email.ADDRESS
        };
        Map<String, String> exactMatches = new LinkedHashMap<>();
        Map<String, String> partialMatches = new LinkedHashMap<>();
        try (Cursor cursor = resolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            projection,
            null,
            null,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " ASC"
        )) {
            if (cursor == null) return null;
            int nameCol = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY);
            int emailCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS);
            int scanned = 0;
            while (cursor.moveToNext() && scanned < 2_000) {
                scanned++;
                String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                String email = emailCol >= 0 ? cursor.getString(emailCol) : null;
                if (name == null || email == null) continue;
                String trimmedEmail = email.trim();
                if (!trimmedEmail.contains("@")) continue;
                String trimmedName = name.trim();
                if (trimmedName.isEmpty()) continue;
                String lowerName = trimmedName.toLowerCase(Locale.ROOT);
                if (!lowerName.contains(needle)) continue;
                String key = trimmedEmail.toLowerCase(Locale.ROOT);
                if (lowerName.equals(needle) && exactMatches.size() < 8) {
                    exactMatches.putIfAbsent(key, trimmedName + "\0" + trimmedEmail);
                }
                if (partialMatches.size() < 8) {
                    partialMatches.putIfAbsent(key, trimmedName + "\0" + trimmedEmail);
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        Map<String, String> chosen = !exactMatches.isEmpty() ? exactMatches : partialMatches;
        if (chosen.isEmpty()) return null;
        String first = chosen.values().iterator().next();
        int split = first.indexOf('\0');
        String displayName = split > 0 ? first.substring(0, split) : query.trim();
        String address = split >= 0 ? first.substring(split + 1) : "";
        return new ResolvedEmailContact(displayName, address, chosen.size() > 1);
    }

    private static InboxComposeLauncher createAndroidInboxComposeLauncher(Context appContext) {
        return (to, cc, subject, body) -> {
            AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
            List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "inbox");
            AlphaHeadlessViewOpenHandler.LaunchExecutor launcher =
                AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext);
            String deepUri = buildInboxComposeUri(to, cc, subject, body);
            String payloadJson;
            try {
                JSONObject payload = new JSONObject().put("view", "Inbox");
                if (to != null && !to.isEmpty()) payload.put("to", String.join(", ", to));
                if (cc != null && !cc.isBlank()) payload.put("cc", cc.trim());
                if (subject != null && !subject.isBlank()) payload.put("subject", subject);
                if (body != null && !body.isBlank()) payload.put("body", body);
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
        };
    }

    private static void warnQuietly(String message) {
        try {
            Log.w(TAG, message);
        } catch (RuntimeException ignored) {
        }
    }
}
