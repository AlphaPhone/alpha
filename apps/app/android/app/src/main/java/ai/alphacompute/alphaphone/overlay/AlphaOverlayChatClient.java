package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCoreSpeechHost;
import ai.alphacompute.alphaphone.SpokenDomainNormalizer;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlBridgeClient;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final long NAMED_CONTROL_TIMEOUT_MS = 12_000L;
    private static final long CHAT_TIMEOUT_MS = 180_000L;
    private static final String TURN_FAILED = "Alpha could not complete that turn.";
    private static final int MAX_CONTEXT_NODES = 24;
    private static final int APPROVED_CONTROL_OPS = 6;
    private static final long APPROVED_LEASE_MS = 60_000L;
    private static final String CONTROL_STATE_PATH = "/api/alpha/control/state";
    private static final String CONTROL_LEASE_PATH = "/api/alpha/control/lease";
    private static final String CONTROL_STOP_PATH = "/api/alpha/control/stop";
    private static final String CONTROL_INTERRUPT_PATH = "/api/alpha-control/interrupt";
    private static final String CONTROL_NAMED_PATH = "/api/alpha-control/named";
    private static final Pattern CONTROL_OPERATION = Pattern.compile("[a-z][a-z_]{0,47}");
    private static final int MAX_SCREEN_REQUEST_UNITS = 4_500;
    private static final Pattern NAMED_SCREEN_REQUEST = Pattern.compile(
        "(?i:please )?(?:(?i:press|tap|click) (\\S.{0,119})|(?i:fill) (\\S.{0,119}?) (?i:with) (\\S.*))"
    );
    private static final String SCREEN_UNAVAILABLE = "I couldn’t see the active app screen. Reopen Ask Alpha and try again.";
    private static final Pattern AOSP_HOME_REQUEST = Pattern.compile("(?i:(?:press|tap|click) Apps list|fill Search apps with \\S.*)");
    private static final Pattern SCREEN_REQUEST_BREAK = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final Pattern CHAT_PHRASE_PREFIX = Pattern.compile("^(?i:(?:please )?(?:press release|tap into|fill me in))\\b");
    private static final Pattern CONTROL_NODE_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final String NAMED_TARGET_UNAVAILABLE = "I couldn’t find that available control on the current app screen.";
    private static final String NAMED_ACTION_UNCONFIRMED = "I couldn’t confirm that action. Check the app before trying again.";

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
        void read(BooleanSupplier current, Consumer<AlphaNativeScreen.Description> reply);
    }

    record CoreScreenAccess(BooleanSupplier current, BooleanSupplier admittedOwnedApp, BooleanSupplier unsupportedAospHome,
        Consumer<AlphaCoreScreenTurn> run, Supplier<Runnable> yieldFocus) {}

    public record LeaseRequest(String packageName, long requestedAt, String requestedOp) {}

    public record LeaseConsent(LeaseRequest request, long servingEpoch, ScreenSnapshot source,
        BooleanSupplier sourceCurrent, Supplier<Runnable> reveal) {}

    record NamedPhoneUse(String kind, String label, String text) {
        String requestedOp() { return "press".equals(kind) ? "ui_click" : "ui_set_text"; }

        JSONObject request(String phase, String packageName) throws JSONException {
            return new JSONObject().put("phase", phase).put("packageName", packageName).put("kind", kind).put("label", label);
        }
    }

    public enum LeaseOutcome { GRANTED, REFUSED, UNKNOWN }

    public enum ControlStopOutcome { STOPPED, REFUSED, UNKNOWN }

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

    /** Callback receiving streamed assistant replies, microphone state, and control state updates. */
    public interface Listener {
        void onAssistantDelta(String accumulatedText);
        void onAssistantDone(String finalText, boolean spoken);
        void onAssistantError(String message);
        void onVoiceState(boolean listening, String statusText);
        default void onVoicePlaybackState(boolean speaking) {}
        void onLeaseRequested(LeaseConsent consent, String appLabel);
        default void onLeaseApproval(LeaseConsent consent, LeaseOutcome outcome) {}
        default void onControlStop(ControlStopOutcome outcome) {}
        void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps);
        default void onScreenReview(String title, String detail, Consumer<Boolean> choose) { choose.accept(false); }
    }

    /** Policy-gated screen context captured before expanding the Ask Alpha sheet. */
    public static final class ScreenSnapshot {
        public final String packageName;
        public final String appLabel;
        public final String webUri;
        public final boolean protectedScreen;
        public final boolean blockedTarget;
        public final String summary;
        public final int readableNodes;
        final int primaryWindowId;
        final AlphaAccessibilityService.PreparedObservation prepared;

        ScreenSnapshot(
            String packageName,
            String appLabel,
            String webUri,
            boolean protectedScreen,
            boolean blockedTarget,
            String summary,
            int readableNodes
        ) {
            this(packageName, appLabel, webUri, protectedScreen, blockedTarget, summary, readableNodes, -1);
        }

        ScreenSnapshot(String packageName, String appLabel, String webUri, boolean protectedScreen, boolean blockedTarget,
            String summary, int readableNodes, int primaryWindowId) {
            this(packageName, appLabel, webUri, protectedScreen, blockedTarget, summary, readableNodes, primaryWindowId, null);
        }

        private ScreenSnapshot(String packageName, String appLabel, String webUri, boolean protectedScreen, boolean blockedTarget,
            String summary, int readableNodes, int primaryWindowId, AlphaAccessibilityService.PreparedObservation prepared) {
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.webUri = webUri;
            this.protectedScreen = protectedScreen;
            this.blockedTarget = blockedTarget;
            this.summary = summary;
            this.readableNodes = readableNodes;
            this.primaryWindowId = primaryWindowId;
            this.prepared = prepared;
        }

        public boolean canShare() {
            return !protectedScreen && !blockedTarget && !packageName.isEmpty();
        }

        ScreenSnapshot withoutContent() {
            return new ScreenSnapshot(packageName, appLabel, null, protectedScreen, blockedTarget, "", 0);
        }
    }

    private final Context appContext;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaOverlayChatWorker");
        thread.setDaemon(true);
        return thread;
    });
    private final AlphaControlBridgeClient bridgeClient;
    private final AtomicReference<CompletableFuture<AgentChannel.Call>> activeCall = new AtomicReference<>();
    private final AtomicReference<AlphaCoreScreenTurn> activeCoreTurn = new AtomicReference<>();
    private final AtomicReference<Object> activeLeaseTurn = new AtomicReference<>();
    private final AtomicBoolean controlStopping = new AtomicBoolean(false);
    private final AtomicReference<Object> controlStateRead = new AtomicReference<>();
    private final AtomicReference<String> latestSpeechRequest = new AtomicReference<>();
    private final AtomicBoolean speaking = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object speechLock = new Object();
    private final Handler voiceHandler = new Handler(Looper.getMainLooper());

    private final SpeechDispatch speechDispatchOverride;
    private AlphaCoreSpeechHost speechHost;
    private volatile String conversationId = "";
    private volatile String conversationRoom = "";
    private volatile VoiceCapture voiceCapture;
    private volatile String foregroundAppMode = "standard";

    public AlphaOverlayChatClient(Context context, Listener listener) {
        this(context, listener, null);
    }

    AlphaOverlayChatClient(Context context, Listener listener, SpeechDispatch speechDispatchOverride) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
        this.bridgeClient = new AlphaControlBridgeClient(this.appContext);
        this.speechDispatchOverride = speechDispatchOverride;
    }

    /** Captures a policy-gated snapshot of the underlying application before sheet expansion. */
    public ScreenSnapshot captureUnderlyingScreen(boolean seeScreen) {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) {
            return new ScreenSnapshot("", "", null, false, false, "", 0);
        }
        String previousPackage = service.currentForegroundPackage();
        if (AlphaNativeScreen.isOwnedScreenPackage(previousPackage)) {
            return new ScreenSnapshot(previousPackage, resolveAppLabel(previousPackage), null, false, true, "", 0);
        }
        var prepared = seeScreen ? service.prepareOwnerObservation(120) : null;
        var obs = prepared == null ? service.peekObservation(false, 1) : prepared.observation();
        if (obs == null) {
            return new ScreenSnapshot("", "", null, false, false, "", 0);
        }
        String pkg = obs.packageName == null ? "" : obs.packageName.trim();
        boolean protectedScreen = obs.protection != AlphaControlPolicy.ScreenProtection.ScreenClear;
        boolean blocked = pkg.isEmpty() || AlphaNativeScreen.isOwnedScreenPackage(pkg)
            || AlphaControlPolicy.isBlockedTarget(pkg, obs.activityName);
        String label = resolveAppLabel(pkg);
        if (protectedScreen || blocked) {
            return new ScreenSnapshot(pkg, label, null, protectedScreen, blocked, "", 0);
        }
        if (prepared == null) {
            return new ScreenSnapshot(pkg, label, null, false, false, "", 0);
        }
        return summarizeExternalScreen(prepared, label);
    }

    private static ScreenSnapshot summarizeExternalScreen(AlphaAccessibilityService.PreparedObservation prepared, String label) {
        var obs = prepared.observation();
        StringBuilder summary = new StringBuilder("App: ").append(label);
        int readable = 0;
        List<AlphaAccessibilityService.SerializedNode> nodes = obs.nodes;
        if (nodes != null && !nodes.isEmpty()) {
            StringBuilder items = new StringBuilder();
            for (AlphaAccessibilityService.SerializedNode node : nodes) {
                if (node == null || node.sensitive) continue;
                String text = firstNonBlank(node.text, node.contentDescription, node.hintText);
                if (text.isEmpty()) continue;
                if (readable > 0) items.append(" | ");
                items.append(truncate(text, 120));
                readable++;
                if (readable >= MAX_CONTEXT_NODES) break;
            }
            if (readable > 0) {
                summary.append("\nVisible on screen: ").append(items);
            }
        }
        return new ScreenSnapshot(obs.packageName, label, obs.webUri, false, false, summary.toString(), readable, obs.primaryWindowId, prepared);
    }

    /** Sends a prompt over the resident agent UDS stream, optionally enriching with screen context and vision. */
    void sendPrompt(String rawPrompt, ScreenSnapshot screen, boolean seeScreen, boolean speakReply, NotesReader notes,
        CoreScreenAccess coreScreen, BooleanSupplier leaseSourceCurrent, Supplier<Runnable> reveal) {
        if (closed.get()) return;
        String prompt = rawPrompt == null ? "" : rawPrompt.trim();
        if (prompt.isEmpty()) return;
        cancelActiveTurn();
        Object leaseTurn = new Object();
        activeLeaseTurn.set(leaseTurn);
        BooleanSupplier current = () -> activeLeaseTurn.get() == leaseTurn;
        worker.execute(() -> {
            if (current.getAsBoolean()) runTurn(prompt, screen, seeScreen, speakReply, notes, coreScreen,
                current, () -> current.getAsBoolean() && leaseSourceCurrent.getAsBoolean(), reveal);
        });
    }

    /** Cancels any in-flight assistant stream. */
    public void cancelActiveTurn() {
        activeLeaseTurn.set(null);
        stopSpeech(latestSpeechRequest.getAndSet(null));
        AlphaCoreScreenTurn coreTurn = activeCoreTurn.getAndSet(null);
        if (coreTurn != null) coreTurn.end(AlphaCoreScreenTurn.End.FAILED, "");
        CompletableFuture<AgentChannel.Call> current = activeCall.getAndSet(null);
        if (current != null) current.thenAccept(AlphaOverlayChatClient::closeChatCall);
    }

    private static void closeChatCall(AgentChannel.Call call) {
        try {
            call.close();
        } catch (RuntimeException ignored) {
        }
    }

    /** Toggles push-to-talk voice dictation through headless {@link AlphaCoreSpeechHost}. */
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

    /** Grants the exact request the owner approved while its source is still current. */
    public void approveControlLease(LeaseConsent consent, BooleanSupplier current) {
        if (closed.get()) return;
        worker.execute(() -> {
            AgentChannel channel = AgentService.channel();
            LeaseOutcome outcome = LeaseOutcome.REFUSED;
            if (consent.reveal() == null) {
                outcome = approveControlLease(channel, consent, current);
            } else if (consentCurrent(channel, consent, current)) {
                Runnable restore = consent.reveal().get();
                if (restore != null) {
                    try {
                        var prepared = consent.source().prepared;
                        if (prepared.awaitFocusedCurrent(() -> consentCurrent(channel, consent, current))) {
                            outcome = approveControlLease(channel, consent,
                                () -> current.getAsBoolean() && prepared.isFocusedCurrent());
                        }
                    } finally {
                        restore.run();
                    }
                }
            }
            listener.onLeaseApproval(consent, outcome);
            refreshControlState();
        });
    }

    LeaseOutcome approveControlLease(AgentChannel channel, LeaseConsent consent, BooleanSupplier current) {
        boolean posted = false;
        try {
            if (!consentCurrent(channel, consent, current)) return LeaseOutcome.REFUSED;
            JSONObject state = controlState(channel);
            if (!canApproveLease(state, consent) || !consentCurrent(channel, consent, current)) return LeaseOutcome.REFUSED;
            LeaseRequest request = consent.request();
            byte[] body = new JSONObject().put("packageName", request.packageName()).put("requestedAt", request.requestedAt())
                .put("maxOps", APPROVED_CONTROL_OPS).put("durationMs", APPROVED_LEASE_MS)
                .toString().getBytes(StandardCharsets.UTF_8);
            posted = true;
            AgentChannel.Response response = channel.request(CallerKind.RENDERER, "POST", CONTROL_LEASE_PATH, body)
                .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (response == null || channel.policy().servingEpoch() != consent.servingEpoch()) return LeaseOutcome.UNKNOWN;
            if (response.status() >= 400 && response.status() < 500) return LeaseOutcome.REFUSED;
            return consentCurrent(channel, consent, current) && response.status() == 200 && response.body() != null
                && exactGrantedLease(new JSONObject(new String(response.body(), StandardCharsets.UTF_8)).optJSONObject("lease"), request)
                ? LeaseOutcome.GRANTED : LeaseOutcome.UNKNOWN;
        } catch (Exception failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            return posted ? LeaseOutcome.UNKNOWN : LeaseOutcome.REFUSED;
        }
    }

    private boolean consentCurrent(AgentChannel channel, LeaseConsent consent, BooleanSupplier current) {
        return consent != null && consent.servingEpoch() > 0 && channel.policy().servingEpoch() == consent.servingEpoch()
            && !closed.get() && consent.sourceCurrent().getAsBoolean() && current.getAsBoolean();
    }

    private static JSONObject controlState(AgentChannel channel) throws Exception {
        AgentChannel.Response response = channel.request(CallerKind.RENDERER, "GET", CONTROL_STATE_PATH, null)
            .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        return response == null || response.status() != 200 || response.body() == null
            ? null : new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
    }

    private static boolean canApproveLease(JSONObject state, LeaseConsent consent) {
        if (state == null || !state.has("pending") || !state.isNull("pending")
            || !Boolean.FALSE.equals(state.opt("needsReconcile")) || !"TakeoverNone".equals(state.opt("takeover"))
            || !("TierAccessibility".equals(state.opt("tier")) || "TierPrivileged".equals(state.opt("tier")))) return false;
        LeaseRequest request = consent.request();
        if (!request.equals(parseLeaseRequest(state.optJSONObject("leaseRequest")))) return false;
        JSONObject lease = state.optJSONObject("lease");
        JSONObject foreground = state.optJSONObject("foreground");
        if (lease == null || foreground == null || !inactiveLease(lease)
            || !"ScreenClear".equals(foreground.opt("protection")) || !"AllowedApp".equals(foreground.opt("targetKind"))) return false;
        ScreenSnapshot source = consent.source();
        return source.canShare() && source.packageName.equals(foreground.opt("packageName"))
            && !AlphaControlPolicy.isBlockedTarget(source.packageName, foreground.optString("activityName", ""))
            && (request.packageName().equals(source.packageName) || launchesApp(request.requestedOp()));
    }

    private static boolean exactGrantedLease(JSONObject lease, LeaseRequest request) {
        if (lease == null) return false;
        long now = System.currentTimeMillis();
        long expires = exactInteger(lease, "expiresAtMs");
        return "LeaseActive".equals(lease.opt("status")) && request.packageName().equals(lease.opt("packageName"))
            && "ModeForeground".equals(lease.opt("mode")) && exactInteger(lease, "displayId") == 0
            && exactInteger(lease, "leaseId") > 0 && exactInteger(lease, "maxOps") == APPROVED_CONTROL_OPS
            && exactInteger(lease, "usedOps") == 0 && expires > now && expires - now <= APPROVED_LEASE_MS;
    }

    private static long exactInteger(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        long parsed = ((Number) value).longValue();
        return parsed >= 0 && parsed <= 9_007_199_254_740_991L ? parsed : -1;
    }

    private static boolean launchesApp(String operation) {
        return "app_launch_package".equals(operation) || "app_open_url".equals(operation);
    }

    private static LeaseRequest parseLeaseRequest(JSONObject request) {
        if (request == null || !(request.opt("packageName") instanceof String pkg)
            || !(request.opt("requestedOp") instanceof String op) || !CONTROL_OPERATION.matcher(op).matches()
            || !AlphaControlPolicy.isValidPackageName(pkg) || AlphaControlPolicy.isBlockedTarget(pkg, "")
            || AlphaNativeScreen.isOwnedScreenPackage(pkg)) return null;
        long requestedAt = exactInteger(request, "requestedAt");
        return requestedAt > 0 ? new LeaseRequest(pkg, requestedAt, op) : null;
    }

    static LeaseRequest leaseRequest(JSONObject frame) {
        if (frame == null || !"done".equals(frame.opt("type")) || (frame.has("provisional") && !Boolean.FALSE.equals(frame.opt("provisional")))
            || !frame.optString("failureKind", "").isEmpty()) return null;
        JSONArray actions = frame.optJSONArray("actionResults");
        if (actions == null) return null;
        LeaseRequest result = null;
        for (int index = 0; index < actions.length(); index++) {
            JSONObject action = actions.optJSONObject(index);
            if (action == null || !"DEVICE_CONTROL".equals(action.opt("action"))) continue;
            JSONObject data = action.optJSONObject("data");
            if (data == null || Boolean.TRUE.equals(data.opt("untold")) || !"LEASE_REQUIRED".equals(data.opt("code"))) continue;
            LeaseRequest request = parseLeaseRequest(data.optJSONObject("leaseRequest"));
            if (request == null || result != null && !result.equals(request)) return null;
            result = request;
        }
        return result;
    }

    private boolean offerLease(AgentChannel channel, long epoch, ScreenSnapshot source, LeaseRequest request,
        BooleanSupplier current, BooleanSupplier ownerCurrent, Supplier<Runnable> reveal) {
        if (request == null || source == null || !source.canShare()) return false;
        BooleanSupplier sourceCurrent = () -> !closed.get() && channel.policy().servingEpoch() == epoch && ownerCurrent.getAsBoolean();
        LeaseConsent consent = new LeaseConsent(request, epoch, source, sourceCurrent, reveal);
        try {
            if (!consentCurrent(channel, consent, current)) return false;
            JSONObject state = controlState(channel);
            if (canApproveLease(state, consent) && consentCurrent(channel, consent, current)) {
                listener.onLeaseRequested(consent, resolveAppLabel(request.packageName()));
                return true;
            }
        } catch (Exception failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        return false;
    }

    /** Immediately halts any active device-control lease and pending operation. */
    public void cancelControl() {
        cancelControl(AgentService.channel());
    }

    void cancelControl(AgentChannel channel) {
        if (closed.get() || !controlStopping.compareAndSet(false, true)) return;
        activeLeaseTurn.set(null);
        controlStateRead.set(null);
        long epoch = channel.policy().servingEpoch();
        byte[] body = "{\"reason\":\"kill_switch\"}".getBytes(StandardCharsets.UTF_8);
        CompletableFuture<ControlStopOutcome> stop = postStop(channel, CallerKind.RENDERER, CONTROL_STOP_PATH, body);
        CompletableFuture<ControlStopOutcome> interrupt = postStop(channel, CallerKind.NATIVE, CONTROL_INTERRUPT_PATH, body);
        cancelActiveTurn();
        stop.thenCombine(interrupt, (resident, nativeReply) -> resident == nativeReply ? resident : ControlStopOutcome.UNKNOWN)
            .whenComplete((outcome, failure) -> {
                controlStopping.set(false);
                if (closed.get()) return;
                ControlStopOutcome actual = failure == null && epoch > 0 && channel.policy().servingEpoch() == epoch
                    ? outcome : ControlStopOutcome.UNKNOWN;
                listener.onControlStop(actual);
                if (actual == ControlStopOutcome.STOPPED) {
                    refreshControlState(channel);
                }
            });
    }

    private static CompletableFuture<ControlStopOutcome> postStop(AgentChannel channel, CallerKind caller, String path, byte[] body) {
        try {
            return channel.request(caller, "POST", path, body).handle((response, failure) ->
                failure == null ? stoppedControl(response) : ControlStopOutcome.UNKNOWN);
        } catch (RuntimeException unavailable) {
            return CompletableFuture.completedFuture(ControlStopOutcome.UNKNOWN);
        }
    }

    private static ControlStopOutcome stoppedControl(AgentChannel.Response response) {
        if (response == null) return ControlStopOutcome.UNKNOWN;
        if (response.status() >= 400 && response.status() < 500) return ControlStopOutcome.REFUSED;
        if (response.status() != 200 || response.body() == null) return ControlStopOutcome.UNKNOWN;
        try {
            JSONObject state = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
            JSONObject lease = state.optJSONObject("lease");
            if (Boolean.TRUE.equals(state.opt("killed")) && state.has("pending") && state.isNull("pending")
                && state.has("leaseRequest") && state.isNull("leaseRequest") && lease != null
                && inactiveLease(lease)
                && "ModeForeground".equals(lease.opt("mode")) && exactInteger(lease, "displayId") == 0) {
                return ControlStopOutcome.STOPPED;
            }
        } catch (JSONException malformed) {
            return ControlStopOutcome.UNKNOWN;
        }
        return ControlStopOutcome.UNKNOWN;
    }

    private static boolean inactiveLease(JSONObject lease) {
        return "LeaseInactive".equals(lease.opt("status")) || "LeaseRevoked".equals(lease.opt("status"));
    }

    private void publishControlState(JSONObject state) {
        JSONObject lease = state == null ? null : state.optJSONObject("lease");
        if (lease == null) return;
        boolean active = "LeaseActive".equals(lease.opt("status"));
        if (!active && !inactiveLease(lease)) return;
        String pkg = lease.optString("packageName", "");
        listener.onControlState(active, pkg, resolveAppLabel(pkg), lease.optInt("usedOps", 0),
            lease.optInt("maxOps", APPROVED_CONTROL_OPS));
    }

    private void refreshControlState(AgentChannel channel) {
        long epoch = channel.policy().servingEpoch();
        if (closed.get() || epoch <= 0 || controlStopping.get()) return;
        Object read = new Object();
        controlStateRead.set(read);
        channel.request(CallerKind.RENDERER, "GET", CONTROL_STATE_PATH, null).thenAccept(response -> {
            if (closed.get() || controlStopping.get() || controlStateRead.get() != read
                || channel.policy().servingEpoch() != epoch || response == null
                || response.status() != 200 || response.body() == null) return;
            try {
                publishControlState(new JSONObject(new String(response.body(), StandardCharsets.UTF_8)));
            } catch (JSONException malformed) {
            }
        });
    }

    /** Polls the resident agent's current device-control lease and pending operation state. */
    public void refreshControlState() {
        refreshControlState(AgentService.channel());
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

    /** Returns true while voice capture or spoken reply playback is active. */
    public boolean isVoiceActivityActive() {
        return voiceCapture != null || speaking.get();
    }

    /** Explicitly stops any active voice capture and spoken reply playback. */
    public void stopActiveVoiceSession() {
        retireVoiceCapture();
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
        onVoiceThread(() -> voiceCapture = null);
        cancelActiveTurn();
        synchronized (speechLock) {
            if (speechHost != null) {
                speechHost.close();
                speechHost = null;
            }
        }
        bridgeClient.disconnect();
        worker.shutdownNow();
    }

    private void runTurn(String prompt, ScreenSnapshot screen, boolean seeScreen, boolean speakReply, NotesReader notes,
        CoreScreenAccess coreScreen, BooleanSupplier turnCurrent, BooleanSupplier leaseSourceCurrent, Supplier<Runnable> reveal) {
        try {
            boolean readingScreen = AlphaIpcContract.isExplicitScreenRead(prompt);
            if (readingScreen && !seeScreen) {
                finishLocal("Turn on See screen to describe the active app screen.", speakReply);
                return;
            }
            if (readingScreen && notes == null && (screen == null || !screen.canShare())) {
                finishLocal(SCREEN_UNAVAILABLE, speakReply);
                return;
            }
            String unsupported = coreScreen != null && coreScreen.current().getAsBoolean()
                && coreScreen.unsupportedAospHome().getAsBoolean() ? unsupportedAospHomeReply(prompt, seeScreen) : null;
            if (unsupported != null) {
                finishLocal(unsupported, speakReply);
                return;
            }
            if (readingScreen && screen != null && screen.canShare()
                && (coreScreen == null || !coreScreen.admittedOwnedApp().getAsBoolean())) {
                String observed = readExternalScreen(screen, leaseSourceCurrent, reveal);
                if (turnCurrent.getAsBoolean()) finishLocal(observed, speakReply);
                return;
            }
            if (readingScreen && notes != null) {
                BooleanSupplier current = () -> !closed.get() && turnCurrent.getAsBoolean() && coreScreen != null
                    && coreScreen.current().getAsBoolean() && coreScreen.admittedOwnedApp().getAsBoolean();
                var shown = readNativeOffer(notes, current);
                if (!closed.get() && turnCurrent.getAsBoolean()) {
                    boolean visible = shown != null && current.getAsBoolean()
                        && shown.current().getAsBoolean() && !shown.summary().isBlank();
                    finishLocal(visible ? shown.summary() : SCREEN_UNAVAILABLE, speakReply);
                }
                return;
            }
            AlphaVoiceInteractionService.ensureResidentAgentStarted(appContext);
            AgentChannel channel = AgentService.channel();
            long epoch = channel.policy().servingEpoch();
            AlphaNativeScreen.Description description = seeScreen && notes != null
                ? readResidentNotes(channel, epoch, notes, turnCurrent) : null;
            if (!readingScreen && description != null && description.current().getAsBoolean() && epoch == channel.policy().servingEpoch()) {
                JSONObject shown = description.metadata().optJSONObject("screen");
                JSONArray controls = shown == null ? null : shown.optJSONArray("controls");
                if (coreScreen != null && controls != null && controls.length() > 0 && coreScreen.current().getAsBoolean()) {
                    String convId = ensureConversationId();
                    if (!convId.isEmpty() && !conversationRoom.isEmpty() && runCoreScreen(convId, prompt, speakReply, epoch, channel, coreScreen)) return;
                }
            }
            boolean ownedScreen = coreScreen != null && coreScreen.admittedOwnedApp().getAsBoolean();
            if (!ownedScreen && screen != null && screen.blockedTarget && AlphaNativeScreen.isOwnedScreenPackage(screen.packageName)) {
                ownedScreen = AlphaIpcContract.hasCoreSignature(appContext, screen.packageName);
            }
            String unavailable = missingOwnedScreenReply(prompt, ownedScreen, seeScreen);
            if (unavailable != null) {
                finishLocal(unavailable, speakReply);
                return;
            }
            NamedPhoneUse named = namedPhoneUse(prompt);
            if (named != null && !ownedScreen && description == null) {
                runNamedPhoneUse(channel, named, screen, seeScreen, speakReply, turnCurrent, leaseSourceCurrent,
                    AlphaOverlayChatClient::peekNamedWindow,
                    current -> AlphaControlRuntimeBridge.publishNamedObservation(current.prepared(), current.live()), reveal);
                return;
            }
            JSONObject payload = null;
            if (!readingScreen && description != null && description.current().getAsBoolean() && epoch == channel.policy().servingEpoch()) {
                payload = new JSONObject().put("text", prompt).put("metadata", description.metadata());
            } else if (!readingScreen || !ownedScreen) {
                var visible = screen != null && screen.prepared != null && !screen.prepared.isCurrent() ? screen.withoutContent() : screen;
                payload = existingTurnPayload(prompt, visible, seeScreen, readingScreen);
            }
            if (payload == null) {
                finishLocal(SCREEN_UNAVAILABLE, speakReply);
                return;
            }
            String convId = ensureConversationId();
            if (convId.isEmpty()) {
                listener.onAssistantError("Alpha agent is starting up. Try again in a moment.");
                return;
            }
            streamTurn(channel, convId, payload.toString().getBytes(StandardCharsets.UTF_8), seeScreen ? screen : null, speakReply,
                new StreamedReply(prompt), CHAT_TIMEOUT_MS, leaseSourceCurrent);
        } catch (Exception failed) {
            Log.w(TAG, "Overlay turn failed: " + failed.getMessage());
            listener.onAssistantError("Could not reach Alpha right now.");
        }
    }

    private String readExternalScreen(ScreenSnapshot source, BooleanSupplier current, Supplier<Runnable> reveal) {
        if (!current.getAsBoolean() || source.prepared == null || reveal == null) return SCREEN_UNAVAILABLE;
        Runnable restore = reveal.get();
        if (restore == null) return SCREEN_UNAVAILABLE;
        try {
            var prepared = source.prepared.readFocused(current, 120);
            var shown = prepared == null ? null : summarizeExternalScreen(prepared, source.appLabel);
            String status = shown == null ? "window_changed" : shown.readableNodes == 0 ? "no_visible_text" : "available";
            Log.d(TAG, "event=external_screen_read status=" + status);
            return shown != null && shown.readableNodes > 0 && prepared.isFocusedCurrent() && current.getAsBoolean()
                ? shown.summary : SCREEN_UNAVAILABLE;
        } finally {
            restore.run();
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

    static String missingOwnedScreenReply(String prompt, boolean ownedScreen, boolean seeScreen) {
        if (!ownedScreen || prompt.length() > MAX_SCREEN_REQUEST_UNITS
            || SCREEN_REQUEST_BREAK.matcher(prompt).find() || CHAT_PHRASE_PREFIX.matcher(prompt).find()
            || !NAMED_SCREEN_REQUEST.matcher(prompt).matches()) return null;
        return seeScreen ? SCREEN_UNAVAILABLE : "Turn on See screen to use the app’s controls.";
    }

    static NamedPhoneUse namedPhoneUse(String prompt) {
        if (SCREEN_REQUEST_BREAK.matcher(prompt).find() || CHAT_PHRASE_PREFIX.matcher(prompt).find()) return null;
        var match = NAMED_SCREEN_REQUEST.matcher(prompt);
        if (!match.matches()) return null;
        if (match.group(1) != null) return new NamedPhoneUse("press", match.group(1).strip(), null);
        return new NamedPhoneUse("fill", match.group(2).strip(), match.group(3));
    }

    private static AlphaAccessibilityService.CapturedObservation peekNamedWindow() {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        return service == null ? null : service.peekObservation(false, 1);
    }

    private static boolean clearNamedApp(ScreenSnapshot source, AlphaAccessibilityService.CapturedObservation current) {
        return source != null && source.canShare() && source.primaryWindowId >= 0 && current != null
            && source.packageName.equals(current.packageName) && current.protection == AlphaControlPolicy.ScreenProtection.ScreenClear
            && !AlphaControlPolicy.isBlockedTarget(source.packageName, current.activityName);
    }

    private static boolean exactNamedWindow(ScreenSnapshot source, AlphaAccessibilityService.CapturedObservation current) {
        return clearNamedApp(source, current) && current.primaryWindowId == source.primaryWindowId;
    }

    record NamedPublication(AlphaAccessibilityService.PreparedObservation prepared, BooleanSupplier live) {}

    void runNamedPhoneUse(AgentChannel channel, NamedPhoneUse named, ScreenSnapshot source, boolean seeScreen, boolean speakReply,
        BooleanSupplier turnCurrent, BooleanSupplier sheetCurrent, Supplier<AlphaAccessibilityService.CapturedObservation> observation,
        Function<NamedPublication, CompletableFuture<Integer>> publish, Supplier<Runnable> reveal) {
        long epoch = channel.policy().servingEpoch();
        BooleanSupplier turn = () -> !closed.get() && !controlStopping.get() && epoch == channel.policy().servingEpoch()
            && turnCurrent.getAsBoolean();
        if (!turn.getAsBoolean()) return;
        if (!seeScreen) {
            finishLocal("Turn on See screen to use the app’s controls.", speakReply);
            return;
        }
        if (source == null || !source.canShare() || source.primaryWindowId < 0 || AlphaNativeScreen.isOwnedScreenPackage(source.packageName)
            || AlphaControlPolicy.isBlockedTarget(source.packageName, "")) {
            finishLocal(SCREEN_UNAVAILABLE, speakReply);
            return;
        }
        if (named.text() != null && named.text().length() > 4_096) {
            finishLocal("I can fill up to 4,096 characters at once.", speakReply);
            return;
        }
        BooleanSupplier owner = () -> turn.getAsBoolean() && sheetCurrent.getAsBoolean();
        String reply = "Phone Use is unavailable right now.";
        if (epoch > 0) {
            Runnable restore = reveal == null || source.prepared == null ? null : reveal.get();
            try {
                var prepared = restore == null ? source.prepared : source.prepared.refreshFocused(owner, 120);
                BooleanSupplier current = () -> owner.getAsBoolean() && (prepared == null
                    ? reveal == null && exactNamedWindow(source, observation.get()) : prepared.isFocusedCurrent());
                reply = reveal != null && (restore == null || prepared == null) ? SCREEN_UNAVAILABLE
                    : namedPhoneUseReply(channel, named, source, epoch, turn, current, owner, observation,
                        () -> publish.apply(new NamedPublication(prepared, current)), reveal);
            } finally {
                if (restore != null) restore.run();
            }
        }
        if (turn.getAsBoolean()) {
            finishLocal(reply, speakReply);
            refreshControlState(channel);
        }
    }

    private String namedPhoneUseReply(AgentChannel channel, NamedPhoneUse named, ScreenSnapshot source, long epoch,
        BooleanSupplier turn, BooleanSupplier current, BooleanSupplier owner, Supplier<AlphaAccessibilityService.CapturedObservation> observation,
        Supplier<CompletableFuture<Integer>> publish, Supplier<Runnable> reveal) {
        boolean dispatched = false;
        try {
            if (!current.getAsBoolean()) return SCREEN_UNAVAILABLE;
            var publication = publish.get();
            int published;
            try {
                published = publication.get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } finally {
                publication.cancel(false);
            }
            if (published <= 0 || !current.getAsBoolean()) return SCREEN_UNAVAILABLE;
            JSONObject probe = named.request("probe", source.packageName).put("snapshotId", published);
            JSONObject offer = postNamedControl(channel, probe, CONTROL_TIMEOUT_MS);
            if (!current.getAsBoolean()) return SCREEN_UNAVAILABLE;
            if (offer == null) return "Phone Use is unavailable right now.";
            if ("approval-required".equals(offer.opt("status"))) {
                LeaseRequest request = parseLeaseRequest(offer.optJSONObject("request"));
                return request != null && source.packageName.equals(request.packageName()) && named.requestedOp().equals(request.requestedOp())
                    && offerLease(channel, epoch, source, request, current, owner, reveal)
                    ? "Allow Phone Use, then repeat your request." : "I couldn’t open Phone Use approval.";
            }
            if (!"ready".equals(offer.opt("status"))) return namedRefusal(offer);
            long snapshot = exactInteger(offer, "snapshotId");
            long lease = exactInteger(offer, "leaseId");
            if (snapshot != published || lease <= 0 || !(offer.opt("nodeId") instanceof String nodeId)
                || !CONTROL_NODE_ID.matcher(nodeId).matches()) return NAMED_TARGET_UNAVAILABLE;
            JSONObject operation = named.request("act", source.packageName).put("snapshotId", snapshot).put("leaseId", lease).put("nodeId", nodeId);
            if (named.text() != null) operation.put("text", named.text());
            if (!current.getAsBoolean()) return SCREEN_UNAVAILABLE;
            dispatched = true;
            JSONObject receipt = postNamedControl(channel, operation, NAMED_CONTROL_TIMEOUT_MS);
            if (!turn.getAsBoolean() || receipt == null) return NAMED_ACTION_UNCONFIRMED;
            if ("refused".equals(receipt.opt("status"))) return namedRefusal(receipt);
            if (!"done".equals(receipt.opt("status")) || exactInteger(receipt, "postSnapshotId") <= snapshot) return NAMED_ACTION_UNCONFIRMED;
            boolean press = "press".equals(named.kind());
            var shown = observation.get();
            if (!clearNamedApp(source, shown) || shown.primaryWindowId < 0 || (!press && shown.primaryWindowId != source.primaryWindowId)) {
                return NAMED_ACTION_UNCONFIRMED;
            }
            return Boolean.TRUE.equals(receipt.opt(press ? "pressAccepted" : "textVerified")) && !receipt.has(press ? "textVerified" : "pressAccepted")
                ? press ? "Android accepted the button press." : "Filled the field." : NAMED_ACTION_UNCONFIRMED;
        } catch (Exception failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            return dispatched ? NAMED_ACTION_UNCONFIRMED : "Phone Use is unavailable right now.";
        }
    }

    private static JSONObject postNamedControl(AgentChannel channel, JSONObject body, long timeoutMs) throws Exception {
        AgentChannel.Response response = channel.request(CallerKind.NATIVE, "POST", CONTROL_NAMED_PATH,
            body.toString().getBytes(StandardCharsets.UTF_8)).get(timeoutMs, TimeUnit.MILLISECONDS);
        if (response == null || response.body() == null) return null;
        JSONObject result = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
        return response.status() == 200 || (response.status() >= 400 && response.status() < 500 && "refused".equals(result.opt("status")))
            ? result : null;
    }

    private static String namedRefusal(JSONObject refusal) {
        return switch (refusal.optString("code")) {
            case "NAMED_PRESS_UNCONFIRMED", "TEXT_FILL_UNCONFIRMED", "NAMED_CONTROL_INTERRUPTED",
                "NAMED_PRESS_INTERRUPTED", "TEXT_FILL_INTERRUPTED" -> NAMED_ACTION_UNCONFIRMED;
            case "STALE_SNAPSHOT", "STALE_LEASE", "PROTECTED_SCREEN" -> SCREEN_UNAVAILABLE;
            case "CONTROL_TIER_UNAVAILABLE" -> "Phone Use requires Alpha’s Android accessibility service.";
            default -> NAMED_TARGET_UNAVAILABLE;
        };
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

    JSONObject existingTurnPayload(String prompt, ScreenSnapshot screen, boolean seeScreen, boolean readingScreen) throws JSONException {
        if (!seeScreen || screen == null || !screen.canShare()) {
            return readingScreen ? null : new JSONObject().put("text", prompt);
        }
        String vision = shouldAttachVisionDescription(prompt) ? describeCurrentScreen(screen) : "";
        if (readingScreen && screen.readableNodes == 0 && vision.isEmpty()) return null;
        String context = screen.summary;
        if (!vision.isEmpty()) context += (context.isEmpty() ? "" : "\n") + "Visual description: " + vision;
        String text = context.isEmpty() ? prompt : "[Screen context]\n" + context + "\n[/Screen context]\n\n" + prompt;
        JSONObject meta = new JSONObject()
            .put("packageName", screen.packageName)
            .put("appLabel", screen.appLabel)
            .put("appMode", foregroundAppMode);
        if (screen.webUri != null) meta.put("webUri", screen.webUri);
        return new JSONObject().put("text", text).put("metadata", new JSONObject().put("overlayContext", meta));
    }

    private AlphaNativeScreen.Description readResidentNotes(AgentChannel channel, long epoch, NotesReader notes, BooleanSupplier current)
        throws InterruptedException {
        if (epoch <= 0) return null;
        try {
            AgentChannel.Response status = channel.request(CallerKind.RENDERER, "GET", "/api/status", null)
                .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (channel.policy().servingEpoch() != epoch || status == null || status.status() != 200 || status.body() == null
                || !(new JSONObject(new String(status.body(), StandardCharsets.UTF_8)).opt("serverInstanceId") instanceof String instance)
                || instance.isEmpty()) return null;
            return readNativeOffer(notes, current);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            return null;
        }
    }

    private AlphaNativeScreen.Description readNativeOffer(NotesReader notes, BooleanSupplier current) throws InterruptedException {
        if (!current.getAsBoolean()) return null;
        try {
            CompletableFuture<AlphaNativeScreen.Description> offered = new CompletableFuture<>();
            notes.read(current, offered::complete);
            return offered.get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            return null;
        }
    }

    private String ensureConversationId() throws Exception {
        if (!conversationId.isEmpty()) return conversationId;
        AgentChannel.Response created = AgentService.channel()
            .request(CallerKind.RENDERER, "POST", "/api/conversations", "{}".getBytes(StandardCharsets.UTF_8))
            .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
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

    private static boolean shouldAttachVisionDescription(String prompt) {
        String lower = prompt.toLowerCase(Locale.ROOT);
        return lower.contains("on my screen")
            || lower.contains("describe this")
            || lower.contains("describe the screen")
            || lower.contains("what do you see")
            || lower.contains("look at my screen")
            || lower.contains("screenshot");
    }

    private String describeCurrentScreen(ScreenSnapshot screen) {
        if (screen == null || !screen.canShare()) return "";
        AlphaAccessibilityService active = AlphaAccessibilityService.live();
        if (active != null) {
            String previous = active.currentForegroundPackage();
            if (AlphaNativeScreen.isOwnedScreenPackage(previous)) return "";
        }
        try {
            AlphaLocalInferenceHost host = AlphaLocalInferenceHost.shared(appContext);
            if (!host.isVisionAvailable()) return "";
            byte[] jpeg = captureScreenJpeg();
            if (jpeg == null || jpeg.length == 0) return "";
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
        StreamedReply reply, long timeoutMs, BooleanSupplier leaseSourceCurrent) throws Exception {
        long epoch = channel.policy().servingEpoch();
        ByteArrayOutputStream sseRemainder = new ByteArrayOutputStream();
        AtomicBoolean terminalReported = new AtomicBoolean(false);
        String path = "/api/conversations/" + convId + "/messages/stream";
        Object lock = new Object();
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        CompletableFuture<AgentChannel.Call> opened = new CompletableFuture<>();
        activeCall.set(opened);
        AgentChannel.Call call;
        try {
            call = channel.requestStream(CallerKind.RENDERER, "POST", path, body, Map.of(), new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {
                    if (status >= 400 && terminalReported.compareAndSet(false, true)) {
                        listener.onAssistantError("Alpha returned status " + status + ".");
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
                    boolean ended = outcome != null && (outcome.kind() == OutcomeKind.END || outcome.kind() == OutcomeKind.RESPONSE);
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
                    activeCall.compareAndSet(opened, null);
                    if (terminalReported.compareAndSet(false, true)) {
                        if (!ended && finalText.isEmpty()) {
                            listener.onAssistantError(TURN_FAILED);
                        } else {
                            if (speakReply && !finalText.isEmpty()) speakText(finalText);
                            listener.onAssistantDone(finalText, speakReply && !finalText.isEmpty());
                        }
                    }
                    if (ended) refreshControlState();
                    done.complete(ended);
                }
            });
        } catch (RuntimeException failed) {
            activeCall.compareAndSet(opened, null);
            opened.completeExceptionally(failed);
            throw failed;
        }
        opened.complete(call);
        boolean complete = false;
        try {
            complete = done.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            synchronized (lock) {
                if (terminalReported.compareAndSet(false, true)) {
                    String partial = reply.words.toString().trim();
                    listener.onAssistantError(partial.isEmpty() ? TURN_FAILED : partial + "\n\n" + TURN_FAILED);
                }
            }
        } finally {
            activeCall.compareAndSet(opened, null);
            closeChatCall(call);
        }
        if (complete) offerLease(channel, epoch, screen, reply.leaseRequest, leaseSourceCurrent, leaseSourceCurrent, null);
    }

    static final class StreamedReply {
        private static final Pattern QUIET = Pattern.compile("\\b(?:quietly|silently|in silence|without (?:speaking|saying anything|(?:an? |any )?(?:acknowledg(?:e)?ment|cue|narration|commentary))|no (?:acknowledg(?:e)?ment|cue|narration|commentary)|(?:do not|don['’]t) (?:acknowledge|narrate|say anything))\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        final boolean quiet;
        final StringBuilder words = new StringBuilder();
        int stepCount;
        String activity = "";
        boolean acknowledged;
        boolean ranTool;
        boolean ready;
        boolean done;
        LeaseRequest leaseRequest;

        StreamedReply(String prompt) {
            quiet = QUIET.matcher(prompt).find();
        }

        String nextActivity(JSONArray steps) {
            if (steps == null || steps.length() <= stepCount) return "";
            stepCount = steps.length();
            if (stepCount < 2) return "";
            for (int index = 0; index < stepCount; index++) {
                JSONObject step = steps.optJSONObject(index);
                if (step == null) return "";
                String status = step.optString("status");
                if (index == stepCount - 1 ? !"running".equals(status) : !List.of("done", "not_done", "proposed").contains(status)) return "";
            }
            JSONObject previous = steps.optJSONObject(stepCount - 2);
            JSONObject next = steps.optJSONObject(stepCount - 1);
            String outcome = switch (previous.optString("status")) {
                case "not_done" -> "That step didn’t finish.";
                case "proposed" -> "VIEWS".equals(previous.optString("name")) ? "The view is ready to open." : "I’ve prepared that action.";
                default -> "I’ve finished that step.";
            };
            String nextLabel = next.optString("label");
            String intent = "work on the next step";
            if (nextLabel.startsWith("Using ") && nextLabel.length() > 6) {
                intent = ("VIEWS".equals(next.optString("name")) ? "open " : "work in ") + nextLabel.substring(6);
            }
            return outcome + " Next I’ll " + intent + ".";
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
            listener.onAssistantError(firstNonBlank(obj.optString("message", ""), TURN_FAILED));
            return true;
        }
        if (obj.optBoolean("provisional", false)) return false;
        boolean acknowledgment = "acknowledgment".equals(type);
        if (acknowledgment || "steps".equals(type)) {
            if (reply.quiet || reply.ready || reply.words.length() != 0) return false;
            String words = acknowledgment ? obj.optString("text", "").trim() : reply.nextActivity(obj.optJSONArray("steps"));
            if (words.isEmpty()) return false;
            if (acknowledgment && (reply.acknowledged || reply.ranTool || reply.stepCount != 0 || words.length() > 120)) return false;
            if (acknowledgment) reply.acknowledged = true;
            reply.activity = words;
            listener.onAssistantDelta(words);
            if (speakReply) speakText(words);
            return false;
        }
        if ("tool".equals(type)) reply.ranTool = true;
        boolean done = "done".equals(type) || "message".equals(type) || "final".equals(type);
        if (done || "reply_ready".equals(type)) {
            reply.ready = true;
            reply.done = done;
            if (done && screen != null && screen.canShare()) reply.leaseRequest = leaseRequest(obj);
            String full = firstNonBlank(obj.optString("fullText", ""), obj.optString("text", ""), obj.optString("content", ""), extractNestedText(obj));
            if (obj.has("fullText") || !full.isEmpty()) {
                reply.words.setLength(0);
                reply.words.append(full);
                listener.onAssistantDelta(full);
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
        return false;
    }

    private AlphaCoreSpeechHost ensureSpeechHost() {
        synchronized (speechLock) {
            if (speechHost == null) {
                speechHost = new AlphaCoreSpeechHost(appContext, (pluginName, eventName, data) -> {});
            }
            return speechHost;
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
        voiceCapture = capture;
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

    void speakText(String text) {
        if (closed.get() || text == null || text.isBlank()) return;
        SpeechDispatch dispatcher = speechDispatch();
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
        dispatcher.dispatch(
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
                dispatcher.dispatch(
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
            },
            (code, message) -> {
                if (requestId.equals(latestSpeechRequest.get())) setSpeakingState(false);
            }
        );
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
