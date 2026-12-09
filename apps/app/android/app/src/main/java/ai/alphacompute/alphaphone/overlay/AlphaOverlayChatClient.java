package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCoreSpeechHost;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.SpokenDomainNormalizer;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlBridgeClient;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.Display;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * In-process chat, voice, screen-context, and device-control client for the native floating Ask Alpha UI.
 * Routes turns directly over {@link AgentService#channel()} (serving both local Gemma 4 and Cloud LLM),
 * reuses headless {@link AlphaCoreSpeechHost} honoring independent {@code alpha.voiceMode}, and attaches
 * policy-gated screen context and optional {@code mmproj} vision descriptions.
 */
public final class AlphaOverlayChatClient implements AutoCloseable {
    private static final String TAG = "AlphaOverlayChat";
    private static final String KEY_VOICE_MODE = "alpha.voiceMode";
    private static final String VOICE_CAPTURE_PLUGIN = "AlphaVoiceCloud";
    private static final String VOICE_TRANSCRIBE_METHOD = "transcribeLocalRecording";
    private static final int MAX_LOCAL_TTS_CHARS = 500;
    private static final long CONTROL_TIMEOUT_MS = 10_000L;
    private static final long CHAT_TIMEOUT_MS = 180_000L;
    private static final long AGENT_READY_TIMEOUT_MS = 15_000L;
    private static final long AGENT_READY_POLL_MS = 200L;
    private static final String TURN_FAILED = "Alpha could not complete that turn.";
    static final String NO_AI_PROVIDER_ERROR =
        "No AI engine configured. Sign in to Alpha Cloud or add an API key in Alpha Settings.";
    static final String AUTH_REQUIRED_ERROR =
        "AI authentication required. Sign in to Alpha Cloud or check your API key in Alpha Settings.";
    static final String OUT_OF_CREDITS_ERROR =
        "Out of Alpha Cloud credits or plan allowance. Manage your plan or switch AI engines in Alpha Settings.";
    static final String PROVIDER_ISSUE_ERROR =
        "The AI provider could not reply right now. Try again, or check your AI engine in Alpha Settings.";
    static final String RATE_LIMIT_ERROR =
        "Too many requests right now. Wait a moment and try again.";
    static final String TURN_TIMEOUT_ERROR =
        "Alpha timed out waiting for a reply. Try again.";
    static final String MISSING_CAPABILITY_ERROR =
        "The current AI engine does not support this request. Check your AI engine in Alpha Settings.";
    static final String TURN_ABORTED_ERROR =
        "Reply stopped before finishing.";
    static final String AGENT_STARTING_UP = "Alpha is still starting up -- try again in a moment.";
    private static final String REACH_FAILED = "Could not reach Alpha right now.";
    private static final int MAX_CONTEXT_NODES = 24;
    private static final int MAX_CONTROL_OPS = 12;
    private static final long DEFAULT_LEASE_MS = 180_000L;
    private static final int MAX_SCREEN_REQUEST_UNITS = 4_500;
    private static final Pattern NAMED_SCREEN_REQUEST = Pattern.compile(
        "(?i:press|tap|click) \\S.{0,119}|(?i:fill) \\S.{0,119}? (?i:with) \\S.*"
    );
    private static final String SCREEN_UNAVAILABLE = "I couldn’t see the active app screen. Reopen Ask Alpha and try again.";
    private static final Pattern AOSP_HOME_REQUEST = Pattern.compile("(?i:(?:press|tap|click) Apps list|fill Search apps with \\S.*)");
    private static final Pattern SCREEN_REQUEST_BREAK = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final Pattern CHAT_PHRASE_PREFIX = Pattern.compile("^(?i:press release|tap into|fill me in)\\b");

    @FunctionalInterface
    interface SpeechDispatch {
        boolean dispatch(
            String pluginName,
            String methodName,
            String callId,
            JSONObject options,
            java.util.function.Consumer<JSONObject> resolve,
            java.util.function.BiConsumer<String, String> reject
        );
    }

    @FunctionalInterface
    interface NotesReader {
        void read(Consumer<AlphaNativeScreen.Description> reply);
    }

    record CoreScreenAccess(BooleanSupplier current, BooleanSupplier admittedOwnedApp, BooleanSupplier unsupportedAospHome,
        Consumer<AlphaCoreScreenTurn> run, Supplier<Runnable> yieldFocus) {}

    private enum VoiceScope { SHEET, AMBIENT }

    private static final class VoiceCapture {
        final VoiceScope scope;
        final Consumer<String> deliver;
        String recordingId = "";
        String transcriptionId;
        boolean recording = true;

        VoiceCapture(VoiceScope scope, Consumer<String> deliver) {
            this.scope = scope;
            this.deliver = deliver;
        }
    }

    /** Structured live tool-step state emitted by the resident agent before reply text streams. */
    public record StepSummary(String label, String status) {}

    /** Callback receiving streamed assistant replies, live step progress, microphone state, and control state updates. */
    public interface Listener {
        void onAssistantDelta(String accumulatedText);
        default void onAssistantProgress(String label, List<StepSummary> steps) {}
        void onAssistantDone(String finalText, boolean spoken);
        void onAssistantError(String message);
        void onVoiceState(boolean listening, String statusText);
        default void onVoicePlaybackState(boolean speaking) {}
        default void onVoicePausedChanged(boolean paused) {}
        default void onVoicePartialTranscript(String partial) {}
        default void onVoiceTranscript(String transcript) {}
        default void onVoiceLevelChanged(float normalizedLevel) {}
        void onLeaseRequested(String packageName, String appLabel);
        void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps);
        default void onScreenReview(String title, String detail, Consumer<Boolean> choose) { choose.accept(false); }
        default void onProposalReview(
            String title,
            String detail,
            String approveLabel,
            String cancelLabel,
            Consumer<Boolean> choose
        ) {
            choose.accept(null);
        }
        default void onTrackedProposalReview(
            String reviewId,
            String kind,
            String title,
            String detail,
            String approveLabel,
            String cancelLabel,
            Consumer<Boolean> choose
        ) {
            onProposalReview(title, detail, approveLabel, cancelLabel, choose);
        }
        default void dismissTrackedProposalReview(String reviewId) {}
    }

    /** Structured non-sensitive Browser page snapshot captured for Turn 4 {@code metadata.browserPage}. */
    public record BrowserPageSnapshot(
        String tabId,
        String revision,
        String url,
        String title,
        long capturedAt,
        String text,
        boolean truncated
    ) {}

    /** Policy-gated screen context captured before expanding the Ask Alpha sheet. */
    public static final class ScreenSnapshot {
        public final String packageName;
        public final String appLabel;
        public final String webUri;
        public final boolean protectedScreen;
        public final boolean blockedTarget;
        public final String summary;
        public final int readableNodes;
        public final boolean ownedDirectActionApp;
        public final BrowserPageSnapshot browserPage;
        final String visibleText;

        ScreenSnapshot(
            String packageName,
            String appLabel,
            String webUri,
            boolean protectedScreen,
            boolean blockedTarget,
            String summary,
            int readableNodes
        ) {
            this(packageName, appLabel, webUri, protectedScreen, blockedTarget, summary, readableNodes, false, null, "");
        }

        ScreenSnapshot(
            String packageName,
            String appLabel,
            String webUri,
            boolean protectedScreen,
            boolean blockedTarget,
            String summary,
            int readableNodes,
            boolean ownedDirectActionApp
        ) {
            this(packageName, appLabel, webUri, protectedScreen, blockedTarget, summary, readableNodes, ownedDirectActionApp, null, "");
        }

        ScreenSnapshot(
            String packageName,
            String appLabel,
            String webUri,
            boolean protectedScreen,
            boolean blockedTarget,
            String summary,
            int readableNodes,
            boolean ownedDirectActionApp,
            BrowserPageSnapshot browserPage,
            String visibleText
        ) {
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.webUri = webUri;
            this.protectedScreen = protectedScreen;
            this.blockedTarget = blockedTarget;
            this.summary = summary;
            this.readableNodes = readableNodes;
            this.ownedDirectActionApp = ownedDirectActionApp;
            this.browserPage = browserPage;
            this.visibleText = visibleText == null ? "" : visibleText;
        }

        public boolean canShare() {
            return !protectedScreen && !blockedTarget && !packageName.isEmpty();
        }
    }

    private enum StreamTurnResult { SETTLED, NOT_READY }

    private final Context appContext;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaOverlayChatWorker");
        thread.setDaemon(true);
        return thread;
    });
    private final AlphaControlBridgeClient bridgeClient;
    private final AtomicReference<AgentChannel.Call> activeCall = new AtomicReference<>();
    private final AtomicReference<AlphaCoreScreenTurn> activeCoreTurn = new AtomicReference<>();
    private final AtomicReference<CountDownLatch> activeReadyLatch = new AtomicReference<>();
    private final AtomicReference<String> latestSpeechRequest = new AtomicReference<>();
    private final AtomicLong activeTurnGeneration = new AtomicLong();
    private final AtomicBoolean voicePaused = new AtomicBoolean(false);
    private VoiceScope lastVoiceScope = VoiceScope.SHEET;
    private Consumer<String> lastVoiceDeliver;
    private final AtomicBoolean speaking = new AtomicBoolean(false);
    private final AtomicBoolean speakerMuted = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object speechLock = new Object();
    private final Handler voiceHandler = new Handler(Looper.getMainLooper());

    private static final int MAX_SCREEN_JPEG_BYTES = 1_500_000;
    private static final int MAX_BROWSER_PAGE_URL_CHARS = 2_048;
    private static final int MAX_BROWSER_PAGE_TITLE_CHARS = 300;
    private static final int MAX_BROWSER_PAGE_TEXT_CHARS = 6_000;
    private static final int MAX_BROWSER_A11Y_TEXT_CHARS = 4_000;
    private static final Pattern BROWSER_TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:@=+-]{0,255}$");
    private static final String NATIVE_BROWSER_PACKAGE = "ai.alphacompute.native.browser";
    private static final String LEGACY_BROWSER_PACKAGE = "ai.alphacompute.browser";

    private volatile SpeechDispatch speechDispatchOverride;
    private final Supplier<AlphaAccessibilityService.CapturedObservation> screenObservation;
    private final Supplier<byte[]> screenJpeg;
    private volatile BooleanSupplier askBeforeActingSupplier;
    private volatile Supplier<AgentChannel> channelSupplier = AgentService::channel;
    private volatile Runnable ensureAgentStarted;
    private volatile Function<Runnable, AutoCloseable> readySubscriber = AlphaAgentService::onReady;
    private volatile long agentReadyTimeoutMs = AGENT_READY_TIMEOUT_MS;
    private volatile long agentReadyPollMs = AGENT_READY_POLL_MS;
    private volatile AlphaHeadlessDeviceActionClient deviceActionClient;
    private volatile AlphaHeadlessReviewCoordinator reviewCoordinator;
    private final AlphaVoiceNoiseGate.LevelBargeInGuard bargeInGuard = new AlphaVoiceNoiseGate.LevelBargeInGuard();
    private AlphaCoreSpeechHost speechHost;
    private volatile String conversationId = "";
    private volatile String conversationRoom = "";
    private volatile VoiceCapture voiceCapture;
    private volatile String pendingForkContext = "";
    private volatile String activeRecordingId = "";
    private volatile String foregroundAppMode = "standard";
    private volatile float lastAdjustedVoiceLevel = 0f;
    private final String headlessViewClientId = AlphaHeadlessViewOpenHandler.newClientId();

    public AlphaOverlayChatClient(Context context, Listener listener) {
        this(context, listener, null, null, null);
    }

    AlphaOverlayChatClient(Context context, Listener listener, SpeechDispatch speechDispatchOverride) {
        this(context, listener, speechDispatchOverride, null, null);
    }

    AlphaOverlayChatClient(
        Context context,
        Listener listener,
        SpeechDispatch speechDispatchOverride,
        Supplier<AlphaAccessibilityService.CapturedObservation> screenObservation,
        Supplier<byte[]> screenJpeg
    ) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
        this.bridgeClient = new AlphaControlBridgeClient(this.appContext);
        this.speechDispatchOverride = speechDispatchOverride;
        this.screenObservation = screenObservation != null ? screenObservation : () -> {
            AlphaAccessibilityService active = AlphaAccessibilityService.live();
            return active != null ? active.captureScreenTarget() : null;
        };
        this.screenJpeg = screenJpeg != null ? screenJpeg : this::captureScreenJpeg;
        this.askBeforeActingSupplier = this::queryAskBeforeActingEnabled;
        this.ensureAgentStarted = () -> AlphaVoiceInteractionService.ensureResidentAgentStarted(this.appContext);
        this.deviceActionClient = new AlphaHeadlessDeviceActionClient(this.appContext);
        this.reviewCoordinator = new AlphaHeadlessReviewCoordinator(this.appContext);
    }

    void setDeviceActionClientForTest(AlphaHeadlessDeviceActionClient client) {
        AlphaHeadlessDeviceActionClient previous = this.deviceActionClient;
        this.deviceActionClient = client;
        if (previous != null && previous != client) {
            previous.close();
        }
    }

    void setReviewCoordinatorForTest(AlphaHeadlessReviewCoordinator coordinator) {
        AlphaHeadlessReviewCoordinator previous = this.reviewCoordinator;
        this.reviewCoordinator = coordinator;
        if (previous != null && previous != coordinator) {
            previous.close();
        }
    }

    void setAskBeforeActingSupplierForTest(BooleanSupplier supplier) {
        this.askBeforeActingSupplier = supplier != null ? supplier : this::queryAskBeforeActingEnabled;
    }

    AlphaHeadlessReviewCoordinator reviewCoordinator() {
        return reviewCoordinator;
    }

    private AlphaHeadlessReviewCoordinator.ReviewPresenter reviewPresenter() {
        return new AlphaHeadlessReviewCoordinator.ReviewPresenter() {
            @Override public void showReview(
                String reviewId,
                String kind,
                String title,
                String detail,
                String approveLabel,
                String cancelLabel,
                Consumer<Boolean> choose
            ) {
                listener.onTrackedProposalReview(reviewId, kind, title, detail, approveLabel, cancelLabel, choose);
            }

            @Override public void dismissReview(String reviewId) {
                listener.dismissTrackedProposalReview(reviewId);
            }
        };
    }

    void setSpeechDispatchForTest(SpeechDispatch speechDispatchOverride) {
        this.speechDispatchOverride = speechDispatchOverride;
    }

    void configureAgentForTest(
        Supplier<AgentChannel> channelSupplier,
        Runnable ensureAgentStarted,
        Function<Runnable, AutoCloseable> readySubscriber,
        long readyTimeoutMs,
        long readyPollMs
    ) {
        this.channelSupplier = channelSupplier != null ? channelSupplier : AgentService::channel;
        this.ensureAgentStarted = ensureAgentStarted != null
            ? ensureAgentStarted
            : () -> AlphaVoiceInteractionService.ensureResidentAgentStarted(this.appContext);
        this.readySubscriber = readySubscriber != null ? readySubscriber : AlphaAgentService::onReady;
        this.agentReadyTimeoutMs = Math.max(1L, readyTimeoutMs);
        this.agentReadyPollMs = Math.max(1L, readyPollMs);
    }

    /** Captures a policy-gated snapshot of the underlying application before sheet expansion. */
    public ScreenSnapshot captureUnderlyingScreen() {
        String activeContextJson = AlphaContextRegistryService.currentActiveContextJson();
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) {
            return applyActiveContext(new ScreenSnapshot("", "", null, false, false, "", 0), activeContextJson);
        }
        String previousPackage = service.currentForegroundPackage();
        AlphaAccessibilityService.CapturedObservation obs = service.captureObservation(false, 40);
        if (obs == null) {
            String cleanPrev = previousPackage == null ? "" : previousPackage.trim();
            return snapshotFromFallbackPackage(cleanPrev, resolveAppLabel(cleanPrev), activeContextJson);
        }
        String pkg = obs.packageName == null ? "" : obs.packageName.trim();
        return snapshotFromObservation(
            pkg,
            resolveAppLabel(pkg),
            obs.activityName,
            obs.protection,
            obs.webUri,
            obs.nodes,
            activeContextJson
        );
    }

    static ScreenSnapshot snapshotFromFallbackPackage(
        String previousPackage,
        String appLabel,
        String activeContextJson
    ) {
        if (previousPackage == null || previousPackage.isBlank()) {
            return new ScreenSnapshot("", "", null, false, false, "", 0);
        }
        String cleanPrev = previousPackage.trim();
        boolean owned = AlphaNativeScreen.isOwnedScreenPackage(cleanPrev);
        if (AlphaControlPolicy.isBlockedTarget(cleanPrev, "")) {
            return new ScreenSnapshot(cleanPrev, appLabel, null, false, true, "", 0, owned);
        }
        if (owned) {
            return new ScreenSnapshot(cleanPrev, appLabel, null, false, false, "", 0, true);
        }
        ScreenSnapshot fallbackBase = new ScreenSnapshot(cleanPrev, appLabel, null, false, false, "", 0);
        return applyActiveContext(fallbackBase, activeContextJson);
    }

    static ScreenSnapshot snapshotFromObservation(
        String packageName,
        String appLabel,
        String activityName,
        AlphaControlPolicy.ScreenProtection protection,
        String webUri,
        List<AlphaAccessibilityService.SerializedNode> nodes,
        String activeContextJson
    ) {
        String pkg = packageName == null ? "" : packageName.trim();
        boolean protectedScreen = protection != AlphaControlPolicy.ScreenProtection.ScreenClear;
        boolean blocked = pkg.isEmpty() || AlphaControlPolicy.isBlockedTarget(pkg, activityName);
        boolean owned = AlphaNativeScreen.isOwnedScreenPackage(pkg);
        if (protectedScreen || blocked) {
            return new ScreenSnapshot(pkg, appLabel, null, protectedScreen, blocked, "", 0, owned);
        }
        if (owned) {
            return new ScreenSnapshot(pkg, appLabel, null, false, false, "", 0, true);
        }
        StringBuilder summary = new StringBuilder();
        summary.append("App: ").append(appLabel).append(" (").append(pkg).append(")");
        if (webUri != null && !webUri.isBlank()) {
            summary.append("\nURL: ").append(webUri.trim());
        }
        int readable = 0;
        StringBuilder fullVisible = new StringBuilder();
        boolean collectBrowserText = isBrowserAppPackage(pkg);
        if (nodes != null && !nodes.isEmpty()) {
            StringBuilder items = new StringBuilder();
            for (AlphaAccessibilityService.SerializedNode node : nodes) {
                if (node == null || node.sensitive) continue;
                String text = firstNonBlank(node.text, node.contentDescription, node.hintText);
                if (text.isEmpty()) continue;
                if (collectBrowserText && fullVisible.length() < MAX_BROWSER_A11Y_TEXT_CHARS) {
                    if (fullVisible.length() > 0) fullVisible.append('\n');
                    fullVisible.append(text.trim());
                }
                if (readable < MAX_CONTEXT_NODES) {
                    if (readable > 0) items.append(" | ");
                    items.append(truncate(text, 64));
                    readable++;
                }
            }
            if (readable > 0) {
                summary.append("\nVisible on screen: ").append(items);
            }
        }
        String visibleText = fullVisible.length() == 0
            ? ""
            : truncate(fullVisible.toString(), MAX_BROWSER_A11Y_TEXT_CHARS);
        ScreenSnapshot base = new ScreenSnapshot(
            pkg,
            appLabel,
            webUri,
            false,
            false,
            summary.toString(),
            readable,
            false,
            null,
            visibleText
        );
        return applyActiveContext(base, activeContextJson);
    }

    static boolean isBrowserAppPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        String clean = packageName.trim();
        return NATIVE_BROWSER_PACKAGE.equals(clean)
            || LEGACY_BROWSER_PACKAGE.equals(clean)
            || AlphaControlPolicy.isBrowserPackage(clean);
    }

    static ScreenSnapshot applyActiveContext(ScreenSnapshot base, String activeContextJson) {
        if (activeContextJson == null || activeContextJson.isBlank()) {
            return base;
        }
        if (base != null && (base.protectedScreen || base.blockedTarget)) {
            return base;
        }
        try {
            JSONObject root = new JSONObject(activeContextJson);
            String ctxPkg = root.optString("packageName", "").trim();
            if (ctxPkg.isEmpty()) return base;
            if (AlphaNativeScreen.isOwnedScreenPackage(ctxPkg)
                || AlphaControlPolicy.isBlockedTarget(ctxPkg, "")) {
                return base;
            }
            boolean baseEmpty = base == null || base.packageName == null || base.packageName.isEmpty();
            if (!baseEmpty && !ctxPkg.equals(base.packageName)) {
                return base;
            }
            JSONObject snapshot = root.optJSONObject("snapshot");
            JSONObject meta = snapshot == null
                ? null
                : (snapshot.optJSONObject("meta") != null
                    ? snapshot.optJSONObject("meta")
                    : snapshot.optJSONObject("metadata"));
            String route = root.optString("route", "").trim();
            boolean ctxSensitive = root.optBoolean("sensitive", false)
                || (snapshot != null && snapshot.optBoolean("sensitive", false))
                || (meta != null && "true".equalsIgnoreCase(meta.optString("private", "")))
                || "/browser/private".equals(route);
            String appLabel = baseEmpty ? fallbackAppLabelFromPackage(ctxPkg, root.optString("view", "")) : base.appLabel;
            if (ctxSensitive) {
                return new ScreenSnapshot(ctxPkg, appLabel, null, true, false, "", 0, false, null, "");
            }
            JSONObject browserPageJson = snapshot == null ? null : snapshot.optJSONObject("browserPage");
            BrowserPageSnapshot parsedPage = isBrowserAppPackage(ctxPkg)
                ? parseBrowserPageSnapshot(browserPageJson, root, snapshot, meta)
                : null;
            String ctxUrl = extractValidWebUrl(firstNonBlank(
                parsedPage == null ? "" : parsedPage.url(),
                meta == null ? "" : meta.optString("url", ""),
                meta == null ? "" : meta.optString("webUri", "")
            ));
            String resolvedUri = (ctxUrl != null && !ctxUrl.isEmpty())
                ? ctxUrl
                : (base != null && base.webUri != null && !base.webUri.isBlank() ? base.webUri.trim() : null);
            String pageSummary = snapshot == null ? "" : snapshot.optString("summary", "").trim();
            String pageTitle = parsedPage != null && !parsedPage.title().isEmpty()
                ? parsedPage.title()
                : (meta == null ? "" : meta.optString("title", "").trim());
            String host = meta == null ? "" : meta.optString("host", "").trim();
            StringBuilder summary = new StringBuilder();
            if (base != null && base.summary != null && !base.summary.isBlank()) {
                summary.append(base.summary);
            } else {
                summary.append("App: ").append(appLabel).append(" (").append(ctxPkg).append(")");
            }
            String headline = firstNonBlank(pageTitle, pageSummary);
            if (!headline.isEmpty() && !summary.toString().contains(headline)) {
                summary.append("\nPage: ").append(truncate(headline, 160));
            }
            if (!host.isEmpty() && !summary.toString().contains(host)) {
                summary.append("\nHost: ").append(truncate(host, 96));
            }
            if (resolvedUri != null && !resolvedUri.isEmpty() && !summary.toString().contains(resolvedUri)) {
                summary.append("\nURL: ").append(resolvedUri);
            }
            int readable = base == null ? 0 : base.readableNodes;
            boolean hasPageText = parsedPage != null && !parsedPage.text().isBlank();
            if (readable == 0 && (!headline.isEmpty() || hasPageText || (resolvedUri != null && !resolvedUri.isEmpty()))) {
                readable = 1;
            }
            String visibleText = base == null ? "" : base.visibleText;
            return new ScreenSnapshot(
                ctxPkg,
                appLabel,
                resolvedUri,
                false,
                false,
                summary.toString(),
                readable,
                false,
                parsedPage,
                visibleText
            );
        } catch (JSONException ignored) {
            return base;
        }
    }

    private static BrowserPageSnapshot parseBrowserPageSnapshot(
        JSONObject browserPageJson,
        JSONObject root,
        JSONObject snapshot,
        JSONObject meta
    ) {
        if (browserPageJson == null) return null;
        String rawUrl = extractValidWebUrl(browserPageJson.optString("url", ""));
        if (rawUrl == null) return null;
        String tabId = sanitizeBrowserToken(
            firstNonBlank(
                browserPageJson.optString("tabId", ""),
                snapshot == null ? "" : snapshot.optString("focusedEntityId", "")
            ),
            "tab-1"
        );
        String revision = sanitizeBrowserToken(browserPageJson.optString("revision", ""), "1");
        String title = sanitizePlainLine(
            firstNonBlank(
                browserPageJson.optString("title", ""),
                meta == null ? "" : meta.optString("title", ""),
                snapshot == null ? "" : snapshot.optString("summary", "")
            ),
            MAX_BROWSER_PAGE_TITLE_CHARS
        );
        long capturedAt = browserPageJson.optLong("capturedAt", root == null ? 0L : root.optLong("updatedAtMs", 0L));
        if (capturedAt < 0L) capturedAt = 0L;
        String rawText = browserPageJson.optString("text", "");
        SanitizedLines sanitized = sanitizePlainLines(rawText, MAX_BROWSER_PAGE_TEXT_CHARS);
        boolean truncated = browserPageJson.optBoolean("truncated", false) || sanitized.truncated();
        return new BrowserPageSnapshot(tabId, revision, rawUrl, title, capturedAt, sanitized.text(), truncated);
    }

    private record SanitizedLines(String text, boolean truncated) {}

    /** Normalizes an HTTPS web address to canonical WHATWG {@code URL.parse(v).href} form accepted by {@code agent.mjs}. */
    static String canonicalHttpsBrowserPageUrl(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 8_192) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7F) return null;
        }
        try {
            URI uri = new URI(trimmed);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
            String host = uri.getHost();
            String rawAuthority = uri.getRawAuthority();
            if (host == null || host.isBlank() || rawAuthority == null || rawAuthority.isBlank()) return null;
            if (uri.getRawUserInfo() != null || rawAuthority.indexOf('@') >= 0) return null;
            int port = uri.getPort();
            String lowerHost = host.toLowerCase(Locale.ROOT);
            String canonicalAuthority = (port > 0 && port != 443) ? (lowerHost + ":" + port) : lowerHost;
            String rawPath = uri.getRawPath();
            String canonicalPath = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
            StringBuilder out = new StringBuilder("https://")
                .append(canonicalAuthority)
                .append(canonicalPath);
            if (uri.getRawQuery() != null) {
                out.append('?').append(uri.getRawQuery());
            }
            String result = out.toString();
            if (result.length() > MAX_BROWSER_PAGE_URL_CHARS || result.indexOf('#') >= 0) {
                return null;
            }
            return result;
        } catch (Exception malformed) {
            return null;
        }
    }

    private static String sanitizeBrowserToken(String raw, String fallback) {
        if (raw != null) {
            String trimmed = raw.trim();
            if (BROWSER_TOKEN_PATTERN.matcher(trimmed).matches()) {
                return trimmed;
            }
            String cleaned = trimmed.replaceAll("[^A-Za-z0-9._:@=+-]", "");
            if (!cleaned.isEmpty() && Character.isLetterOrDigit(cleaned.charAt(0))) {
                return truncate(cleaned, 256);
            }
        }
        return fallback;
    }

    private static int parseObservationRevision(String revision) {
        if (revision == null || revision.isBlank()) return 1;
        try {
            long parsed = Long.parseLong(revision.trim());
            if (parsed >= 1L && parsed <= Integer.MAX_VALUE) {
                return (int) parsed;
            }
        } catch (NumberFormatException ignored) {
        }
        return 1;
    }

    private static String sanitizePlainLine(String value, int maxChars) {
        if (value == null || value.isEmpty()) return "";
        String line = value
            .replaceAll("[\\u0000-\\u001f\\u007f-\\u009f\\u2028\\u2029]", " ")
            .replaceAll("\\s+", " ")
            .trim();
        if (line.length() > maxChars) {
            line = line.substring(0, maxChars);
        }
        if (!line.isEmpty() && Character.isHighSurrogate(line.charAt(line.length() - 1))) {
            line = line.substring(0, line.length() - 1);
        }
        return line;
    }

    private static SanitizedLines sanitizePlainLines(String value, int maxChars) {
        if (value == null || value.isEmpty()) return new SanitizedLines("", false);
        String normalized = value.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder out = new StringBuilder(Math.min(normalized.length(), maxChars));
        boolean truncated = false;
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (ch == '\u2028' || ch == '\u2029') {
                ch = '\n';
            } else if ((ch < 0x20 && ch != '\t' && ch != '\n') || (ch >= 0x7F && ch <= 0x9F)) {
                continue;
            }
            if (out.length() >= maxChars) {
                truncated = true;
                break;
            }
            out.append(ch);
        }
        String text = out.toString().trim();
        if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) {
            text = text.substring(0, text.length() - 1);
        }
        return new SanitizedLines(text, truncated);
    }

    private static void attachBrowserPageMetadata(JSONObject metadata, ScreenSnapshot screen) throws JSONException {
        if (metadata == null || screen == null || screen.protectedScreen || screen.blockedTarget
            || !isBrowserAppPackage(screen.packageName)) {
            return;
        }
        BrowserPageSnapshot bp = screen.browserPage;
        String canonicalUrl;
        String tabId;
        String revStr;
        String title;
        long capturedAt;
        String text;
        boolean truncated;
        if (bp != null) {
            canonicalUrl = canonicalHttpsBrowserPageUrl(bp.url());
            if (canonicalUrl == null) return;
            tabId = sanitizeBrowserToken(bp.tabId(), "tab-1");
            revStr = sanitizeBrowserToken(bp.revision(), "1");
            title = sanitizePlainLine(bp.title(), MAX_BROWSER_PAGE_TITLE_CHARS);
            capturedAt = bp.capturedAt() > 0L ? bp.capturedAt() : System.currentTimeMillis();
            SanitizedLines cleaned = sanitizePlainLines(bp.text(), MAX_BROWSER_PAGE_TEXT_CHARS);
            text = cleaned.text();
            truncated = bp.truncated() || cleaned.truncated();
            if (text.isEmpty() && !screen.visibleText.isBlank()) {
                SanitizedLines fallbackLines = sanitizePlainLines(screen.visibleText, MAX_BROWSER_PAGE_TEXT_CHARS);
                text = fallbackLines.text();
                truncated = fallbackLines.truncated();
            }
        } else {
            canonicalUrl = canonicalHttpsBrowserPageUrl(screen.webUri);
            if (canonicalUrl == null || screen.visibleText.isBlank()) return;
            tabId = "tab-1";
            revStr = "1";
            title = sanitizePlainLine(screen.appLabel, MAX_BROWSER_PAGE_TITLE_CHARS);
            capturedAt = System.currentTimeMillis();
            SanitizedLines fallbackLines = sanitizePlainLines(screen.visibleText, MAX_BROWSER_PAGE_TEXT_CHARS);
            text = fallbackLines.text();
            truncated = fallbackLines.truncated();
            if (text.isEmpty()) return;
        }
        JSONObject selectedObject = new JSONObject()
            .put("kind", "browser-tab")
            .put("id", tabId)
            .put("revision", revStr);
        JSONObject observation = new JSONObject()
            .put("view", "browser")
            .put("revision", parseObservationRevision(revStr))
            .put("sensitive", false)
            .put("selectedObject", selectedObject);
        JSONObject browserPage = new JSONObject()
            .put("tabId", tabId)
            .put("revision", revStr)
            .put("url", canonicalUrl)
            .put("title", title)
            .put("capturedAt", capturedAt)
            .put("text", text)
            .put("truncated", truncated);
        metadata.put("observation", observation);
        metadata.put("browserPage", browserPage);
    }

    private static String extractValidWebUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim();
        if (clean.startsWith("https://") || clean.startsWith("http://")) {
            return clean;
        }
        return null;
    }

    private static String fallbackAppLabelFromPackage(String packageName, String view) {
        if (NATIVE_BROWSER_PACKAGE.equals(packageName) || LEGACY_BROWSER_PACKAGE.equals(packageName)) {
            return "Browser";
        }
        if (view != null && !view.isBlank()) {
            String trimmed = view.trim();
            return Character.toUpperCase(trimmed.charAt(0)) + trimmed.substring(1);
        }
        int dot = packageName.lastIndexOf('.');
        String tail = dot >= 0 && dot + 1 < packageName.length() ? packageName.substring(dot + 1) : packageName;
        return tail.isEmpty() ? "App" : Character.toUpperCase(tail.charAt(0)) + tail.substring(1);
    }

    /** Sends a prompt over the resident agent UDS stream, optionally enriching with screen context and vision. */
    void sendPrompt(String rawPrompt, ScreenSnapshot screen, boolean seeScreen, boolean speakReply, NotesReader notes,
        CoreScreenAccess coreScreen) {
        sendPrompt(rawPrompt, screen, seeScreen, speakReply, notes, coreScreen, List.of(), "");
    }

    /** Sends a prompt with optional user attachments and quoted message context over the resident agent stream. */
    void sendPrompt(
        String rawPrompt,
        ScreenSnapshot screen,
        boolean seeScreen,
        boolean speakReply,
        NotesReader notes,
        CoreScreenAccess coreScreen,
        List<AlphaOverlayAttachments.AttachmentItem> userAttachments,
        String quotedText
    ) {
        if (closed.get()) return;
        String prompt = rawPrompt == null ? "" : rawPrompt.trim();
        List<AlphaOverlayAttachments.AttachmentItem> safeAttachments =
            userAttachments == null || userAttachments.isEmpty() ? List.of() : List.copyOf(userAttachments);
        String safeQuote = quotedText == null ? "" : quotedText.trim();
        if (prompt.isEmpty() && safeAttachments.isEmpty()) return;
        cancelActiveTurn();
        long turnGen = activeTurnGeneration.incrementAndGet();
        worker.execute(() -> runTurn(
            turnGen,
            prompt,
            screen,
            seeScreen,
            speakReply,
            notes,
            coreScreen,
            safeAttachments,
            safeQuote
        ));
    }

    /** Resets conversation state for a forked chat starting from the selected message context. */
    void resetConversationForFork(String forkContextSummary) {
        cancelActiveTurn();
        conversationId = "";
        conversationRoom = "";
        pendingForkContext = forkContextSummary == null ? "" : truncate(forkContextSummary.trim(), 2400);
        AlphaHeadlessReviewCoordinator coordinator = reviewCoordinator;
        if (coordinator != null) {
            coordinator.clearLocalTracking();
        }
    }

    /** Captures a bounded JPEG screenshot attachment of the underlying non-sensitive screen off the UI thread. */
    void captureScreenshotAttachment(ScreenSnapshot screen, Consumer<AlphaOverlayAttachments.AttachmentItem> callback) {
        if (callback == null) return;
        if (closed.get()) {
            callback.accept(null);
            return;
        }
        worker.execute(() -> {
            AlphaOverlayAttachments.AttachmentItem item = null;
            try {
                byte[] jpeg = captureScreenJpegForPrompt(screen);
                if (jpeg != null && jpeg.length > 0 && jpeg.length <= MAX_SCREEN_JPEG_BYTES) {
                    item = AlphaOverlayAttachments.fromJpegBytes(jpeg, "screenshot.jpg");
                }
            } catch (RuntimeException ignored) {
            }
            callback.accept(item);
        });
    }

    /** Reads an individual assistant message aloud via local TTS regardless of prior Talk mute state. */
    boolean readMessageAloud(String text) {
        if (closed.get() || text == null || text.isBlank()) return false;
        speakerMuted.set(false);
        return speakText(text);
    }

    /** Stops active TTS playback without tearing down any active turn or microphone state. */
    void stopSpeakingOnly() {
        stopSpeech(latestSpeechRequest.getAndSet(null));
    }

    /** Cancels any in-flight assistant stream. */
    public void cancelActiveTurn() {
        activeTurnGeneration.incrementAndGet();
        wakePendingReadinessWait();
        stopSpeech(latestSpeechRequest.getAndSet(null));
        AlphaCoreScreenTurn coreTurn = activeCoreTurn.getAndSet(null);
        if (coreTurn != null) coreTurn.end(AlphaCoreScreenTurn.End.FAILED, "");
        AgentChannel.Call current = activeCall.getAndSet(null);
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Toggles push-to-talk voice dictation through headless {@link AlphaCoreSpeechHost}. */
    public void toggleVoiceInput() {
        toggleVoiceInput(VoiceScope.SHEET, listener::onVoiceTranscript);
    }

    void toggleVoiceInput(Consumer<String> deliver) {
        toggleVoiceInput(VoiceScope.SHEET, deliver);
    }

    void toggleAmbientVoiceInput(Consumer<String> deliver) {
        toggleVoiceInput(VoiceScope.AMBIENT, deliver);
    }

    boolean finishAmbientRecording() {
        VoiceCapture capture = voiceCapture;
        if (capture == null || capture.scope != VoiceScope.AMBIENT || !capture.recording) return false;
        stopVoiceCapture(capture);
        return true;
    }

    private void toggleVoiceInput(VoiceScope scope, Consumer<String> deliver) {
        if (closed.get()) return;
        VoiceCapture capture = voiceCapture;
        if (capture != null && capture.scope == scope && capture.recording) {
            stopVoiceCapture(capture);
            return;
        }
        retireVoiceCapture();
        startVoiceCapture(new VoiceCapture(scope, deliver));
    }

    /** Pauses active voice capture while keeping the dock in the OG voice-paused state. */
    public void pauseVoiceCapture() {
        if (closed.get()) return;
        VoiceCapture capture = voiceCapture;
        if (capture == null || !capture.recording) return;
        voiceCapture = null;
        voicePaused.set(true);
        listener.onVoicePausedChanged(true);
        listener.onVoiceState(false, "");
        SpeechDispatch dispatcher = existingSpeechDispatch();
        if (dispatcher == null) return;
        dispatcher.dispatch(
            VOICE_CAPTURE_PLUGIN,
            "cancelRecording",
            "overlay-pause-" + UUID.randomUUID(),
            new JSONObject(),
            ignored -> {},
            (code, message) -> {}
        );
    }

    /** Resumes voice capture directly from the OG voice-paused state. */
    public void resumeVoiceCapture() {
        if (closed.get()) return;
        voicePaused.set(false);
        listener.onVoicePausedChanged(false);
        Consumer<String> deliver = lastVoiceDeliver != null ? lastVoiceDeliver : listener::onVoiceTranscript;
        startVoiceCapture(new VoiceCapture(lastVoiceScope, deliver));
    }

    /** Interrupts active speech playback (barge-in) and transitions straight to listening. */
    public void interruptSpeechAndListen() {
        if (closed.get()) return;
        stopSpeech(latestSpeechRequest.getAndSet(null));
        voicePaused.set(false);
        listener.onVoicePausedChanged(false);
        if (voiceCapture == null || !voiceCapture.recording) {
            Consumer<String> deliver = lastVoiceDeliver != null ? lastVoiceDeliver : listener::onVoiceTranscript;
            startVoiceCapture(new VoiceCapture(lastVoiceScope, deliver));
        }
    }

    /** Toggles speaker mute for spoken replies; stops active playback immediately when muting. */
    public boolean toggleSpeakerMuted() {
        boolean muted = !speakerMuted.get();
        speakerMuted.set(muted);
        if (muted) {
            stopSpeech(latestSpeechRequest.getAndSet(null));
        }
        return muted;
    }

    public boolean isSpeakerMuted() {
        return speakerMuted.get();
    }

    public boolean isVoicePaused() {
        return voicePaused.get();
    }

    /** Grants an owner-approved device-control lease for {@code packageName}. */
    public void approveControlLease(String packageName) {
        if (closed.get() || packageName == null || packageName.isBlank()) return;
        worker.execute(() -> {
            try {
                JSONObject body = new JSONObject()
                    .put("packageName", packageName.trim())
                    .put("maxOps", MAX_CONTROL_OPS)
                    .put("durationMs", DEFAULT_LEASE_MS);
                AgentService.channel()
                    .request(CallerKind.RENDERER, "POST", "/api/alpha/control/lease", body.toString().getBytes(StandardCharsets.UTF_8))
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                refreshControlState();
            } catch (Exception failed) {
                Log.w(TAG, "Lease approval failed: " + failed.getMessage());
            }
        });
    }

    /** Immediately halts any active device-control lease and pending operation. */
    public void cancelControl() {
        if (closed.get()) return;
        worker.execute(() -> {
            try {
                byte[] body = new JSONObject().put("reason", "kill_switch").toString().getBytes(StandardCharsets.UTF_8);
                AgentService.channel()
                    .request(CallerKind.RENDERER, "POST", "/api/alpha/control/stop", body)
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                AgentService.request("POST", "/api/alpha-control/interrupt", body)
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Exception failed) {
                Log.w(TAG, "Control cancel failed: " + failed.getMessage());
            } finally {
                listener.onControlState(false, "", "", 0, 0);
            }
        });
    }

    /** Polls the resident agent's current device-control lease and pending operation state. */
    public void refreshControlState() {
        if (closed.get()) return;
        worker.execute(() -> {
            try {
                AgentChannel.Response response = AgentService.channel()
                    .request(CallerKind.RENDERER, "GET", "/api/alpha/control/state", null)
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (response == null || response.status() != 200 || response.body() == null) return;
                JSONObject state = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
                JSONObject lease = state.optJSONObject("lease");
                if (lease == null) {
                    listener.onControlState(false, "", "", 0, 0);
                    return;
                }
                boolean active = "LeaseActive".equals(lease.optString("status", ""));
                String pkg = lease.optString("packageName", "");
                int usedOps = lease.optInt("usedOps", 0);
                int maxOps = lease.optInt("maxOps", MAX_CONTROL_OPS);
                listener.onControlState(active, pkg, resolveAppLabel(pkg), usedOps, maxOps);
            } catch (Exception ignored) {
            }
        });
    }

    private static final java.util.Set<String> HOME_LAUNCHER_PACKAGES = java.util.Set.of(
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.android.launcher",
        "com.sec.android.app.launcher",
        "com.oneplus.launcher",
        "com.miui.home"
    );

    /** Resolves a human-readable application label for {@code packageName}. */
    public String resolveAppLabel(String packageName) {
        if (packageName == null || packageName.isBlank()) return "";
        String normalized = packageName.trim();
        if (HOME_LAUNCHER_PACKAGES.contains(normalized)) return "Home";
        try {
            PackageManager pm = appContext.getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(normalized, 0);
            CharSequence label = pm.getApplicationLabel(info);
            if (label != null && label.length() > 0) return label.toString();
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        int dot = normalized.lastIndexOf('.');
        String fallback = dot >= 0 && dot + 1 < normalized.length() ? normalized.substring(dot + 1) : normalized;
        if (fallback.isEmpty()) return normalized;
        return Character.toUpperCase(fallback.charAt(0)) + fallback.substring(1);
    }

    /** Notifies the underlying speech host when the overlay sheet becomes visible. */
    public void onSheetVisible() {
        synchronized (speechLock) {
            if (speechHost != null) speechHost.onOverlayShow();
        }
    }

    /** Updates the classified foreground app mode included in overlay context metadata. */
    public void setForegroundAppMode(String appMode) {
        foregroundAppMode = appMode == null || appMode.isBlank() ? "standard" : appMode.trim();
    }

    /** Returns true while voice capture, paused voice, or spoken reply playback is active. */
    public boolean isVoiceActivityActive() {
        return voiceCapture != null || speaking.get() || voicePaused.get();
    }

    /** Explicitly stops any active voice capture, paused voice state, and spoken reply playback. */
    public void stopActiveVoiceSession() {
        boolean wasPaused = voicePaused.getAndSet(false);
        if (wasPaused) {
            listener.onVoicePausedChanged(false);
        }
        boolean hadCapture = voiceCapture != null;
        retireVoiceCapture();
        if (!hadCapture && wasPaused) {
            listener.onVoiceState(false, "");
        }
        stopSpeech(latestSpeechRequest.getAndSet(null));
    }

    /** Notifies the underlying speech host when the overlay sheet collapses. */
    public void onSheetCollapsed() {
        onSheetCollapsed(false);
    }

    /** Notifies the speech host on sheet collapse, optionally preserving active voice across app switches. */
    public void onSheetCollapsed(boolean preserveVoice) {
        retireSheetVoiceCapture();
        if (preserveVoice && isVoiceActivityActive()) {
            return;
        }
        retireVoiceCapture();
        synchronized (speechLock) {
            if (speechHost != null) speechHost.onOverlayHide();
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        voicePaused.set(false);
        setSpeakingState(false);
        onVoiceThread(() -> voiceCapture = null);
        cancelActiveTurn();
        synchronized (speechLock) {
            if (speechHost != null) {
                speechHost.close();
                speechHost = null;
            }
        }
        AlphaHeadlessDeviceActionClient devClient = deviceActionClient;
        if (devClient != null) {
            devClient.close();
        }
        AlphaHeadlessReviewCoordinator coordinator = reviewCoordinator;
        if (coordinator != null) {
            coordinator.close();
        }
        bridgeClient.disconnect();
        worker.shutdownNow();
    }

    private boolean isTurnCurrent(long turnGen) {
        return !closed.get() && activeTurnGeneration.get() == turnGen;
    }

    private void wakePendingReadinessWait() {
        CountDownLatch latch = activeReadyLatch.getAndSet(null);
        if (latch != null) {
            latch.countDown();
        }
    }

    static boolean isStartupCode(FailCode code) {
        return code == FailCode.NOT_READY || code == FailCode.RESTARTED;
    }

    static FailCode failureCode(Throwable error) {
        Throwable cursor = error;
        int depth = 0;
        while (cursor != null && depth < 8) {
            if (cursor instanceof AgentChannel.Unanswered unanswered) {
                Outcome outcome = unanswered.outcome();
                return outcome == null ? null : outcome.code();
            }
            cursor = cursor.getCause();
            depth++;
        }
        return null;
    }

    static boolean isNotReadyFailure(Throwable error) {
        return failureCode(error) == FailCode.NOT_READY;
    }

    static boolean isStartupFailure(Throwable error) {
        return isStartupCode(failureCode(error));
    }

    private boolean awaitAgentChannelReady(long turnGen, AgentChannel channel, long deadlineNanos) throws InterruptedException {
        if (!isTurnCurrent(turnGen)) return false;
        if (channel != null && channel.policy().servingEpoch() > 0L) return true;
        AutoCloseable subscription = null;
        try {
            subscription = readySubscriber.apply(this::wakePendingReadinessWait);
        } catch (RuntimeException ignored) {
        }
        try {
            while (isTurnCurrent(turnGen)) {
                if (channel != null && channel.policy().servingEpoch() > 0L) return true;
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remainingMs <= 0L) return false;
                CountDownLatch waitLatch = new CountDownLatch(1);
                activeReadyLatch.set(waitLatch);
                if (!isTurnCurrent(turnGen)) return false;
                if (channel != null && channel.policy().servingEpoch() > 0L) return true;
                waitLatch.await(Math.max(1L, Math.min(agentReadyPollMs, remainingMs)), TimeUnit.MILLISECONDS);
                activeReadyLatch.compareAndSet(waitLatch, null);
            }
            return false;
        } finally {
            activeReadyLatch.set(null);
            if (subscription != null) {
                try {
                    subscription.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private boolean waitReadinessBackoff(long turnGen, long deadlineNanos) throws InterruptedException {
        if (!isTurnCurrent(turnGen)) return false;
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0L) return false;
        CountDownLatch waitLatch = new CountDownLatch(1);
        activeReadyLatch.set(waitLatch);
        try {
            if (!isTurnCurrent(turnGen)) return false;
            waitLatch.await(Math.max(1L, Math.min(agentReadyPollMs, remainingMs)), TimeUnit.MILLISECONDS);
            return isTurnCurrent(turnGen);
        } finally {
            activeReadyLatch.compareAndSet(waitLatch, null);
        }
    }

    private void runTurn(
        long turnGen,
        String prompt,
        ScreenSnapshot screen,
        boolean seeScreen,
        boolean speakReply,
        NotesReader notes,
        CoreScreenAccess coreScreen,
        List<AlphaOverlayAttachments.AttachmentItem> userAttachments,
        String quotedText
    ) {
        if (!isTurnCurrent(turnGen)) return;
        try {
            boolean hasUserAttachments = userAttachments != null && !userAttachments.isEmpty();
            boolean readingScreen = AlphaIpcContract.isExplicitScreenRead(prompt);
            if (readingScreen && !seeScreen) {
                finishLocal("Turn on See screen to describe the active app screen.", speakReply);
                return;
            }
            if (readingScreen && notes == null && !hasUserAttachments && (screen == null || !screen.canShare())) {
                finishLocal(SCREEN_UNAVAILABLE, speakReply);
                return;
            }
            String unsupported = coreScreen != null && coreScreen.current().getAsBoolean()
                && coreScreen.unsupportedAospHome().getAsBoolean() ? unsupportedAospHomeReply(prompt, seeScreen) : null;
            if (unsupported != null) {
                finishLocal(unsupported, speakReply);
                return;
            }
            ensureAgentStarted.run();
            AgentChannel channel = channelSupplier.get();
            long readyDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(agentReadyTimeoutMs);
            if (!awaitAgentChannelReady(turnGen, channel, readyDeadlineNanos)) {
                if (isTurnCurrent(turnGen)) {
                    listener.onAssistantError(AGENT_STARTING_UP);
                }
                return;
            }
            String convId = ensureConversationId(turnGen, channel, readyDeadlineNanos);
            if (!isTurnCurrent(turnGen)) return;
            if (convId.isEmpty()) {
                listener.onAssistantError(AGENT_STARTING_UP);
                return;
            }
            long epoch = channel.policy().servingEpoch();
            AlphaNativeScreen.Description description =
                seeScreen && notes != null && !hasUserAttachments ? readNotes(channel, epoch, notes) : null;
            if (!isTurnCurrent(turnGen)) return;
            if (readingScreen && description != null && !description.summary().isBlank() && !closed.get()
                && description.current().getAsBoolean() && epoch == channel.policy().servingEpoch()) {
                finishLocal(description.summary(), speakReply);
                return;
            }
            if (!readingScreen && description != null && description.current().getAsBoolean() && epoch == channel.policy().servingEpoch()) {
                JSONObject shown = description.metadata().optJSONObject("screen");
                JSONArray controls = shown == null ? null : shown.optJSONArray("controls");
                if (coreScreen != null && controls != null && controls.length() > 0 && !conversationRoom.isEmpty()
                    && coreScreen.current().getAsBoolean() && runCoreScreen(convId, prompt, speakReply, epoch, channel, coreScreen)) return;
            }
            if (!isTurnCurrent(turnGen)) return;
            boolean ownedScreen = coreScreen != null && coreScreen.admittedOwnedApp().getAsBoolean();
            if (!ownedScreen && screen != null && (screen.blockedTarget || screen.ownedDirectActionApp)
                && AlphaNativeScreen.isOwnedScreenPackage(screen.packageName)) {
                ownedScreen = AlphaIpcContract.hasCoreSignature(appContext, screen.packageName);
            }
            String unavailable = missingOwnedScreenReply(prompt, ownedScreen, seeScreen);
            if (unavailable != null) {
                if (!isTurnCurrent(turnGen)) return;
                finishLocal(unavailable, speakReply);
                return;
            }
            String forkContext = pendingForkContext;
            if (!forkContext.isEmpty()) {
                pendingForkContext = "";
            }
            JSONObject payload = null;
            if (!readingScreen && description != null && description.current().getAsBoolean() && epoch == channel.policy().servingEpoch()) {
                payload = buildDescriptionPayload(prompt, description.metadata(), quotedText, forkContext);
            } else if (!readingScreen || !ownedScreen || hasUserAttachments) {
                payload = existingTurnPayload(prompt, screen, seeScreen, readingScreen, userAttachments, quotedText, forkContext);
            }
            if (!isTurnCurrent(turnGen)) return;
            if (payload == null) {
                finishLocal(SCREEN_UNAVAILABLE, speakReply);
                return;
            }
            AlphaHeadlessViewOpenHandler.enrichTurnPayload(appContext, payload, headlessViewClientId);
            boolean sensitiveTurn = isTurnPayloadSensitive(payload, screen);
            AlphaHeadlessReviewCoordinator coordinator = reviewCoordinator;
            AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews =
                coordinator != null && !sensitiveTurn
                    ? coordinator.captureSnapshot(false)
                    : AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot.EMPTY;
            AlphaHeadlessReviewCoordinator.attachPendingReviewsMetadata(payload, preTurnReviews);
            attachAskBeforeActingMetadata(payload, askBeforeActingSupplier.getAsBoolean());
            byte[] requestBody = payload.toString().getBytes(StandardCharsets.UTF_8);
            while (isTurnCurrent(turnGen)) {
                AlphaHeadlessDeviceActionClient devClient = deviceActionClient;
                Map<String, Object> rawTurnHeaders = devClient != null ? devClient.prepareTurnHeaders(channel) : Map.of();
                Map<String, Object> turnHeaders = AlphaAgentBrokerService.alignClientIdHeader(rawTurnHeaders, headlessViewClientId);
                StreamTurnResult result = streamTurnInternal(
                    turnGen,
                    channel,
                    convId,
                    requestBody,
                    turnHeaders,
                    screen,
                    speakReply,
                    new StreamedReply(prompt, preTurnReviews),
                    CHAT_TIMEOUT_MS,
                    true
                );
                if (result != StreamTurnResult.NOT_READY) {
                    return;
                }
                if (!isTurnCurrent(turnGen)) return;
                if (System.nanoTime() >= readyDeadlineNanos) {
                    listener.onAssistantError(AGENT_STARTING_UP);
                    return;
                }
                ensureAgentStarted.run();
                if (!waitReadinessBackoff(turnGen, readyDeadlineNanos)) {
                    if (isTurnCurrent(turnGen)) listener.onAssistantError(AGENT_STARTING_UP);
                    return;
                }
                if (!awaitAgentChannelReady(turnGen, channel, readyDeadlineNanos)) {
                    if (isTurnCurrent(turnGen)) listener.onAssistantError(AGENT_STARTING_UP);
                    return;
                }
                convId = ensureConversationId(turnGen, channel, readyDeadlineNanos);
                if (!isTurnCurrent(turnGen)) return;
                if (convId.isEmpty()) {
                    listener.onAssistantError(AGENT_STARTING_UP);
                    return;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (isTurnCurrent(turnGen)) {
                listener.onAssistantError(REACH_FAILED);
            }
        } catch (Exception failed) {
            if (!isTurnCurrent(turnGen)) return;
            Log.w(TAG, "Overlay turn failed: " + failed.getMessage());
            listener.onAssistantError(isStartupFailure(failed) ? AGENT_STARTING_UP : REACH_FAILED);
        }
    }

    private void finishLocal(String reply, boolean speakReply) {
        if (speakReply) speakText(reply);
        listener.onAssistantDone(reply, speakReply);
    }

    static String unsupportedAospHomeReply(String prompt, boolean seeScreen) {
        return seeScreen && prompt.length() <= MAX_SCREEN_REQUEST_UNITS && !SCREEN_REQUEST_BREAK.matcher(prompt).find()
            && AOSP_HOME_REQUEST.matcher(prompt).matches() ? "Ask Alpha can’t use controls on this Launcher build." : null;
    }

    private JSONObject buildDescriptionPayload(String prompt, JSONObject metadata, String quotedText, String forkContext) throws JSONException {
        JSONObject metaCopy = metadata == null ? new JSONObject() : new JSONObject(metadata.toString());
        if (quotedText != null && !quotedText.isBlank()) {
            metaCopy.put("quote", truncate(quotedText.trim(), 500));
        }
        String text = applyQuoteAndForkContext(prompt, quotedText, forkContext);
        return new JSONObject().put("text", text).put("metadata", metaCopy);
    }

    static boolean queryAskBeforeActingEnabled(Context context) {
        String document = AlphaPreferencesProvider.readForCore(context, AlphaIpcContract.KEY_PREFERENCES);
        if (document == null) return false;
        try {
            return !Boolean.FALSE.equals(new JSONObject(document).opt("askFirst"));
        } catch (JSONException unreadable) {
            return true;
        }
    }

    private boolean queryAskBeforeActingEnabled() {
        return queryAskBeforeActingEnabled(appContext);
    }

    static void attachAskBeforeActingMetadata(JSONObject payload, boolean askBeforeActing) throws JSONException {
        if (payload == null) return;
        JSONObject metadata = payload.optJSONObject("metadata");
        if (askBeforeActing) {
            if (metadata == null) {
                metadata = new JSONObject();
                payload.put("metadata", metadata);
            }
            metadata.put("askBeforeActing", true);
        } else if (metadata != null) {
            metadata.remove("askBeforeActing");
        }
    }

    static String missingOwnedScreenReply(String prompt, boolean ownedScreen, boolean seeScreen) {
        if (!ownedScreen || prompt.length() > MAX_SCREEN_REQUEST_UNITS
            || SCREEN_REQUEST_BREAK.matcher(prompt).find() || CHAT_PHRASE_PREFIX.matcher(prompt).find()
            || !NAMED_SCREEN_REQUEST.matcher(prompt).matches()) return null;
        return seeScreen ? SCREEN_UNAVAILABLE : "Turn on See screen to use the app’s controls.";
    }

    private boolean runCoreScreen(String conversation, String prompt, boolean speakReply, long epoch, AgentChannel channel,
        CoreScreenAccess access) throws Exception {
        AlphaCoreScreenTurn turn = new AlphaCoreScreenTurn(conversation, conversationRoom, prompt,
            () -> !closed.get() && channel.policy().servingEpoch() == epoch && access.current().getAsBoolean(),
            listener::onAssistantDelta, listener::onScreenReview, access.yieldFocus());
        activeCoreTurn.set(turn);
        AlphaCoreScreenTurn.Result answer;
        try {
            access.run().accept(turn);
            answer = turn.result.get(turn.remainingMillis(), TimeUnit.MILLISECONDS);
        } finally {
            activeCoreTurn.compareAndSet(turn, null);
            turn.end(AlphaCoreScreenTurn.End.FAILED, "");
        }
        if (answer.end() == AlphaCoreScreenTurn.End.UNAVAILABLE) return false;
        if (answer.end() == AlphaCoreScreenTurn.End.FAILED) {
            listener.onAssistantError("Alpha could not complete that screen request.");
        } else {
            if (speakReply && !answer.text().isEmpty()) speakText(answer.text());
            listener.onAssistantDone(answer.text(), speakReply && !answer.text().isEmpty());
        }
        return true;
    }

    JSONObject existingTurnPayload(String prompt, ScreenSnapshot screen, boolean seeScreen) throws JSONException {
        return existingTurnPayload(prompt, screen, seeScreen, false, List.of(), "", "");
    }

    JSONObject existingTurnPayload(String prompt, ScreenSnapshot screen, boolean seeScreen, boolean readingScreen) throws JSONException {
        return existingTurnPayload(prompt, screen, seeScreen, readingScreen, List.of(), "", "");
    }

    JSONObject existingTurnPayload(
        String prompt,
        ScreenSnapshot screen,
        boolean seeScreen,
        List<AlphaOverlayAttachments.AttachmentItem> userAttachments,
        String quotedText
    ) throws JSONException {
        return existingTurnPayload(prompt, screen, seeScreen, false, userAttachments, quotedText, "");
    }

    JSONObject existingTurnPayload(
        String prompt,
        ScreenSnapshot screen,
        boolean seeScreen,
        List<AlphaOverlayAttachments.AttachmentItem> userAttachments,
        String quotedText,
        String forkContext
    ) throws JSONException {
        return existingTurnPayload(prompt, screen, seeScreen, false, userAttachments, quotedText, forkContext);
    }

    JSONObject existingTurnPayload(
        String prompt,
        ScreenSnapshot screen,
        boolean seeScreen,
        boolean readingScreen,
        List<AlphaOverlayAttachments.AttachmentItem> userAttachments,
        String quotedText,
        String forkContext
    ) throws JSONException {
        List<AlphaOverlayAttachments.AttachmentItem> safeUser =
            userAttachments == null ? List.of() : userAttachments;
        boolean hasUserAttachments = !safeUser.isEmpty();
        boolean shareScreen = seeScreen && screen != null && screen.canShare() && !screen.ownedDirectActionApp;
        if (readingScreen && !shareScreen && !hasUserAttachments) {
            return null;
        }
        boolean roomForScreenVisual = safeUser.size() < AlphaOverlayAttachments.MAX_ATTACHMENTS;
        byte[] capturedJpeg = (shareScreen && !hasUserAttachments && roomForScreenVisual && shouldAttachScreenVisual(prompt, screen))
            ? captureScreenJpegForPrompt(screen)
            : null;
        String vision = capturedJpeg != null && capturedJpeg.length > 0 ? describeScreenBytes(capturedJpeg) : "";
        if (readingScreen && !hasUserAttachments && screen.readableNodes == 0 && vision.isEmpty()) {
            return null;
        }
        String baseText = applyQuoteAndForkContext(prompt, quotedText, forkContext);
        String text = baseText;
        if (shareScreen) {
            String context = screen.summary == null ? "" : screen.summary;
            if (isBrowserAppPackage(screen.packageName) && screen.browserPage != null
                && screen.browserPage.text() != null && !screen.browserPage.text().isBlank()) {
                String excerpt = truncate(screen.browserPage.text(), 1200);
                if (!context.contains(excerpt)) {
                    context += (context.isEmpty() ? "" : "\n") + "Page text: " + excerpt;
                }
            }
            if (!vision.isEmpty()) context += (context.isEmpty() ? "" : "\n") + "Visual description: " + vision;
            if (!context.isEmpty()) text = "[Screen context]\n" + context + "\n[/Screen context]\n\n" + baseText;
        }
        JSONObject payload = new JSONObject().put("text", text);
        JSONObject metadata = new JSONObject();
        if (shareScreen) {
            JSONObject meta = new JSONObject()
                .put("packageName", screen.packageName)
                .put("appLabel", screen.appLabel)
                .put("appMode", foregroundAppMode);
            if (screen.webUri != null && !screen.webUri.isBlank()) meta.put("webUri", screen.webUri);
            metadata.put("overlayContext", meta);
            attachBrowserPageMetadata(metadata, screen);
        }
        if (quotedText != null && !quotedText.isBlank()) {
            metadata.put("quote", truncate(quotedText.trim(), 500));
        }
        if (metadata.length() > 0) {
            payload.put("metadata", metadata);
        }

        JSONArray images = AlphaOverlayAttachments.toTurnImagesJson(safeUser);
        if (shareScreen
            && capturedJpeg != null && capturedJpeg.length > 0 && capturedJpeg.length <= MAX_SCREEN_JPEG_BYTES
            && images.length() < AlphaOverlayAttachments.MAX_ATTACHMENTS) {
            String encoded = Base64.encodeToString(capturedJpeg, Base64.NO_WRAP);
            if (encoded != null && !encoded.isEmpty()) {
                images.put(
                    new JSONObject()
                        .put("data", encoded)
                        .put("mimeType", "image/jpeg")
                        .put("name", "screen.jpg")
                );
            }
        }
        if (images.length() > 0) {
            payload.put("images", images);
        }
        return payload;
    }

    private static String applyQuoteAndForkContext(String prompt, String quotedText, String forkContext) {
        StringBuilder sb = new StringBuilder();
        if (forkContext != null && !forkContext.isBlank()) {
            sb.append("[Prior conversation context]\n").append(forkContext.trim()).append("\n[/Prior conversation context]\n\n");
        }
        if (quotedText != null && !quotedText.isBlank()) {
            sb.append("[Replying to]\n").append(truncate(quotedText.trim(), 500)).append("\n[/Replying to]\n\n");
        }
        if (prompt != null) {
            sb.append(prompt);
        }
        return sb.toString();
    }

    private AlphaNativeScreen.Description readNotes(AgentChannel channel, long epoch, NotesReader notes) throws InterruptedException {
        if (epoch <= 0) return null;
        try {
            AgentChannel.Response status = channel.request(CallerKind.RENDERER, "GET", "/api/status", null)
                .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (channel.policy().servingEpoch() != epoch || status == null || status.status() != 200 || status.body() == null
                || !(new JSONObject(new String(status.body(), StandardCharsets.UTF_8)).opt("serverInstanceId") instanceof String instance)
                || instance.isEmpty()) return null;
            CompletableFuture<AlphaNativeScreen.Description> offered = new CompletableFuture<>();
            notes.read(offered::complete);
            return offered.get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            return null;
        }
    }

    private String ensureConversationId(long turnGen, AgentChannel channel, long deadlineNanos) throws Exception {
        if (!conversationId.isEmpty()) return conversationId;
        while (isTurnCurrent(turnGen)) {
            AgentChannel.Response created;
            try {
                created = channel
                    .request(CallerKind.RENDERER, "POST", "/api/conversations", "{}".getBytes(StandardCharsets.UTF_8))
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (ExecutionException failed) {
                if (!isNotReadyFailure(failed)) {
                    throw failed;
                }
                if (!isTurnCurrent(turnGen)) return "";
                if (System.nanoTime() >= deadlineNanos) return "";
                ensureAgentStarted.run();
                if (!waitReadinessBackoff(turnGen, deadlineNanos)) return "";
                if (!awaitAgentChannelReady(turnGen, channel, deadlineNanos)) return "";
                continue;
            }
            if (created == null || created.status() < 200 || created.status() >= 300 || created.body() == null) {
                return "";
            }
            String raw = new String(created.body(), StandardCharsets.UTF_8);
            JSONObject json = raw.isBlank() ? new JSONObject() : new JSONObject(raw);
            JSONObject conv = json.optJSONObject("conversation");
            String id = conv != null ? conv.optString("id", "") : json.optString("id", "");
            if (!id.isEmpty()) {
                conversationId = id;
                conversationRoom = conv != null ? conv.optString("roomId", "") : json.optString("roomId", "");
            }
            return id;
        }
        return "";
    }

    static boolean shouldAttachScreenVisual(String prompt, ScreenSnapshot screen) {
        if (screen == null || !screen.canShare() || prompt == null || prompt.isBlank()) return false;
        String lower = prompt.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
        if (lower.contains("on screen")
            || lower.contains("on my screen")
            || lower.contains("on the screen")
            || lower.contains("describe this")
            || lower.contains("describe the screen")
            || lower.contains("what do you see")
            || lower.contains("what am i looking at")
            || lower.contains("look at my screen")
            || lower.contains("look at the screen")
            || lower.contains("read this page")
            || lower.contains("summarize this page")
            || lower.contains("this page")
            || lower.contains("this webpage")
            || lower.contains("this website")
            || lower.contains("this site")
            || lower.contains("screenshot")) {
            return true;
        }
        if (isBrowserAppPackage(screen.packageName)) {
            boolean asksAboutContent = lower.contains("what")
                || lower.contains("summarize")
                || lower.contains("explain")
                || lower.contains("read")
                || lower.contains("describe")
                || lower.contains("check");
            boolean refersToVisible = lower.contains("screen")
                || lower.contains("page")
                || lower.contains("article")
                || lower.contains("tab")
                || lower.contains("site")
                || lower.contains("here")
                || lower.contains("this");
            return asksAboutContent && refersToVisible;
        }
        return false;
    }

    static boolean canCaptureForegroundScreen(ScreenSnapshot screen, String liveForegroundPackage) {
        return screen != null && screen.canShare() && liveForegroundPackage != null
            && !liveForegroundPackage.isBlank() && screen.packageName.equals(liveForegroundPackage.trim())
            && !AlphaControlPolicy.isBlockedTarget(liveForegroundPackage.trim(), "");
    }

    private boolean observesClearCaptureTarget(ScreenSnapshot screen) {
        AlphaAccessibilityService.CapturedObservation live = screenObservation.get();
        return live != null && live.protection == AlphaControlPolicy.ScreenProtection.ScreenClear
            && canCaptureForegroundScreen(screen, live.packageName)
            && !AlphaControlPolicy.isBlockedTarget(live.packageName, live.activityName);
    }

    private byte[] captureScreenJpegForPrompt(ScreenSnapshot screen) {
        if (!observesClearCaptureTarget(screen)) return null;
        byte[] jpeg = screenJpeg.get();
        return jpeg != null && observesClearCaptureTarget(screen) ? jpeg : null;
    }

    private String describeScreenBytes(byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return "";
        try {
            AlphaLocalInferenceHost host = AlphaLocalInferenceHost.shared(appContext);
            if (!host.isVisionAvailable()) return "";
            String described = host.describeImage(null, jpeg, "Briefly describe what is visible on this phone screen.");
            return described == null ? "" : truncate(described.trim(), 400);
        } catch (IOException | RuntimeException unavailable) {
            return "";
        }
    }

    private byte[] captureScreenJpeg() {
        if (bridgeClient.connect(500L) && bridgeClient.supportsCaptureDisplay()) {
            byte[] bytes = bridgeClient.captureDisplayBytes(Display.DEFAULT_DISPLAY, 720, 70);
            if (bytes != null && bytes.length > 0) return bytes;
        }
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return null;
        AlphaAccessibilityService.ScreenshotCapture shot = service.captureTier1Screenshot(720, 70);
        if (shot == null || shot.base64Jpeg == null || shot.base64Jpeg.isEmpty()) return null;
        return android.util.Base64.decode(shot.base64Jpeg, android.util.Base64.DEFAULT);
    }

    void streamTurn(AgentChannel channel, String convId, byte[] body, ScreenSnapshot screen, boolean speakReply,
        StreamedReply reply, long timeoutMs) throws Exception {
        streamTurnInternal(-1L, channel, convId, body, Map.of(), screen, speakReply, reply, timeoutMs, false);
    }

    private StreamTurnResult streamTurnInternal(
        long turnGen,
        AgentChannel channel,
        String convId,
        byte[] body,
        Map<String, Object> requestHeaders,
        ScreenSnapshot screen,
        boolean speakReply,
        StreamedReply reply,
        long timeoutMs,
        boolean allowNotReadyRetry
    ) throws Exception {
        reply.viewChannel = channel;
        Map<String, Object> safeHeaders = requestHeaders == null ? Map.of() : requestHeaders;
        ByteArrayOutputStream sseRemainder = new ByteArrayOutputStream();
        AtomicBoolean terminalReported = new AtomicBoolean(false);
        AtomicInteger errorStatus = new AtomicInteger(0);
        String path = "/api/conversations/" + convId + "/messages/stream";
        Object lock = new Object();
        CompletableFuture<StreamTurnResult> done = new CompletableFuture<>();
        AtomicReference<AgentChannel.Call> thisCall = new AtomicReference<>();
        AgentChannel.Call call = channel.requestStream(
            CallerKind.RENDERER,
            "POST",
            path,
            body,
            safeHeaders,
            new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {
                    if (status >= 400) {
                        errorStatus.compareAndSet(0, status);
                    }
                }

                @Override public void chunk(String id, long index, byte[] data) {
                    if (data == null || data.length == 0) return;
                    synchronized (lock) {
                        int start = 0;
                        for (int end = 0; end < data.length; end++) {
                            if (data[end] != '\n') continue;
                            sseRemainder.write(data, start, end - start);
                            if (!terminalReported.get() && consumeSseLine(new String(sseRemainder.toByteArray(), StandardCharsets.UTF_8).trim(), reply, screen, speakReply)) {
                                terminalReported.set(true);
                            }
                            sseRemainder.reset();
                            start = end + 1;
                        }
                        sseRemainder.write(data, start, data.length - start);
                    }
                }

                @Override public void event(String id, long index, JSONObject event) {
                    if (event == null) return;
                    synchronized (lock) {
                        if (!terminalReported.get() && consumeEventObject(event, reply, screen, speakReply)) terminalReported.set(true);
                    }
                }

                @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                    String finalText;
                    synchronized (lock) {
                        if (!terminalReported.get() && sseRemainder.size() > 0) {
                            if (consumeSseLine(new String(sseRemainder.toByteArray(), StandardCharsets.UTF_8).trim(), reply, screen, speakReply)) terminalReported.set(true);
                        }
                        if (!reply.ready && reply.words.length() == 0 && replyBody != null && replyBody.length > 0) {
                            String fallback = extractTextFromJson(new String(replyBody, StandardCharsets.UTF_8));
                            if (!fallback.isEmpty()) reply.words.append(fallback);
                        }
                        finalText = reply.words.toString().trim();
                    }
                    AgentChannel.Call ownCall = thisCall.get();
                    if (ownCall != null) {
                        activeCall.compareAndSet(ownCall, null);
                    }
                    boolean retryableNotReady = allowNotReadyRetry
                        && outcome != null
                        && outcome.kind() == OutcomeKind.FAILED
                        && outcome.code() == FailCode.NOT_READY
                        && !reply.ready
                        && finalText.isEmpty();
                    if (retryableNotReady && terminalReported.compareAndSet(false, true)) {
                        done.complete(StreamTurnResult.NOT_READY);
                        return;
                    }
                    if (terminalReported.compareAndSet(false, true) && (turnGen < 0L || isTurnCurrent(turnGen))) {
                        int failedStatus = errorStatus.get();
                        String bufferedFailure = finalText.isEmpty() ? extractFailureMessageFromJson(replyBody) : null;
                        if (failedStatus >= 400 && finalText.isEmpty()) {
                            listener.onAssistantError(formatHttpStatusError(failedStatus, replyBody));
                        } else if (bufferedFailure != null) {
                            listener.onAssistantError(bufferedFailure);
                        } else if (outcome != null && outcome.kind() != OutcomeKind.RESPONSE && finalText.isEmpty()) {
                            listener.onAssistantError(outcome.code() == FailCode.RESTARTED ? AGENT_STARTING_UP : TURN_FAILED);
                        } else {
                            if (speakReply && !finalText.isEmpty()) speakText(finalText);
                            listener.onAssistantDone(finalText, speakReply && !finalText.isEmpty());
                            AlphaHeadlessViewOpenHandler.PreparedBrowserOpen pendingBrowser = reply.pendingBrowserOpen;
                            if (pendingBrowser != null) {
                                reply.pendingBrowserOpen = null;
                                AlphaHeadlessViewOpenHandler.dispatchBrowserOpenAsync(
                                    appContext,
                                    pendingBrowser,
                                    listener::onProposalReview
                                );
                            }
                            AlphaHeadlessDeviceActionClient devClient = deviceActionClient;
                            if (devClient != null && !safeHeaders.isEmpty()) {
                                devClient.pollAndReviewPendingProposalsAsync(channel, listener::onProposalReview);
                            }
                            AlphaHeadlessReviewCoordinator coordinator = reviewCoordinator;
                            if (coordinator != null) {
                                extractUnaryReviewResultsIfMissing(replyBody, reply);
                                AlphaHeadlessReviewCoordinator.ReviewPresenter presenter = reviewPresenter();
                                Set<String> decidedIds = coordinator.applyDecisions(
                                    reply.preTurnReviews,
                                    reply.pendingReviewDecisions,
                                    presenter
                                );
                                AlphaHeadlessReviewCoordinator.EmailDraft pendingEmail = reply.pendingEmailDraft;
                                if (pendingEmail != null) {
                                    reply.pendingEmailDraft = null;
                                    coordinator.presentEmailDraftAsync(pendingEmail, presenter);
                                }
                                coordinator.pollAndReviewPendingAsync(channel, presenter, decidedIds);
                            }
                        }
                    }
                    refreshControlState();
                    done.complete(StreamTurnResult.SETTLED);
                }
            }
        );
        thisCall.set(call);
        if (!done.isDone()) {
            activeCall.set(call);
        }
        try {
            return done.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            synchronized (lock) {
                if (terminalReported.compareAndSet(false, true) && (turnGen < 0L || isTurnCurrent(turnGen))) {
                    String partial = reply.words.toString().trim();
                    listener.onAssistantError(partial.isEmpty() ? TURN_FAILED : partial + "\n\n" + TURN_FAILED);
                }
            }
            return StreamTurnResult.SETTLED;
        } finally {
            activeCall.compareAndSet(call, null);
            call.close();
        }
    }

    static final class StreamedReply {
        private static final Pattern QUIET = Pattern.compile("\\b(?:quietly|silently|in silence|without (?:speaking|saying anything|(?:an? |any )?(?:acknowledg(?:e)?ment|cue|narration|commentary))|no (?:acknowledg(?:e)?ment|cue|narration|commentary)|(?:do not|don['’]t) (?:acknowledge|narrate|say anything))\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        private static final Set<String> VALID_STEP_STATUSES = Set.of("running", "done", "proposed", "not_done");
        private static final int MAX_PROGRESS_STEPS = 12;
        final boolean quiet;
        final StringBuilder words = new StringBuilder();
        int stepCount;
        String activity = "";
        String progressLabel = "";
        List<StepSummary> progressSteps = List.of();
        boolean acknowledged;
        boolean ranTool;
        boolean ready;
        boolean done;
        AgentChannel viewChannel;
        final String turnScope = UUID.randomUUID().toString();
        final AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews;
        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen pendingBrowserOpen;
        AlphaHeadlessReviewCoordinator.EmailDraft pendingEmailDraft;
        final List<AlphaHeadlessReviewCoordinator.PendingReviewDecision> pendingReviewDecisions = new ArrayList<>();

        StreamedReply(String prompt) {
            this(prompt, AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot.EMPTY);
        }

        StreamedReply(String prompt, AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot preTurnReviews) {
            quiet = QUIET.matcher(prompt).find();
            this.preTurnReviews = preTurnReviews != null
                ? preTurnReviews
                : AlphaHeadlessReviewCoordinator.PendingReviewsSnapshot.EMPTY;
        }

        static List<StepSummary> parseStepSummaries(JSONArray steps) {
            if (steps == null || steps.length() == 0) return List.of();
            int count = Math.min(steps.length(), MAX_PROGRESS_STEPS);
            List<StepSummary> parsed = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                JSONObject step = steps.optJSONObject(index);
                if (step == null) continue;
                String label = step.optString("label", "").trim();
                if (label.isEmpty()) {
                    label = step.optString("name", "").trim();
                }
                if (label.isEmpty()) continue;
                String status = step.optString("status", "").trim().toLowerCase(Locale.ROOT);
                if (!VALID_STEP_STATUSES.contains(status)) continue;
                parsed.add(new StepSummary(label, status));
            }
            return parsed.isEmpty() ? List.of() : List.copyOf(parsed);
        }

        static String activeStepLabel(List<StepSummary> steps, String fallback) {
            if (steps != null && !steps.isEmpty()) {
                for (int index = steps.size() - 1; index >= 0; index--) {
                    StepSummary step = steps.get(index);
                    if ("running".equals(step.status())) {
                        return step.label();
                    }
                }
                return steps.get(steps.size() - 1).label();
            }
            return fallback == null ? "" : fallback;
        }
    }

    private boolean consumeSseLine(String line, StreamedReply reply, ScreenSnapshot screen, boolean speakReply) {
        if (line.isEmpty() || line.startsWith(":") || line.startsWith("event:")) return false;
        String payload = line.startsWith("data:") ? line.substring(5).trim() : line;
        if (payload.isEmpty() || "[DONE]".equals(payload)) return false;
        try {
            JSONObject obj = new JSONObject(payload);
            return consumeEventObject(obj, reply, screen, speakReply);
        } catch (JSONException notJson) {
            if (!line.startsWith("id:") && !reply.ready) {
                reply.words.append(payload);
                listener.onAssistantDelta(reply.words.toString());
            }
        }
        return false;
    }

    boolean consumeEventObject(JSONObject obj, StreamedReply reply, ScreenSnapshot screen, boolean speakReply) {
        if (reply.done) return false;
        String type = obj.optString("type", "");
        if ("error".equals(type) || ("done".equals(type) && !obj.optString("failureKind", "").isEmpty() && obj.optString("fullText", "").isBlank())) {
            reply.done = true;
            listener.onAssistantError(formatTurnFailureMessage(obj));
            return true;
        }
        if (obj.optBoolean("provisional", false)) return false;
        if ("acknowledgment".equals(type)) {
            if (reply.quiet || reply.ready || reply.words.length() != 0) return false;
            String words = obj.optString("text", "").trim();
            if (words.isEmpty() || reply.acknowledged || reply.ranTool || reply.stepCount != 0 || words.length() > 120) {
                return false;
            }
            reply.acknowledged = true;
            reply.progressLabel = words;
            reply.activity = words;
            listener.onAssistantProgress(words, reply.progressSteps);
            if (speakReply) speakText(words);
            return false;
        }
        if ("steps".equals(type)) {
            if (reply.quiet || reply.ready || reply.words.length() != 0) return false;
            List<StepSummary> parsedSteps = StreamedReply.parseStepSummaries(obj.optJSONArray("steps"));
            if (parsedSteps.isEmpty() || parsedSteps.equals(reply.progressSteps)) return false;
            reply.progressSteps = parsedSteps;
            reply.stepCount = parsedSteps.size();
            String label = StreamedReply.activeStepLabel(parsedSteps, reply.progressLabel);
            reply.progressLabel = label;
            reply.activity = label;
            listener.onAssistantProgress(label, parsedSteps);
            return false;
        }
        if ("tool".equals(type)) reply.ranTool = true;
        boolean done = "done".equals(type) || "message".equals(type) || "final".equals(type);
        if (done || "reply_ready".equals(type)) {
            reply.ready = true;
            reply.done = done;
            String full = firstNonBlank(obj.optString("fullText", ""), obj.optString("text", ""), obj.optString("content", ""), extractNestedText(obj));
            if (obj.has("fullText") || !full.isEmpty()) {
                reply.words.setLength(0);
                reply.words.append(full);
                listener.onAssistantDelta(full);
            }
            JSONArray actionResults = obj.optJSONArray("actionResults");
            if (actionResults != null) {
                AlphaHeadlessReviewCoordinator.EmailDraft emailDraft =
                    AlphaHeadlessReviewCoordinator.extractEmailDraft(
                        actionResults,
                        AlphaHeadlessViewOpenHandler.extractTurnKey(obj, reply.turnScope)
                    );
                if (emailDraft != null) {
                    reply.pendingEmailDraft = emailDraft;
                }
                List<AlphaHeadlessReviewCoordinator.PendingReviewDecision> reviewDecisions =
                    AlphaHeadlessReviewCoordinator.extractPendingReviewDecisions(actionResults);
                if (!reviewDecisions.isEmpty()) {
                    reply.pendingReviewDecisions.clear();
                    reply.pendingReviewDecisions.addAll(reviewDecisions);
                }
            }
            if (reply.viewChannel != null) {
                AlphaHeadlessViewOpenHandler.PreparedView preparedView =
                    AlphaHeadlessViewOpenHandler.extractPreparedView(actionResults, headlessViewClientId);
                if (preparedView != null) {
                    AlphaHeadlessViewOpenHandler.dispatchPreparedAsync(appContext, reply.viewChannel, preparedView);
                }
                AlphaHeadlessViewOpenHandler.PreparedBrowserOpen browserOpen =
                    AlphaHeadlessViewOpenHandler.extractPreparedBrowserOpen(
                        actionResults,
                        headlessViewClientId,
                        AlphaHeadlessViewOpenHandler.extractTurnKey(obj, reply.turnScope)
                    );
                if (browserOpen != null) {
                    if (browserOpen.atOnce()) {
                        AlphaHeadlessViewOpenHandler.dispatchBrowserOpenAsync(appContext, browserOpen, null);
                    } else {
                        reply.pendingBrowserOpen = browserOpen;
                    }
                }
            }
        } else if (!reply.ready && (type.isEmpty() || "token".equals(type) || "chunk".equals(type) || "delta".equals(type))) {
            if (obj.has("fullText")) {
                reply.words.setLength(0);
                reply.words.append(obj.optString("fullText", ""));
                if (reply.words.length() != 0 || reply.activity.isEmpty()) listener.onAssistantDelta(reply.words.toString());
            } else {
                String delta = obj.optString("text", obj.optString("delta", obj.optString("content", "")));
                if (!delta.isEmpty()) {
                    reply.words.append(delta);
                    listener.onAssistantDelta(reply.words.toString());
                }
            }
        }
        String code = obj.optString("code", "");
        if ("LEASE_REQUIRED".equals(code) && screen != null && screen.canShare() && !screen.ownedDirectActionApp) {
            listener.onLeaseRequested(screen.packageName, screen.appLabel);
        }
        return false;
    }

    private static boolean isTurnPayloadSensitive(JSONObject payload, ScreenSnapshot screen) {
        if (screen != null && (screen.protectedScreen || screen.blockedTarget)) {
            return true;
        }
        if (payload == null) return false;
        JSONObject metadata = payload.optJSONObject("metadata");
        if (metadata == null) return false;
        JSONObject observation = metadata.optJSONObject("observation");
        return observation != null && observation.optBoolean("sensitive", false);
    }

    private static void extractUnaryReviewResultsIfMissing(byte[] replyBody, StreamedReply reply) {
        if (replyBody == null || replyBody.length == 0 || reply == null) return;
        if (reply.pendingEmailDraft != null && !reply.pendingReviewDecisions.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(new String(replyBody, StandardCharsets.UTF_8));
            JSONArray actionResults = root.optJSONArray("actionResults");
            if (actionResults == null) return;
            if (reply.pendingEmailDraft == null) {
                AlphaHeadlessReviewCoordinator.EmailDraft draft =
                    AlphaHeadlessReviewCoordinator.extractEmailDraft(
                        actionResults,
                        AlphaHeadlessViewOpenHandler.extractTurnKey(root, reply.turnScope)
                    );
                if (draft != null) {
                    reply.pendingEmailDraft = draft;
                }
            }
            if (reply.pendingReviewDecisions.isEmpty()) {
                List<AlphaHeadlessReviewCoordinator.PendingReviewDecision> decisions =
                    AlphaHeadlessReviewCoordinator.extractPendingReviewDecisions(actionResults);
                if (!decisions.isEmpty()) {
                    reply.pendingReviewDecisions.addAll(decisions);
                }
            }
        } catch (JSONException ignored) {
        }
    }

    private AlphaCoreSpeechHost ensureSpeechHost() {
        synchronized (speechLock) {
            if (speechHost == null) {
                speechHost = new AlphaCoreSpeechHost(appContext, (pluginName, eventName, data) ->
                    handleSpeechEvent(eventName, data, SystemClock.elapsedRealtime()));
            }
            return speechHost;
        }
    }

    void handleSpeechEvent(String eventName, JSONObject data, long timestampMs) {
        if ("liveCaptureBargeIn".equals(eventName)) {
            if (speaking.get()) {
                interruptSpeechAndListen();
            }
            return;
        }
        if ("liveCaptureFrames".equals(eventName) && data != null) {
            double peak = data.optDouble("peak", data.optDouble("level", data.optDouble("rms", 0.0)));
            float rawLevel = (float) Math.max(0.0, Math.min(1.0, peak));
            AlphaVoiceNoiseGate.LevelBargeInGuard.LevelOutcome outcome =
                bargeInGuard.onLevelSample(rawLevel, timestampMs, speaking.get());
            lastAdjustedVoiceLevel = outcome.normalizedDisplayLevel();
            listener.onVoiceLevelChanged(outcome.normalizedDisplayLevel());
            if (speaking.get() && outcome.shouldBargeIn()) {
                interruptSpeechAndListen();
            }
            return;
        }
        if ("liveCaptureTranscript".equals(eventName) && data != null) {
            JSONObject soFar = data.optJSONObject("soFar");
            if (soFar != null) {
                String partial = soFar.optString("text", "").trim();
                if (!partial.isEmpty()) {
                    listener.onVoicePartialTranscript(partial);
                    if (speaking.get() && bargeInGuard.shouldAcceptTranscriptBargeIn(partial, lastAdjustedVoiceLevel)) {
                        interruptSpeechAndListen();
                    }
                }
            }
            JSONObject finalObj = data.optJSONObject("final");
            if (finalObj != null) {
                String text = SpokenDomainNormalizer.normalize(finalObj.optString("text", "").trim());
                if (!text.isEmpty()) {
                    listener.onVoiceTranscript(text);
                }
            }
            return;
        }
        if ("transcript".equals(eventName) && data != null) {
            String text = SpokenDomainNormalizer.normalize(data.optString("text", "").trim());
            if (!text.isEmpty()) {
                listener.onVoiceTranscript(text);
            }
        } else if (("partial".equals(eventName) || "partialTranscript".equals(eventName)) && data != null) {
            String partial = data.optString("text", "").trim();
            if (!partial.isEmpty()) {
                listener.onVoicePartialTranscript(partial);
            }
        } else if (("heardSoFar".equals(eventName) || "bargeIn".equals(eventName)) && data != null) {
            String heard = data.optString("text", "").trim();
            if (speaking.get() && bargeInGuard.shouldAcceptTranscriptBargeIn(heard, lastAdjustedVoiceLevel)) {
                interruptSpeechAndListen();
            }
        } else if (("level".equals(eventName) || "rms".equals(eventName)) && data != null) {
            double level = data.optDouble("level", data.optDouble("rms", data.optDouble("peak", 0.0)));
            float rawLevel = (float) Math.max(0.0, Math.min(1.0, level));
            AlphaVoiceNoiseGate.LevelBargeInGuard.LevelOutcome outcome =
                bargeInGuard.onLevelSample(rawLevel, timestampMs, speaking.get());
            lastAdjustedVoiceLevel = outcome.normalizedDisplayLevel();
            listener.onVoiceLevelChanged(outcome.normalizedDisplayLevel());
            if (speaking.get() && outcome.shouldBargeIn()) {
                interruptSpeechAndListen();
            }
        }
    }

    static String resolveRecordingId(JSONObject stopResult, String fallbackRecordingId) {
        String fromResult = stopResult == null ? "" : stopResult.optString("recordingId", "").trim();
        if (!fromResult.isEmpty()) return fromResult;
        return fallbackRecordingId == null ? "" : fallbackRecordingId.trim();
    }

    private SpeechDispatch speechDispatch() {
        if (speechDispatchOverride != null) return speechDispatchOverride;
        return ensureSpeechHost()::dispatch;
    }

    private SpeechDispatch existingSpeechDispatch() {
        if (speechDispatchOverride != null) return speechDispatchOverride;
        synchronized (speechLock) {
            return speechHost == null ? null : speechHost::dispatch;
        }
    }

    private void onVoiceThread(Runnable callback) {
        if (Looper.myLooper() == voiceHandler.getLooper()) callback.run();
        else voiceHandler.post(callback);
    }

    private boolean currentVoiceCapture(VoiceCapture capture) {
        return voiceCapture == capture && !closed.get();
    }

    private void startVoiceCapture(VoiceCapture capture) {
        SpeechDispatch dispatcher = speechDispatch();
        onSheetVisible();
        if (voicePaused.getAndSet(false)) {
            listener.onVoicePausedChanged(false);
        }
        voiceCapture = capture;
        lastVoiceScope = capture.scope;
        lastVoiceDeliver = capture.deliver;
        listener.onVoiceState(true, "Listening...");
        dispatcher.dispatch(
            VOICE_CAPTURE_PLUGIN,
            "startRecording",
            "overlay-rec-" + UUID.randomUUID(),
            new JSONObject(),
            result -> onVoiceThread(() -> {
                if (currentVoiceCapture(capture) && capture.recording) {
                    capture.recordingId = resolveRecordingId(result, "");
                }
            }),
            (code, message) -> onVoiceThread(() -> {
                Log.w(TAG, "Voice capture startRecording rejected (" + code + "): " + message);
                if (capture.recording) finishVoiceCapture(capture, message == null ? "Voice unavailable" : message, null);
            })
        );
    }

    private void stopVoiceCapture(VoiceCapture capture) {
        capture.recording = false;
        listener.onVoiceState(false, "Transcribing...");
        SpeechDispatch dispatcher = speechDispatch();
        dispatcher.dispatch(
            VOICE_CAPTURE_PLUGIN,
            "stopRecording",
            "overlay-stop-" + UUID.randomUUID(),
            new JSONObject(),
            result -> onVoiceThread(() -> {
                if (currentVoiceCapture(capture)) transcribeRecording(dispatcher, capture, resolveRecordingId(result, capture.recordingId));
            }),
            (code, message) -> onVoiceThread(() -> finishVoiceCapture(capture, "", null))
        );
    }

    void retireSheetVoiceCapture() {
        VoiceCapture capture = voiceCapture;
        if (capture != null && capture.scope == VoiceScope.SHEET) retireVoiceCapture();
    }

    void retireVoiceCapture() {
        VoiceCapture capture = voiceCapture;
        voiceCapture = null;
        if (capture == null) return;
        listener.onVoiceState(false, "");
        SpeechDispatch dispatcher = existingSpeechDispatch();
        if (dispatcher == null || (!capture.recording && capture.transcriptionId == null)) return;
        JSONObject options = capture.recording ? new JSONObject()
            : new JSONObject(Map.of("requestId", capture.transcriptionId));
        dispatcher.dispatch(
            VOICE_CAPTURE_PLUGIN,
            capture.recording ? "cancelRecording" : "cancel",
            "overlay-cancel-" + UUID.randomUUID(),
            options,
            ignored -> {},
            (code, message) -> {}
        );
    }

    private void transcribeRecording(SpeechDispatch dispatcher, VoiceCapture capture, String recordingId) {
        if (recordingId.isEmpty()) {
            finishVoiceCapture(capture, "", null);
            return;
        }
        capture.transcriptionId = "overlay-asr-" + UUID.randomUUID();
        JSONObject options = new JSONObject(Map.of(
            "requestId", capture.transcriptionId, "recordingId", recordingId, "automatic", false
        ));
        dispatcher.dispatch(
            VOICE_CAPTURE_PLUGIN,
            VOICE_TRANSCRIBE_METHOD,
            "overlay-tx-" + UUID.randomUUID(),
            options,
            result -> onVoiceThread(() -> finishVoiceCapture(capture, "", result)),
            (code, message) -> onVoiceThread(() -> finishVoiceCapture(capture, message == null ? "" : message, null))
        );
    }

    private void finishVoiceCapture(VoiceCapture capture, String status, JSONObject result) {
        if (!currentVoiceCapture(capture)) return;
        voiceCapture = null;
        listener.onVoiceState(false, status);
        String text = result == null ? "" : SpokenDomainNormalizer.normalize(result.optString("text", "").trim());
        if (!text.isEmpty()) capture.deliver.accept(text);
    }

    private void setSpeakingState(boolean active) {
        if (active) {
            bargeInGuard.onPlaybackStarted();
        }
        if (speaking.getAndSet(active) != active) {
            listener.onVoicePlaybackState(active);
        }
    }

    private void stopSpeech(String speech) {
        setSpeakingState(false);
        if (speech == null) return;
        SpeechDispatch dispatcher = existingSpeechDispatch();
        if (dispatcher == null) return;
        try {
            JSONObject options = new JSONObject().put("requestId", speech);
            dispatcher.dispatch(VOICE_CAPTURE_PLUGIN, "cancel", "cancel-" + speech, options, r -> {}, (code, message) -> {});
            dispatcher.dispatch(VOICE_CAPTURE_PLUGIN, "stopPlayback", "stop-" + speech, options, r -> {}, (code, message) -> {});
        } catch (JSONException ignored) {
        }
    }

    boolean speakText(String text) {
        if (closed.get() || speakerMuted.get() || text == null || text.isBlank()) return false;
        SpeechDispatch dispatcher;
        try {
            dispatcher = speechDispatch();
        } catch (RuntimeException failed) {
            Log.w(TAG, "Speech host unavailable for TTS: " + failed.getMessage());
            return false;
        }
        String requestId = "overlay-tts-" + UUID.randomUUID();
        stopSpeech(latestSpeechRequest.getAndSet(requestId));
        setSpeakingState(true);
        JSONObject opts = new JSONObject();
        try {
            opts.put("requestId", requestId);
            opts.put("text", truncate(text, MAX_LOCAL_TTS_CHARS));
            opts.put("replace", true);
        } catch (JSONException ignored) {
        }
        boolean accepted;
        try {
            accepted = dispatcher.dispatch(
                VOICE_CAPTURE_PLUGIN,
                "synthesizeLocal",
                requestId,
                opts,
                result -> {
                    String playbackId = result == null ? "" : result.optString("playbackId", "");
                    if (playbackId.isEmpty() || !requestId.equals(latestSpeechRequest.get())) {
                        if (requestId.equals(latestSpeechRequest.get())) setSpeakingState(false);
                        return;
                    }
                    JSONObject playOpts = new JSONObject();
                    try {
                        playOpts.put("playbackId", playbackId);
                        playOpts.put("replace", true);
                    } catch (JSONException ignored) {
                    }
                    boolean playAccepted;
                    try {
                        playAccepted = dispatcher.dispatch(
                            VOICE_CAPTURE_PLUGIN,
                            "play",
                            "overlay-play-" + requestId,
                            playOpts,
                            r -> {
                                if (requestId.equals(latestSpeechRequest.get())) setSpeakingState(false);
                            },
                            (c, m) -> {
                                if (requestId.equals(latestSpeechRequest.get())) setSpeakingState(false);
                            }
                        );
                    } catch (RuntimeException failed) {
                        playAccepted = false;
                    }
                    if (!playAccepted && requestId.equals(latestSpeechRequest.get())) {
                        latestSpeechRequest.compareAndSet(requestId, null);
                        setSpeakingState(false);
                    }
                },
                (code, message) -> {
                    if (requestId.equals(latestSpeechRequest.get())) setSpeakingState(false);
                }
            );
        } catch (RuntimeException failed) {
            accepted = false;
        }
        if (!accepted && requestId.equals(latestSpeechRequest.get())) {
            latestSpeechRequest.compareAndSet(requestId, null);
            setSpeakingState(false);
        }
        return accepted;
    }

    private static String extractNestedText(JSONObject obj) {
        JSONObject msg = obj.optJSONObject("message");
        if (msg != null) {
            return firstNonBlank(msg.optString("text", ""), msg.optString("content", ""));
        }
        JSONArray messages = obj.optJSONArray("messages");
        if (messages != null && messages.length() > 0) {
            JSONObject last = messages.optJSONObject(messages.length() - 1);
            if (last != null) return firstNonBlank(last.optString("text", ""), last.optString("content", ""));
        }
        return "";
    }

    private static String extractTextFromJson(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            JSONObject obj = new JSONObject(raw);
            return firstNonBlank(obj.optString("text", ""), obj.optString("content", ""), extractNestedText(obj));
        } catch (JSONException ignored) {
            return "";
        }
    }

    private static String extractFailureMessageFromJson(byte[] replyBody) {
        if (replyBody == null || replyBody.length == 0) return null;
        String raw = new String(replyBody, StandardCharsets.UTF_8).trim();
        if (!raw.startsWith("{")) return null;
        try {
            JSONObject parsed = new JSONObject(raw);
            boolean hasFailure = !parsed.optString("failureKind", "").isBlank()
                || !parsed.optString("planAction", "").isBlank()
                || !parsed.optString("cloudCode", "").isBlank()
                || !parsed.optString("code", "").isBlank()
                || parsed.has("error")
                || "error".equals(parsed.optString("type", ""));
            return hasFailure ? formatTurnFailureMessage(parsed) : null;
        } catch (JSONException ignored) {
            return null;
        }
    }

    static String formatHttpStatusError(int status, byte[] replyBody) {
        String fromBody = extractFailureMessageFromJson(replyBody);
        if (fromBody != null && !TURN_FAILED.equals(fromBody)) {
            return fromBody;
        }
        return switch (status) {
            case 401 -> AUTH_REQUIRED_ERROR;
            case 402 -> OUT_OF_CREDITS_ERROR;
            case 429 -> RATE_LIMIT_ERROR;
            case 503 -> PROVIDER_ISSUE_ERROR;
            default -> "Alpha returned status " + status + ".";
        };
    }

    static String formatTurnFailureMessage(JSONObject obj) {
        if (obj == null) return TURN_FAILED;
        JSONObject nestedError = obj.optJSONObject("error");
        String failureKind = obj.optString("failureKind", "").trim().toLowerCase(Locale.ROOT);
        String planAction = obj.optString("planAction", "").trim().toLowerCase(Locale.ROOT);
        String cloudCode = obj.optString("cloudCode", "").trim().toLowerCase(Locale.ROOT);
        String code = firstNonBlank(
            obj.optString("code", ""),
            nestedError != null ? nestedError.optString("code", "") : "",
            nestedError == null ? obj.optString("error", "") : ""
        ).trim().toLowerCase(Locale.ROOT);
        String rawMessage = firstNonBlank(
            obj.optString("message", ""),
            nestedError != null ? nestedError.optString("message", "") : ""
        ).trim();
        long retryAfterMs = obj.optLong("retryAfterMs", -1L);

        String primaryKey = !failureKind.isEmpty() ? failureKind : code;
        if (isNoProviderKey(primaryKey) || isNoProviderKey(code)) {
            return NO_AI_PROVIDER_ERROR;
        }
        if (isAuthRequiredKey(primaryKey) || isAuthRequiredKey(code) || "sign-in".equals(planAction)) {
            return AUTH_REQUIRED_ERROR;
        }
        if (isCreditsKey(primaryKey) || isCreditsKey(cloudCode) || isCreditsKey(code) || "funding".equals(planAction)) {
            return OUT_OF_CREDITS_ERROR;
        }
        if ("limit_reached".equals(primaryKey) || "rate_limited".equals(primaryKey)
            || "limit_reached".equals(code) || "rate_limited".equals(code)) {
            if (retryAfterMs > 0L) {
                return "Too many requests right now. Try again in about " + formatRetryWait(retryAfterMs) + ".";
            }
            return RATE_LIMIT_ERROR;
        }
        if ("timeout".equals(primaryKey) || "timed_out".equals(primaryKey)) {
            return TURN_TIMEOUT_ERROR;
        }
        if ("missing_capability".equals(primaryKey)) {
            return MISSING_CAPABILITY_ERROR;
        }
        if ("aborted".equals(primaryKey)) {
            return TURN_ABORTED_ERROR;
        }
        if ("provider_issue".equals(primaryKey) || "provider_issue".equals(code)) {
            String classified = classifyRawErrorText(rawMessage);
            return classified != null ? classified : PROVIDER_ISSUE_ERROR;
        }

        String classified = classifyRawErrorText(rawMessage);
        if (classified != null) {
            return classified;
        }
        if (!rawMessage.isEmpty() && !rawMessage.equalsIgnoreCase("The turn did not complete")) {
            return rawMessage;
        }
        return TURN_FAILED;
    }

    private static boolean isNoProviderKey(String key) {
        return "no_provider".equals(key)
            || "no_model".equals(key)
            || "model_unavailable".equals(key)
            || "provider_not_configured".equals(key)
            || "no_ai_provider".equals(key);
    }

    private static boolean isAuthRequiredKey(String key) {
        return "credential_invalid".equals(key)
            || "unauthorized".equals(key)
            || "unauthenticated".equals(key)
            || "auth_required".equals(key)
            || "missing_api_key".equals(key)
            || "invalid_api_key".equals(key)
            || "cloud_unauthorized".equals(key);
    }

    private static boolean isCreditsKey(String key) {
        return "insufficient_credits".equals(key)
            || "allowance_exhausted".equals(key)
            || "out_of_funds".equals(key);
    }

    private static String classifyRawErrorText(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) return null;
        String lower = rawMessage.toLowerCase(Locale.ROOT);
        if (lower.contains("no ai provider")
            || lower.contains("no provider")
            || lower.contains("no model configured")
            || lower.contains("missing api key")) {
            return NO_AI_PROVIDER_ERROR;
        }
        if (lower.contains("401")
            || lower.contains("unauthorized")
            || lower.contains("unauthenticated")
            || lower.contains("not signed in")
            || lower.contains("invalid api key")
            || lower.contains("credential_invalid")) {
            return AUTH_REQUIRED_ERROR;
        }
        if (lower.contains("insufficient_credits")
            || lower.contains("out of credits")
            || lower.contains("allowance_exhausted")) {
            return OUT_OF_CREDITS_ERROR;
        }
        return null;
    }

    private static String formatRetryWait(long retryAfterMs) {
        long seconds = Math.max(1L, (retryAfterMs + 999L) / 1_000L);
        if (seconds < 90L) return seconds + "s";
        long minutes = Math.round(seconds / 60.0);
        if (minutes < 90L) return minutes + " min";
        return Math.round(minutes / 60.0) + " h";
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) return candidate;
        }
        return "";
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) return value == null ? "" : value;
        return value.substring(0, maxChars);
    }
}
