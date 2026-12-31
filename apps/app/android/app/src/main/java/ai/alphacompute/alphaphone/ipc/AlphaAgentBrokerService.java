package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaRecordsRecovery;
import ai.alphacompute.alphaphone.AlphaLocalPiiChoice;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.Agenda;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.alphaphone.linux.AlphaLinuxLoopbackBridge;
import ai.alphacompute.alphaphone.overlay.AlphaBrokerTurnBridge;
import ai.alphacompute.alphaphone.overlay.AlphaControlUpgrade;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController;
import ai.alphacompute.alphaphone.signal.SignalDeviceSync;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider.Source;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaAgentBroker;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.alphacompute.ipc.PfdStreams;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import ai.eliza.os.agent.ChannelPolicy.Topic;
import ai.eliza.os.agent.RouteGate;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Signature-protected Binder broker forwarding suite requests, streams, and feeds into {@link AgentService#channel()}. */
public final class AlphaAgentBrokerService extends Service {
    private static final String TAG = "AlphaAgentBroker";
    private static final String ARCHIVE_RECOVERY_PREFIX = "archiveRecovery:";
    private static final String OS_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    private static final String SIGNAL_SYNC = "/api/signal/account/sync";
    private static final String SIGNAL_PACKAGE = "ai.alphacompute.native.signal";
    private static final String CLIENT_ID_HEADER = "x-elizaos-client-id";
    private static final String ENROLLMENT_KEY_HEADER = "x-eliza-device-key";
    private static final Pattern DEVICE_HEADER_PATTERN = Pattern.compile("^x-eliza-device-(?:[a-z0-9]+-)*([a-z0-9]+)$");
    private static final Pattern PRINTABLE_HEADER_VALUE = Pattern.compile("^[\\x20-\\x7e]*$");
    private static final Pattern ENROLLMENT_KEY_VALUE = Pattern.compile("^[a-f0-9]{64}$");
    private static final Set<String> DEVICE_CREDENTIAL_WORDS = Set.of("key", "token", "secret", "password", "signature");

    static boolean isLocalLlmEvictAllowed(AlphaSuitePolicy suitePolicy, String callingPkg) {
        return suitePolicy != null
            && callingPkg != null
            && (suitePolicy.isLifecycleCommandAllowed(callingPkg) || OS_SETTINGS_PACKAGE.equals(callingPkg));
    }

    /** True when {@code callingPkg} may manage the opt-in AVF Linux loopback bridge and read its token. */
    public static boolean isLinuxBridgeControlAllowed(AlphaSuitePolicy suitePolicy, String callingPkg) {
        return isLocalLlmEvictAllowed(suitePolicy, callingPkg);
    }

    /** Executes an owner/settings-restricted AVF Linux loopback bridge control command. */
    public static String executeLinuxBridgeCommand(
        Context context,
        AlphaSuitePolicy suitePolicy,
        String callingPkg,
        String command
    ) {
        return executeLinuxBridgeCommand(
            context,
            suitePolicy,
            callingPkg,
            command,
            name -> context.getApplicationContext().getAssets().open(name)
        );
    }

    /** Executes an owner/settings-restricted AVF Linux loopback bridge control command with an explicit asset opener. */
    public static String executeLinuxBridgeCommand(
        Context context,
        AlphaSuitePolicy suitePolicy,
        String callingPkg,
        String command,
        AlphaLinuxLoopbackBridge.AssetOpener cliAssets
    ) {
        if (!isLinuxBridgeControlAllowed(suitePolicy, callingPkg)) {
            throw new SecurityException("Linux bridge control not permitted for " + callingPkg);
        }
        AlphaLinuxLoopbackBridge bridge = AlphaLinuxLoopbackBridge.shared(context);
        try {
            return switch (command) {
                case "linuxBridgeStatus" -> bridge.statusJson(cliAssets).toString();
                case "linuxBridgeStart" -> {
                    AlphaLinuxLoopbackBridge.BridgeSession session = bridge.startSession();
                    yield new JSONObject()
                        .put("ok", true)
                        .put("running", true)
                        .put("port", session.port())
                        .put("baseUrl", session.baseUrl())
                        .put("bearerToken", session.bearerToken())
                        .toString();
                }
                case "linuxBridgeStop" -> {
                    AlphaLinuxLoopbackBridge.stopIfRunning();
                    yield bridge.statusJson(cliAssets).toString();
                }
                case "linuxBridgeRotateToken" -> {
                    try {
                        AlphaLinuxLoopbackBridge.BridgeSession session = bridge.rotateSession();
                        yield new JSONObject()
                            .put("ok", true)
                            .put("running", true)
                            .put("port", session.port())
                            .put("baseUrl", session.baseUrl())
                            .put("bearerToken", session.bearerToken())
                            .toString();
                    } catch (IllegalStateException stopped) {
                        yield new JSONObject()
                            .put("ok", false)
                            .put("code", "NOT_RUNNING")
                            .put("error", "Linux loopback bridge is not running")
                            .toString();
                    }
                }
                case "linuxBridgeCliScript" -> new JSONObject()
                    .put("ok", true)
                    .put("asset", AlphaLinuxLoopbackBridge.CLI_ASSET_NAME)
                    .put("script", AlphaLinuxLoopbackBridge.readBundledCliScript(cliAssets))
                    .toString();
                default -> throw new IllegalArgumentException("Unsupported Linux bridge command: " + command);
            };
        } catch (IOException failed) {
            try {
                return new JSONObject()
                    .put("ok", false)
                    .put("code", "BRIDGE_IO_ERROR")
                    .put("error", failed.getMessage() == null ? "Linux bridge I/O error" : failed.getMessage())
                    .toString();
            } catch (JSONException impossible) {
                return "{\"ok\":false,\"code\":\"BRIDGE_IO_ERROR\"}";
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private enum Kind { CALL, FEED, STATUS, READ_REPLY }

    private static final String ASSISTANT = AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE;
    private static final String READ_UUID = "[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}";
    private static final Pattern READ_SUB = Pattern.compile("assistant-read-" + READ_UUID);
    private static final Pattern READ_CALL = Pattern.compile("msg-" + READ_UUID);

    static boolean admitsReadSubscription(String pkg, String sub, String call) {
        return ASSISTANT.equals(pkg) && sub != null && READ_SUB.matcher(sub).matches()
            && call != null && READ_CALL.matcher(call).matches();
    }

    private final class ActiveHandle implements IBinder.DeathRecipient {
        final String owner;
        final String id;
        final String key;
        final Kind kind;
        final IBinder binder;
        final ParcelFileDescriptor bodyFd;
        final AgentChannel channel;
        final AlphaAgentService.Session session;
        final Runnable canceled;
        private volatile boolean ended;
        private IAlphaEventCallback readCallback;
        private String readCall;
        private AutoCloseable cleanup;
        private AlphaBrokerTurnBridge.ChatTurn chatTurn;

        ActiveHandle(String owner, String id, Kind kind, IBinder binder, ParcelFileDescriptor bodyFd, Runnable canceled) {
            this.owner = owner;
            this.id = id;
            this.key = scopedKey(owner, id);
            this.kind = kind;
            this.binder = binder;
            this.bodyFd = bodyFd;
            this.canceled = canceled;
            channel = agentChannel();
            session = kind == Kind.STATUS ? null : sessionSupplier.get();
        }

        FailCode register() {
            if (active.putIfAbsent(key, this) != null) {
                closeQuietly(bodyFd);
                return FailCode.ID_IN_USE;
            }
            try {
                if (binder != null) binder.linkToDeath(this, 0);
                if (!destroyed && !ended) return null;
                if (ended) unlink();
            } catch (RemoteException dead) {
            }
            finish(false);
            return FailCode.BROKEN;
        }

        boolean current() {
            return !destroyed && session != null && session.equals(sessionSupplier.get());
        }

        boolean actionCurrent() {
            return current() && binder != null && binder.isBinderAlive();
        }

        AlphaHeadlessViewOpenHandler.ViewOrigin viewOrigin() {
            if (session == null) return null;
            var turn = chatTurn;
            var caller = binder;
            return new AlphaHeadlessViewOpenHandler.ViewOrigin(channel, session.epoch(), turn == null ? null :
                () -> caller != null && caller.isBinderAlive() && turn.current().getAsBoolean());
        }

        AlphaBrokerTurnBridge.TurnScope turnScope() {
            return new AlphaBrokerTurnBridge.TurnScope(owner, session);
        }

        boolean attach(AutoCloseable resource) {
            synchronized (channel.policy()) {
                if (!ended) {
                    AutoCloseable previous = cleanup;
                    cleanup = previous == null ? resource : () -> {
                        closeResource(resource);
                        closeResource(previous);
                    };
                    return true;
                }
            }
            closeResource(resource);
            return false;
        }

        FailCode dispatch(Supplier<FailCode> send) {
            if (!current()) return FailCode.NOT_READY;
            synchronized (channel.policy()) {
                if (ended || session.epoch() != channel.policy().servingEpoch()) return FailCode.NOT_READY;
                return send.get();
            }
        }

        boolean finish(boolean abort) {
            synchronized (channel.policy()) {
                if (ended) return false;
                ended = true;
            }
            unlink();
            closeQuietly(bodyFd);
            closeResource(cleanup);
            if (abort && (kind == Kind.CALL || kind == Kind.FEED)) channel.abort(owner, id);
            active.remove(key, this);
            return true;
        }

        private void unlink() {
            if (binder == null) return;
            try {
                binder.unlinkToDeath(this, 0);
            } catch (RuntimeException ignored) {
            }
        }

        @Override public void binderDied() { finish(true); }
    }

    private static void closeResource(AutoCloseable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (Exception ignored) {
        }
    }

    @FunctionalInterface
    interface MapsNavigationRelayOpener {
        AlphaMapsNavigationRelay.Session open(AgentChannel channel, String conversationId, Map<String, Object> headers);
    }

    private static final int IO_MAX_THREADS = 16;
    private static final int IO_QUEUE_CAPACITY = 128;

    private volatile AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
    private volatile Supplier<AgentChannel> channelSupplier = AgentService::channel;
    private volatile Runnable ensureAgentStarted = () -> {
        Context appCtx = getApplicationContext();
        if (appCtx != null) {
            ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService.ensureResidentAgentStarted(appCtx);
        }
    };
    private volatile MapsNavigationRelayOpener mapsRelayOpener;
    private volatile AlphaBrokerTurnBridge turnBridge;
    private volatile boolean destroyed;
    private static final long RECENT_NATIVE_CALLER_WINDOW_MS = 120_000L;
    private record RecentCaller(String packageName, long atNanos, AlphaHeadlessViewOpenHandler.ViewOrigin origin) {}
    private static volatile RecentCaller recentNativeCaller;

    private volatile Function<AlphaAgentService.Session, SignalDeviceSync.Request> signalSync = AlphaAgentService::prepareSignalSync;
    private volatile Supplier<AlphaAgentService.Session> sessionSupplier = () -> AlphaAgentService.servingSession(this);
    private final Map<String, ActiveHandle> active = new ConcurrentHashMap<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private final ExecutorService ioWorkers = PfdStreams.newBoundedDaemonPool(IO_MAX_THREADS, IO_QUEUE_CAPACITY, "AlphaAgentBrokerIo");

    private final IAlphaAgentBroker.Stub binder = new IAlphaAgentBroker.Stub() {
        @Override public String getStatusJson() {
            String callingPkg = requireAuthorizedPackage();
            Log.i(TAG, "getStatusJson caller=" + callingPkg);
            return statusAndEnsureStarted(callingPkg);
        }

        @Override public String lifecycleCommand(String command) {
            String callingPkg = requireAuthorizedPackage();
            requireLive();
            if ("evictLocalLlm".equals(command)) {
                if (!isLocalLlmEvictAllowed(policy, callingPkg)) {
                    throw new SecurityException("Local LLM eviction not permitted for " + callingPkg);
                }
                boolean evicted = AlphaAgentService.evictLocalMemory(AlphaAgentBrokerService.this, "avf_terminal_launch");
                try {
                    return new JSONObject()
                        .put("ok", true)
                        .put("evicted", evicted)
                        .put("reason", "avf_terminal_launch")
                        .toString();
                } catch (JSONException impossible) {
                    return "{\"ok\":true,\"evicted\":" + evicted + "}";
                }
            }
            if ("linuxBridgeStatus".equals(command)
                || "linuxBridgeStart".equals(command)
                || "linuxBridgeStop".equals(command)
                || "linuxBridgeRotateToken".equals(command)
                || "linuxBridgeCliScript".equals(command)) {
                return executeLinuxBridgeCommand(AlphaAgentBrokerService.this, policy, callingPkg, command);
            }
            if (!policy.isLifecycleCommandAllowed(callingPkg)) {
                throw new SecurityException("Lifecycle command not permitted for " + callingPkg);
            }
            if (command == null || command.isEmpty()) {
                throw new IllegalArgumentException("Lifecycle command is required");
            }
            if (command.startsWith("ensureAccount:") || command.startsWith("reviewSignOut:") || command.startsWith("startAccount:")) {
                if (!OS_SETTINGS_PACKAGE.equals(callingPkg)) throw new SecurityException("Settings account required");
                if (command.startsWith("startAccount:")) {
                    String[] parts = command.split(":", 3);
                    boolean requested = parts.length == 3 && AlphaAgentService.startSettingsAgent(AlphaAgentBrokerService.this, parts[1], parts[2]);
                    return requested ? "{\"requested\":true}" : "{\"requested\":false}";
                }
                String credential = command.substring(command.indexOf(':') + 1);
                if (command.startsWith("reviewSignOut:")) {
                    if (!policy.isSignInMethodAllowed(callingPkg, "signOut")) throw new SecurityException("Sign-out not allowed");
                    return AlphaAgentService.settingsCredentialCurrent(AlphaAgentBrokerService.this, credential)
                        ? "{\"reviewed\":true}" : "{\"reviewed\":false}";
                }
                AlphaAgentService.ensureSettingsAgent(AlphaAgentBrokerService.this, credential);
                return "{}";
            }
            if (command.startsWith(ARCHIVE_RECOVERY_PREFIX)) {
                String token = command.substring(ARCHIVE_RECOVERY_PREFIX.length());
                return AlphaRecordsRecovery.archiveForApp(token).toString();
            }
            return switch (command) {
                case "start" -> {
                    AlphaAgentService.startAgent(AlphaAgentBrokerService.this);
                    yield AlphaAgentService.suiteStatus(AlphaAgentBrokerService.this).toString();
                }
                case "stop" -> {
                    if (!AlphaAgentService.stopForOwner(AlphaAgentBrokerService.this)) {
                        throw new IllegalStateException("Could not save the agent stop");
                    }
                    yield AlphaAgentService.suiteStatus(AlphaAgentBrokerService.this).toString();
                }
                case "restart" -> {
                    AlphaAgentService.restartAgent(AlphaAgentBrokerService.this);
                    yield AlphaAgentService.suiteStatus(AlphaAgentBrokerService.this).toString();
                }
                case "reviewRecovery" -> AlphaRecordsRecovery.reviewForApp(AlphaAgentBrokerService.this).toString();
                default -> throw new IllegalArgumentException("Unsupported lifecycle command: " + command);
            };
        }

        @Override public void request(
            String callId,
            String method,
            String path,
            byte[] inlineBody,
            ParcelFileDescriptor bodyFd,
            String headersJson,
            IAlphaRequestCallback cb
        ) {
            if (cb == null) {
                closeQuietly(bodyFd);
                return;
            }
            if (destroyed) {
                closeQuietly(bodyFd);
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_BROKEN, "Broker shutting down");
                return;
            }
            String callingPkg = verifyPackageOrNull();
            if (callingPkg == null) {
                closeQuietly(bodyFd);
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_UNAUTHORIZED, "Caller signature rejected");
                return;
            }
            if (!isValidRequestEnvelope(callId, method)) {
                closeQuietly(bodyFd);
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_ROUTE_REFUSED, "Invalid request id or method");
                return;
            }
            if (!policy.isAgentUnaryRequestAllowed(callingPkg, method, path, inlineBody, bodyFd != null)) {
                closeQuietly(bodyFd);
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_ROUTE_REFUSED, "Route not permitted for " + callingPkg);
                return;
            }
            recordRecentNativeCaller(callingPkg);
            Log.i(TAG, "request caller=" + callingPkg + " method=" + method);
            String owner = ownerKey(callingPkg, Binder.getCallingPid());
            submit(callingPkg, owner, callId, method, path, inlineBody, bodyFd, headersJson, cb, null);
        }

        @Override public void requestStream(
            String callId,
            String method,
            String path,
            byte[] inlineBody,
            ParcelFileDescriptor bodyFd,
            String headersJson,
            IAlphaStreamCallback cb
        ) {
            if (cb == null) {
                closeQuietly(bodyFd);
                return;
            }
            if (destroyed) {
                closeQuietly(bodyFd);
                notifyStreamEnd(cb, callId, "failed", AlphaIpcContract.FAIL_BROKEN);
                return;
            }
            String callingPkg = verifyPackageOrNull();
            if (callingPkg == null) {
                closeQuietly(bodyFd);
                notifyStreamEnd(cb, callId, "failed", AlphaIpcContract.FAIL_UNAUTHORIZED);
                return;
            }
            if (!isValidRequestEnvelope(callId, method)) {
                closeQuietly(bodyFd);
                notifyStreamEnd(cb, callId, "failed", AlphaIpcContract.FAIL_ROUTE_REFUSED);
                return;
            }
            if (!policy.isAgentRouteAllowed(callingPkg, path)) {
                closeQuietly(bodyFd);
                notifyStreamEnd(cb, callId, "failed", AlphaIpcContract.FAIL_ROUTE_REFUSED);
                return;
            }
            recordRecentNativeCaller(callingPkg);
            Log.i(TAG, "requestStream caller=" + callingPkg + " method=" + method);
            String owner = ownerKey(callingPkg, Binder.getCallingPid());
            submit(callingPkg, owner, callId, method, path, inlineBody, bodyFd, headersJson, null, cb);
        }

        @Override public void retireChatTurn(String callId, boolean leavePage) {
            if (destroyed) return;
            String pkg = verifyPackageOrNull();
            var bridge = turnBridge;
            if (pkg != null && bridge != null) bridge.retireChatTurn(ownerKey(pkg, Binder.getCallingPid()), callId, leavePage);
        }

        @Override public void pullCalendarCompletion(String callId, String requestJson, IAlphaRequestCallback cb) {
            if (cb == null) return;
            if (destroyed) {
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_BROKEN, null);
                return;
            }
            String pkg = verifyPackageOrNull();
            int pid = Binder.getCallingPid();
            String[] packages = getPackageManager().getPackagesForUid(Binder.getCallingUid());
            if (!ai.alphacompute.alphaphone.BuildConfig.ALPHA_CORE_HEADLESS || !AlphaCalendarCompletionMailbox.allowed(pkg)
                || pid <= 0 || packages == null || packages.length != 1 || !pkg.equals(packages[0])) {
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_UNAUTHORIZED, null);
                return;
            }
            if (callId == null || !callId.matches("[A-Za-z0-9._:-]{1,128}") || requestJson == null || requestJson.length() > 2048) {
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_ROUTE_REFUSED, null);
                return;
            }
            Runnable refused = () -> notifyRequestError(cb, callId, AlphaIpcContract.FAIL_NOT_READY, null);
            var handle = new ActiveHandle(ownerKey(pkg, pid), callId, Kind.CALL, cb.asBinder(), null, refused);
            if (handle.register() != null) {
                refused.run();
                return;
            }
            try {
                ioWorkers.execute(() -> deliverCalendarCompletion(handle, pkg, requestJson, cb));
            } catch (RejectedExecutionException stopped) {
                if (handle.finish(false)) refused.run();
            }
        }

        @Override public boolean abort(String callId) {
            if (destroyed) return false;
            String callingPkg = requireAuthorizedPackage();
            if (callId == null || callId.isEmpty()) return false;
            String owner = ownerKey(callingPkg, Binder.getCallingPid());
            return cancel(owner, callId, true);
        }

        @Override public void subscribeEvents(String subId, String topic, String clientId, IAlphaEventCallback cb) {
            if (cb == null) return;
            if (destroyed) {
                notifyEventEnd(cb, subId, "failed", AlphaIpcContract.FAIL_BROKEN);
                return;
            }
            String callingPkg = verifyPackageOrNull();
            if (callingPkg == null) {
                notifyEventEnd(cb, subId, "failed", AlphaIpcContract.FAIL_UNAUTHORIZED);
                return;
            }
            if (subId == null || subId.isEmpty() || topic == null || topic.isEmpty()) {
                notifyEventEnd(cb, subId, "failed", AlphaIpcContract.FAIL_ROUTE_REFUSED);
                return;
            }
            String owner = ownerKey(callingPkg, Binder.getCallingPid());
            if ("status".equals(topic)) {
                subscribeStatus(owner, subId, cb, callingPkg);
                return;
            }
            // One private response to the same signed Assistant process. No agent feed is opened.
            if ("assistant-read".equals(topic)) {
                if (!admitsReadSubscription(callingPkg, subId, clientId)) {
                    notifyEventEnd(cb, subId, "failed", AlphaIpcContract.FAIL_ROUTE_REFUSED);
                    return;
                }
                var sub = new ActiveHandle(owner, subId, Kind.READ_REPLY, cb.asBinder(), null,
                    () -> notifyEventEnd(cb, subId, "aborted", ""));
                sub.readCallback = cb;
                sub.readCall = clientId;
                if (!sub.current() || sub.register() != null) {
                    notifyEventEnd(cb, subId, "failed", AlphaIpcContract.FAIL_NOT_READY);
                    return;
                }
                var timer = new android.os.Handler(android.os.Looper.getMainLooper());
                Runnable retire = () -> { if (sub.finish(false)) sub.canceled.run(); };
                timer.postDelayed(retire, 15 * 60_000L);
                sub.attach(() -> timer.removeCallbacks(retire));
                return;
            }
            Topic channelTopic = switch (topic) {
                case "view" -> Topic.VIEW;
                case "voice" -> Topic.VOICE;
                default -> null;
            };
            if (channelTopic == null) {
                notifyEventEnd(cb, subId, "failed", AlphaIpcContract.FAIL_ROUTE_REFUSED);
                return;
            }
            var handle = new ActiveHandle(owner, subId, Kind.FEED, cb.asBinder(), null,
                () -> notifyEventEnd(cb, subId, "aborted", ""));
            FailCode refused = handle.register();
            if (refused != null) {
                notifyEventEnd(cb, subId, "failed", failCodeName(refused));
                return;
            }
            String resolvedClientId = clientId == null || clientId.isEmpty() ? owner : clientId;
            refused = handle.dispatch(() -> handle.channel.subscribe(owner, subId, channelTopic, resolvedClientId, new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {}
                @Override public void chunk(String id, long index, byte[] data) {}

                @Override public void event(String id, long index, JSONObject event) {
                    if (handle.ended || !handle.current()) return;
                    try {
                        cb.onEvent(id, index, event == null ? "{}" : event.toString());
                    } catch (RemoteException dead) {
                        handle.finish(true);
                    }
                }

                @Override public void settled(String id, Outcome outcome, byte[] body) {
                    if (handle.finish(false)) notifyEventEnd(cb, id, outcomeKindWire(outcome), failCodeWire(outcome));
                }
            }));
            if (refused != null && handle.finish(false)) {
                notifyEventEnd(cb, subId, "failed", failCodeName(refused));
            }
        }

        @Override public void unsubscribeEvents(String subId) {
            if (destroyed) return;
            String callingPkg = requireAuthorizedPackage();
            if (subId == null || subId.isEmpty()) return;
            cancel(ownerKey(callingPkg, Binder.getCallingPid()), subId, false);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        policy = AlphaSuitePolicyLoader.load(this);
        ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService.ensureResidentAgentStarted(this);
        if (ai.alphacompute.alphaphone.BuildConfig.ALPHA_CORE_HEADLESS) {
            ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController.shared(this);
            ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService.start(this);
            turnBridge = AlphaBrokerTurnBridge.forCore(this);
        }
    }

    @Override public IBinder onBind(Intent intent) {
        Log.i(TAG, "onBind action=" + (intent == null ? "" : intent.getAction()));
        return binder;
    }

    /** Admission is per service instance. A retained Binder cannot act for its successor. */
    public void requireLive() {
        if (destroyed) throw new SecurityException("Agent broker retired");
    }

    @Override public void onDestroy() {
        destroyed = true;
        AlphaBrokerTurnBridge bridge = turnBridge;
        if (bridge != null) bridge.clearSessionState();
        for (ActiveHandle handle : active.values()) {
            if (handle.finish(true)) handle.canceled.run();
        }
        PfdStreams.shutdownAndClosePending(ioWorkers);
        super.onDestroy();
    }

    void setChannelSupplierForTest(Supplier<AgentChannel> supplier) {
        this.channelSupplier = supplier != null ? supplier : AgentService::channel;
        this.sessionSupplier = supplier == null ? () -> AlphaAgentService.servingSession(this) : () -> {
            long epoch = agentChannel().policy().servingEpoch();
            return epoch == 0L ? null : new AlphaAgentService.Session(epoch, "a".repeat(64));
        };
    }

    void setSessionSupplierForTest(Supplier<AlphaAgentService.Session> supplier) {
        this.sessionSupplier = supplier != null ? supplier : () -> AlphaAgentService.servingSession(this);
    }

    void setSignalSyncForTest(Function<AlphaAgentService.Session, SignalDeviceSync.Request> prepare) {
        signalSync = prepare;
    }

    void setEnsureAgentStartedForTest(Runnable starter) {
        this.ensureAgentStarted = starter;
    }

    void setMapsRelayOpenerForTest(MapsNavigationRelayOpener opener) {
        this.mapsRelayOpener = opener;
    }

    void setTurnBridgeForTest(AlphaBrokerTurnBridge bridge) {
        this.turnBridge = bridge;
    }

    void executeRequestForTest(
        String owner,
        String callId,
        String method,
        String path,
        byte[] inlineBody,
        String headersJson,
        IAlphaRequestCallback cb
    ) {
        submit(owner, owner, callId, method, path, inlineBody, null, headersJson, cb, null);
    }

    void executeRequestForPackageForTest(
        String callingPkg,
        String owner,
        String callId,
        String method,
        String path,
        byte[] inlineBody,
        String headersJson,
        IAlphaRequestCallback cb
    ) {
        submit(callingPkg, owner, callId, method, path, inlineBody, null, headersJson, cb, null);
    }

    void executeStreamForTest(
        String owner,
        String callId,
        String method,
        String path,
        byte[] inlineBody,
        String headersJson,
        IAlphaStreamCallback cb
    ) {
        submit(owner, owner, callId, method, path, inlineBody, null, headersJson, null, cb);
    }

    boolean abortForTest(String owner, String callId) {
        return cancel(owner, callId, true);
    }

    private AgentChannel agentChannel() {
        return channelSupplier.get();
    }

    private boolean serving() {
        AgentChannel channel = agentChannel();
        return channel != null && channel.policy().servingEpoch() != 0L;
    }

    private void triggerAgentStartIfStopped(Executor executor) {
        if (destroyed || serving() || !wakePending.compareAndSet(false, true)) return;
        try {
            executor.execute(() -> {
                try {
                    Runnable starter = ensureAgentStarted;
                    if (!destroyed && starter != null && !serving()) starter.run();
                } catch (RuntimeException ignored) {
                } finally {
                    wakePending.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            wakePending.set(false);
        }
    }

    String statusAndEnsureStarted() {
        return statusAndEnsureStarted(null);
    }

    private static final String RETIRED_STATUS =
        "{\"available\":false,\"state\":\"unavailable\",\"epoch\":0,\"requestBodyLimit\":0}";

    private String statusAndEnsureStarted(String verifiedPackage) {
        if (destroyed) return RETIRED_STATUS;
        triggerAgentStartIfStopped(ioWorkers);
        String status = AlphaAgentService.suiteStatus(this, verifiedPackage).toString();
        return destroyed ? RETIRED_STATUS : status;
    }

    void subscribeStatusForTest(String owner, String subId, IAlphaEventCallback cb) {
        subscribeStatus(owner, subId, cb, null);
    }

    private AlphaMapsNavigationRelay.Session openMapsNavigationRelay(
        ActiveHandle handle,
        String method,
        String path,
        Map<String, Object> headers
    ) {
        String convId = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
        if (convId == null || handle.ended || !handle.current()) return AlphaMapsNavigationRelay.noop();
        var origin = handle.viewOrigin();
        if (origin == null || !origin.turnCurrent()) return AlphaMapsNavigationRelay.noop();
        MapsNavigationRelayOpener custom = mapsRelayOpener;
        if (custom != null) {
            AlphaMapsNavigationRelay.Session session = custom.open(handle.channel, convId, headers);
            return session != null ? session : AlphaMapsNavigationRelay.noop();
        }
        return AlphaMapsNavigationRelay.open(this, policy, origin, convId, headers);
    }

    private void bindReadReply(ActiveHandle handle, AlphaBrokerTurnBridge.PreparedTurn turn, String chat, byte[] body) {
        if (body == null) return;
        String request;
        try {
            var value = new JSONObject(new String(body, java.nio.charset.StandardCharsets.UTF_8)).opt("clientMessageId");
            if (!(value instanceof String id)) return;
            request = id;
        } catch (JSONException invalid) {
            return;
        }
        String subscription = "assistant-read-" + request;
        if (!READ_SUB.matcher(subscription).matches()) return;
        var sub = active.get(scopedKey(handle.owner, subscription));
        BooleanSupplier current = () -> sub != null && sub.kind == Kind.READ_REPLY && !sub.ended
            && sub.current() && sub.session.equals(handle.session) && sub.channel == handle.channel
            && handle.id.equals(sub.readCall) && sub.binder.isBinderAlive()
            && ASSISTANT.equals(AlphaContextRegistryService.currentForegroundRegisteredPackage())
            && AlphaIpcContract.isInteractiveAndUnlocked(this);
        turn.bindReadReply(request, chat, handle.session.epoch(), current, text -> {
            if (!current.getAsBoolean() || !sub.finish(false) || !sub.current()) return;
            try {
                sub.readCallback.onEvent(subscription, 1L, new JSONObject().put("conversationId", chat)
                    .put("text", text).toString());
            } catch (RemoteException | JSONException lost) {
                notifyEventEnd(sub.readCallback, subscription, "failed", AlphaIpcContract.FAIL_BROKEN);
            }
        });
    }

    private boolean cancel(String owner, String id, boolean call) {
        ActiveHandle handle = active.get(scopedKey(owner, id));
        if (handle == null || call != (handle.kind == Kind.CALL) || !handle.finish(true)) return false;
        handle.canceled.run();
        return true;
    }

    private void deliverCalendarCompletion(ActiveHandle handle, String pkg, String requestJson, IAlphaRequestCallback cb) {
        try {
            Supplier<AlphaAgentService.Session> current = () -> !handle.ended && handle.actionCurrent()
                && AlphaIpcContract.isInteractiveAndUnlocked(this) ? handle.session : null;
            var mailbox = new AlphaCalendarCompletionMailbox(this, current);
            AgentChannel.Response response = mailbox.pull(handle.session, pkg, requestJson, path -> {
                if (current.get() == null || !policy.isAgentUnaryRequestAllowed(pkg, "GET", path, null, false)) return null;
                CompletableFuture<AgentChannel.Response> history;
                synchronized (handle.channel.policy()) {
                    if (handle.ended) return null;
                    history = AlphaAgentService.requestChecked(handle.channel, handle.session.epoch(),
                        CallerKind.RENDERER, "GET", path, null, Map.of());
                }
                if (!handle.attach(() -> history.cancel(false))) return null;
                try {
                    return history.get(5, TimeUnit.SECONDS);
                } finally {
                    history.cancel(false);
                }
            });
            if (!handle.finish(false)) return;
            if (response != null && handle.actionCurrent() && AlphaIpcContract.isInteractiveAndUnlocked(this)) {
                cb.onResponse(handle.id, response.status(), response.body(), null);
            } else {
                handle.canceled.run();
            }
        } catch (RemoteException | RuntimeException failed) {
            if (handle.finish(false)) handle.canceled.run();
        }
    }

    private void submit(
        String callingPkg, String owner, String id, String method, String path, byte[] inlineBody,
        ParcelFileDescriptor bodyFd, String headersJson,
        IAlphaRequestCallback unary, IAlphaStreamCallback stream
    ) {
        var handle = new ActiveHandle(owner, id, Kind.CALL,
            unary != null ? unary.asBinder() : stream.asBinder(), bodyFd, () -> {
                if (unary != null) notifyRequestError(unary, id, "", "ABORTED");
                else notifyStreamEnd(stream, id, "aborted", "");
            });
        java.util.function.Consumer<FailCode> reject = code -> {
            if (unary != null) notifyRequestError(unary, id, failCodeName(code), code.name());
            else notifyStreamEnd(stream, id, "failed", failCodeName(code));
        };
        String guardedPath = AlphaSuitePolicy.normalizePath(path);
        if ((AlphaSuitePolicy.LOCAL_PII_PATH.equals(guardedPath) || AlphaSuitePolicy.CALENDAR_REOPEN.equals(guardedPath)
            || AlphaSuitePolicy.settingsCalendarSync(callingPkg, guardedPath))
            && (stream != null || !policy.isAgentUnaryRequestAllowed(callingPkg, method, path, inlineBody, bodyFd != null)
                || !AlphaIpcContract.isInteractiveAndUnlocked(this))) {
            closeQuietly(bodyFd);
            reject.accept(FailCode.ROUTE_REFUSED);
            return;
        }
        boolean sync = signalRoute(path, SIGNAL_SYNC);
        if (sync && (stream != null || !SIGNAL_PACKAGE.equals(callingPkg) || !"POST".equals(method)
            || !SIGNAL_SYNC.equals(path) || bodyFd != null || inlineBody == null || inlineBody.length != 2
            || inlineBody[0] != '{' || inlineBody[1] != '}'
            || !policy.isAgentUnaryRequestAllowed(callingPkg, method, path, inlineBody, false))) {
            closeQuietly(bodyFd);
            reject.accept(FailCode.ROUTE_REFUSED);
            return;
        }
        FailCode refused = handle.register();
        if (refused != null) {
            reject.accept(refused);
            return;
        }
        Runnable shutdown = () -> {
            if (handle.finish(false)) reject.accept(FailCode.BROKEN);
        };
        var bridge = turnBridge;
        if (bridge != null && handle.current()) handle.chatTurn = bridge.beginChatTurn(handle.turnScope(), method, path, id);
        SignalDeviceSync.Request request = sync ? signalSync.apply(handle.session) : null;
        long started = sync ? System.nanoTime() : 0L;
        Runnable task = PfdStreams.pfdTask(bodyFd, () -> {
            if (handle.ended) return;
            FailCode failure;
            try {
                failure = dispatch(handle, callingPkg, method, path, inlineBody, headersJson, unary, stream, request, started);
            } catch (PfdStreams.PayloadTooLargeException tooLarge) {
                failure = FailCode.TOO_LARGE;
            } catch (IOException | RuntimeException broken) {
                failure = FailCode.BROKEN;
            }
            if (failure != null && handle.finish(false)) {
                if (failure == FailCode.NOT_READY) triggerAgentStartIfStopped(Runnable::run);
                reject.accept(failure);
            }
        }, shutdown);
        try {
            ioWorkers.execute(task);
        } catch (RejectedExecutionException shuttingDown) {
            shutdown.run();
        }
    }

    static boolean nativeSignalList(String caller, String method, String path) {
        return SIGNAL_PACKAGE.equals(caller) && AlphaAgentService.isSignalChatsRoute(method, path);
    }

    private FailCode dispatch(
        ActiveHandle handle, String callingPkg, String method, String path, byte[] inlineBody, String headersJson,
        IAlphaRequestCallback unary, IAlphaStreamCallback stream,
        SignalDeviceSync.Request request, long started
    ) throws IOException {
        if (!handle.current()) return FailCode.NOT_READY;
        var parsed = parseRequestHeaders(headersJson, handle.session, SIGNAL_SYNC.equals(path));
        if (parsed == null) return FailCode.NOT_READY;
        var headers = parsed.headers();
        byte[] body = normalizeRequestBody(PfdStreams.unpack(inlineBody, handle.bodyFd, AlphaIpcContract.MAX_PFD_BODY_BYTES));
        if (handle.ended || !handle.current()) return FailCode.NOT_READY;
        boolean replyChoice = parsed.replyChoice();
        if (replyChoice) {
            if (unary == null || !AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)
                || !path.endsWith("/messages")
                || !(ASSISTANT.equals(callingPkg) || AlphaIpcContract.OS_OVERLAY_PACKAGE.equals(callingPkg))) {
                return FailCode.ROUTE_REFUSED;
            }
            body = replyChoiceBody(body, callingPkg);
            if (body == null) return FailCode.ROUTE_REFUSED;
        }
        if ((AlphaSuitePolicy.LOCAL_PII_PATH.equals(path) || AlphaSuitePolicy.settingsCalendarSync(callingPkg, path))
            && !AlphaIpcContract.isInteractiveAndUnlocked(this)) {
            return FailCode.ROUTE_REFUSED;
        }
        if (request != null) return dispatchSignalSync(handle, unary, request, started);
        BooleanSupplier signalWipe = isSignalSignOut(method, path)
            ? AlphaAgentService.signalWipeReceipt(handle.session) : null;
        // A streaming head cannot be retracted once the UI has seen a successful status.
        if (signalWipe != null && stream != null) return FailCode.ROUTE_REFUSED;
        var turn = replyChoice ? new AlphaHeadlessViewOpenHandler.EnrichedTurnBody(body, null)
            : AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(this, policy, method, path, body);
        if (!AlphaAgentService.verifyInference(handle.session.epoch(), method, path)) return FailCode.NOT_READY;
        Map<String, Object> requestHeaders = replyChoice ? Map.of("x-eliza-device-cut-off-effect", "applied")
            : alignClientIdHeader(headers, turn.clientId());
        AlphaBrokerTurnBridge bridge = replyChoice ? null : turnBridge;
        AlphaBrokerTurnBridge.TurnScope turnScope = bridge != null && handle.chatTurn != null
            ? new AlphaBrokerTurnBridge.TurnScope(handle.owner, handle.session, parsed.calendarPackage(callingPkg),
                parsed.calendarOwner(callingPkg))
            : null;
        boolean assistantUnaryTurn = unary != null && ASSISTANT.equals(callingPkg) && bridge != null
            && handle.chatTurn != null && isUnaryConversationTurnRoute(method, path)
            && routeAdmitted(handle.channel, CallerKind.RENDERER, method, appendStreamSuffix(path), true, turn.body());
        if (assistantUnaryTurn) {
            populateConversationRoomsIfMissing(
                handle, bridge, turnScope, AlphaMapsNavigationRelay.extractTurnConversationId(method, path)
            );
            if (handle.ended || !handle.current()) return FailCode.NOT_READY;
        }
        boolean bridgeUnaryToStream = assistantUnaryTurn
            && bridge.canOfferDriveReview(turnScope, handle.channel, method, path, turn.body());
        AlphaBrokerTurnBridge.PreparedTurn brokerTurn = turnScope != null
            ? bridge.prepareTurn(
                turnScope,
                handle.channel,
                method,
                path,
                turn.body(),
                requestHeaders,
                turn.clientId(),
                stream != null || bridgeUnaryToStream,
                handle::actionCurrent,
                handle.chatTurn
            )
            : null;
        boolean useBridgedStream = bridgeUnaryToStream && brokerTurn != null && brokerTurn.hasDriveReview();
        String dispatchPath = useBridgedStream ? appendStreamSuffix(path) : path;
        boolean dispatchStream = stream != null || useBridgedStream;
        byte[] outgoingBody = brokerTurn != null ? brokerTurn.body() : turn.body();
        Map<String, Object> outgoingHeaders = brokerTurn != null ? brokerTurn.headers() : requestHeaders;
        if (brokerTurn != null && !handle.attach(brokerTurn)) return FailCode.BROKEN;
        if (brokerTurn != null && unary != null && handle.owner.startsWith("ipc-" + ASSISTANT + "-")) {
            String chat = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
            if (chat != null && !chat.isBlank()) bindReadReply(handle, brokerTurn, chat, outgoingBody);
        }
        if (!replyChoice && !handle.attach(openMapsNavigationRelay(handle, method, path, outgoingHeaders))) return FailCode.BROKEN;
        String turnPrompt = brokerTurn != null && brokerTurn.turnPrompt() != null
            ? brokerTurn.turnPrompt()
            : (turn.clientId() != null ? AlphaHeadlessViewOpenHandler.extractTurnPrompt(body) : null);
        boolean recordRooms = bridge != null && isConversationsCollectionRoute(method, path);
        boolean localPii = ai.alphacompute.alphaphone.BuildConfig.ALPHA_CORE_HEADLESS && AlphaSuitePolicy.LOCAL_PII_PATH.equals(path);
        var privacy = localPii ? AlphaLocalPiiChoice.begin(this, handle.session, method, body) : null;
        if (localPii && privacy == null) return FailCode.NOT_READY;
        UnaryOperator<byte[]> nativeList = unary != null && nativeSignalList(callingPkg, method, path)
            ? AlphaAgentService.prepareSignalChatList(handle.session) : null;
        AgentChannel.Listener listener = unary != null
            ? (useBridgedStream
                ? bridgedUnaryStreamListener(handle, unary, turn.clientId(), turnPrompt, brokerTurn, widgetRefresh(method, path))
                : requestListener(handle, unary, turn.clientId(), turnPrompt, signalWipe, brokerTurn, recordRooms, privacy, nativeList,
                    widgetRefresh(method, path)))
            : streamListener(handle, stream, turn.clientId(), turnPrompt, brokerTurn);
        // spec/app/account/provider.md, "The agent answers with the owner's key, with Cloud while the plan allows, or not at all"
        return handle.dispatch(() -> {
            if (privacy != null && privacy.superseded()) return FailCode.NOT_READY;
            return AlphaAgentService.dispatchChecked(handle.channel.policy(), handle.session.epoch(),
                method, dispatchPath, FailCode.NOT_READY, listener, watched -> handle.channel.ask(handle.owner, handle.id,
                    method, dispatchPath, dispatchStream, outgoingBody, outgoingHeaders, watched));
        });
    }

    private FailCode dispatchSignalSync(ActiveHandle handle, IAlphaRequestCallback callback,
                                         SignalDeviceSync.Request request, long started) {
        BooleanSupplier active = () -> !handle.ended && !Thread.currentThread().isInterrupted()
            && System.nanoTime() - started < SignalDeviceSync.TIMEOUT_NS && handle.current();
        if (!active.getAsBoolean()) return FailCode.NOT_READY;
        var result = request.dispatch(active);
        if (result == SignalDeviceSync.Result.STALE || !active.getAsBoolean()) return FailCode.NOT_READY;
        if (!handle.finish(false)) return null;
        if (!handle.current()) {
            notifyRequestError(callback, handle.id, AlphaIpcContract.FAIL_NOT_READY, "Resident changed");
            return null;
        }
        try {
            callback.onResponse(handle.id, result.status, result.body().toString().getBytes(StandardCharsets.UTF_8), null);
        } catch (RemoteException ignored) {
        }
        return null;
    }

    static boolean isSignalSignOut(String method, String path) {
        return AlphaAgentService.isSignalSignOutRoute(method, path);
    }

    private static boolean signalRoute(String path, String expected) {
        return expected.equals(AlphaAgentService.decodedSignalRoute(path));
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    static Source changedComms(String method, String path) {
        if (!"POST".equals(method) && !"DELETE".equals(method)) return null;
        String route = AlphaAgentService.decodedSignalRoute(path);
        if (route == null) return null;
        if ("DELETE".equals(method)) {
            return route.matches("/api/signal/account/chats/[^/]+") ? Source.SIGNAL : null;
        }
        if (route.startsWith("/api/signal/account/")) {
            return route.matches("/api/signal/account/(sign-out|read|delete|chats/[^/]+/(archive|mute|block|clear|request)|groups/[^/]+/leave)")
                ? Source.SIGNAL : null;
        }
        if (route.startsWith("/api/telegram/account/")) {
            return route.matches("/api/telegram/account/(sign-out|read|delete|mute)") ? Source.TELEGRAM : null;
        }
        if (route.startsWith("/api/slack/accounts/")) {
            return route.matches("/api/slack/accounts/[^/]+/(sign-out|messages/delete|conversations/[^/]+/(mark|mute))")
                ? Source.SLACK : null;
        }
        return null;
    }

    // The account plugin can report SignedOut even when its loopback disconnect failed.
    // Suppress that body and expose no credentials, owner metadata or wipe marker.
    static boolean rejectUnconfirmedWipe(IAlphaRequestCallback cb, String id, long status, BooleanSupplier receipt)
        throws RemoteException {
        if (!AlphaAgentService.isUnconfirmedSignalWipe(status, receipt)) return false;
        cb.onResponse(id, 409, AlphaAgentService.SIGNAL_UNLINK_UNCONFIRMED_JSON.getBytes(StandardCharsets.UTF_8), null);
        return true;
    }

    // spec/app/home/cards.md, "Story: See my running timer first"
    static boolean changesTimers(String method, String path) {
        if (!"PUT".equals(method) && !"POST".equals(method) && !"PATCH".equals(method) && !"DELETE".equals(method)) return false;
        String route = AlphaSuitePolicy.normalizePath(path);
        if (route == null) return false;
        if (route.endsWith("/")) route = route.substring(0, route.length() - 1);
        if ("PUT".equals(method)) return "/api/alpha/clock".equals(route);
        String timers = "/api/alpha/clock/timers";
        if ("POST".equals(method)) return timers.equals(route);
        return route.startsWith(timers + "/") && route.indexOf('/', timers.length() + 1) < 0;
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    static Agenda changedAgenda(String method, String path) {
        if (!"POST".equals(method) && !"PATCH".equals(method) && !"DELETE".equals(method)) return null;
        String route = AlphaAgentService.decodedSignalRoute(path);
        if (route == null) return null;
        if ("POST".equals(method)) {
            if (route.equals("/api/notes/interact")) return Agenda.BRIEF;
            if (route.equals("/api/calendar/events")) return Agenda.DAY;
            if (route.equals("/api/alpha/calendar/reopen-reminder") || route.equals("/api/alpha/reminders/items")
                || route.matches("/api/alpha/reminders/items/[^/]+/(complete|reopen|restore|snooze)")) return Agenda.BOTH;
        } else {
            if (route.matches("/api/calendar/events/[^/]+")) return Agenda.DAY;
            if (route.matches("/api/alpha/reminders/items/[^/]+")
                || "DELETE".equals(method) && route.matches("/api/alpha/reminders/lists/[^/]+")) return Agenda.BOTH;
        }
        return null;
    }

    private static LongConsumer widgetRefresh(String method, String path) {
        if (changesTimers(method, path)) return AlphaHeadlessWidgetSync::onTimerChange;
        Source comms = changedComms(method, path);
        if (comms != null) return epoch -> AlphaHeadlessWidgetSync.onCommsChange(comms, epoch);
        Agenda agenda = changedAgenda(method, path);
        return agenda == null ? null : epoch -> AlphaHeadlessWidgetSync.onAgendaChange(agenda, epoch);
    }

    private static boolean isConversationsCollectionRoute(String method, String path) {
        if (!"GET".equals(method) && !"POST".equals(method)) return false;
        String route = AlphaSuitePolicy.normalizePath(path);
        return "/api/conversations".equals(route) || "/api/conversations/".equals(route);
    }

    static boolean isUnaryConversationTurnRoute(String method, String path) {
        if (!"POST".equals(method) || path == null) return false;
        String route = AlphaSuitePolicy.normalizePath(path);
        if (route == null) return false;
        return route.startsWith("/api/conversations/") && route.endsWith("/messages")
            && AlphaMapsNavigationRelay.extractTurnConversationId(method, path) != null;
    }

    private static boolean routeAdmitted(
        AgentChannel channel, CallerKind kind, String method, String target, boolean streamed, byte[] body
    ) {
        if (channel == null) return false;
        RouteGate gate = channel.policy().gate(kind);
        return gate.admit(gate.request(method, target, streamed, body)).verdict() == RouteGate.Verdict.ADMITTED;
    }

    private void populateConversationRoomsIfMissing(
        ActiveHandle handle,
        AlphaBrokerTurnBridge bridge,
        AlphaBrokerTurnBridge.TurnScope scope,
        String convId
    ) {
        if (bridge == null || scope == null || convId == null || convId.isBlank()
            || bridge.hasCachedRoom(scope, convId) || handle.ended || !handle.current()
            || !routeAdmitted(handle.channel, CallerKind.RENDERER, "GET", "/api/conversations", false, null)) {
            return;
        }
        CompletableFuture<AgentChannel.Response> listing;
        synchronized (handle.channel.policy()) {
            if (handle.ended || !handle.current()) return;
            listing = AlphaAgentService.requestChecked(
                handle.channel, handle.session.epoch(), CallerKind.RENDERER, "GET", "/api/conversations", null, Map.of()
            );
        }
        if (!handle.attach(() -> listing.cancel(false))) return;
        try {
            AgentChannel.Response resp = listing.get(3, TimeUnit.SECONDS);
            if (resp != null && resp.status() >= 200 && resp.status() < 300 && !handle.ended && handle.current()) {
                bridge.recordConversationRooms(scope, resp.body(), convId);
            }
        } catch (Exception ignored) {
        } finally {
            listing.cancel(false);
        }
    }

    static String appendStreamSuffix(String path) {
        int query = path.indexOf('?');
        return query < 0 ? path + "/stream" : path.substring(0, query) + "/stream" + path.substring(query);
    }

    static byte[] unaryBodyFromStreamTerminal(JSONObject terminal) {
        if (terminal == null) return null;
        try {
            JSONObject normalized = new JSONObject(terminal.toString());
            if ("done".equals(normalized.optString("type"))) {
                normalized.remove("type");
            }
            return normalized.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException ignored) {
            return terminal.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private AgentChannel.Listener bridgedUnaryStreamListener(
        ActiveHandle handle,
        IAlphaRequestCallback cb,
        String clientId,
        String turnPrompt,
        AlphaBrokerTurnBridge.PreparedTurn brokerTurn,
        LongConsumer refreshWidgets
    ) {
        return new AgentChannel.Listener() {
            private int responseStatus;
            private int successfulStatus;
            private final ByteArrayOutputStream rawErrorBody = new ByteArrayOutputStream();
            private boolean rawErrorOverflow;

            @Override public void head(String id, long index, int status, Map<String, String> headers) {
                if (handle.ended) return;
                responseStatus = status;
                successfulStatus = status >= 200 && status < 300 ? status : 0;
            }

            @Override public void chunk(String id, long index, byte[] data) {
                if (handle.ended || data == null || data.length == 0) return;
                if (successfulStatus != 0) {
                    brokerTurn.onSseChunk(data);
                    return;
                }
                if (rawErrorOverflow) return;
                if (rawErrorBody.size() + data.length > AlphaIpcContract.MAX_PFD_BODY_BYTES) {
                    rawErrorOverflow = true;
                    rawErrorBody.reset();
                    return;
                }
                rawErrorBody.write(data, 0, data.length);
            }

            @Override public void event(String id, long index, JSONObject event) {}

            @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                if (handle.ended) return;
                if (outcome.kind() == OutcomeKind.RESPONSE) {
                    deliverUnaryReply(id, outcome.status(), replyBody);
                    return;
                }
                if (outcome.kind() != OutcomeKind.END) {
                    if (handle.finish(false)) notifyRequestError(cb, id, failCodeWire(outcome), outcome.kind().name());
                    return;
                }
                if (successfulStatus != 0) {
                    byte[] synthesized = unaryBodyFromStreamTerminal(brokerTurn.terminalEvent());
                    if (synthesized == null) {
                        if (handle.finish(false)) {
                            notifyRequestError(cb, id, AlphaIpcContract.FAIL_BROKEN, "Stream ended without terminal reply");
                        }
                        return;
                    }
                    deliverUnaryReply(id, successfulStatus, synthesized);
                    return;
                }
                if (rawErrorOverflow) {
                    if (handle.finish(false)) {
                        notifyRequestError(cb, id, AlphaIpcContract.FAIL_TOO_LARGE, "Response exceeds IPC limit");
                    }
                    return;
                }
                int errStatus = responseStatus > 0 ? responseStatus : 500;
                byte[] errBytes = rawErrorBody.size() > 0 ? rawErrorBody.toByteArray() : (replyBody != null ? replyBody : new byte[0]);
                deliverUnaryReply(id, errStatus, errBytes);
            }

            private void deliverUnaryReply(String id, long status, byte[] body) {
                try {
                    ioWorkers.execute(() -> {
                        if (handle.ended) return;
                        try (PfdStreams.Payload packed = PfdStreams.pack(body, AlphaIpcContract.MAX_PFD_BODY_BYTES)) {
                            if (!handle.finish(false)) return;
                            if (!handle.current()) {
                                notifyRequestError(cb, id, AlphaIpcContract.FAIL_NOT_READY, "Resident changed");
                                return;
                            }
                            if (status >= 200 && status < 300) {
                                if (refreshWidgets != null) refreshWidgets.accept(handle.session.epoch());
                                if (clientId != null) {
                                    AlphaHeadlessViewOpenHandler.handleUnaryReplyBytesAsync(
                                        AlphaAgentBrokerService.this,
                                        handle.viewOrigin(),
                                        body,
                                        clientId,
                                        brokerTurn.browserReviewer(),
                                        turnPrompt
                                    );
                                }
                                brokerTurn.onTurnComplete(handle.channel, status, body, handle::actionCurrent);
                            }
                            cb.onResponse(id, (int) status, packed.inlineBody(), packed.bodyFd());
                        } catch (IOException failed) {
                            String code = failed instanceof PfdStreams.PayloadTooLargeException
                                ? AlphaIpcContract.FAIL_TOO_LARGE : AlphaIpcContract.FAIL_BROKEN;
                            if (handle.finish(false)) notifyRequestError(cb, id, code, failed.getMessage());
                        } catch (RemoteException dead) {
                            handle.finish(false);
                        }
                    });
                } catch (RejectedExecutionException shuttingDown) {
                    if (handle.finish(false)) notifyRequestError(cb, id, AlphaIpcContract.FAIL_BROKEN, "Broker shutting down");
                }
            }
        };
    }

    private AgentChannel.Listener requestListener(ActiveHandle handle, IAlphaRequestCallback cb, String clientId,
                                                  String turnPrompt, BooleanSupplier signalWipe,
                                                  AlphaBrokerTurnBridge.PreparedTurn brokerTurn, boolean recordRooms,
                                                  AlphaLocalPiiChoice.Receipt privacy,
                                                  UnaryOperator<byte[]> nativeList, LongConsumer refreshWidgets) {
        return new AgentChannel.Listener() {
            @Override public void head(String id, long index, int status, Map<String, String> headers) {}
            @Override public void chunk(String id, long index, byte[] data) {}
            @Override public void event(String id, long index, JSONObject event) {}

            @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                if (handle.ended) return;
                if (outcome.kind() != OutcomeKind.RESPONSE) {
                    if (handle.finish(false)) notifyRequestError(cb, id, failCodeWire(outcome), outcome.kind().name());
                    return;
                }
                try {
                    ioWorkers.execute(() -> {
                        if (handle.ended) return;
                        byte[] delivered = privacy == null ? replyBody : privacy.reconcile(outcome.status(), replyBody);
                        if (privacy != null && delivered == null) {
                            if (handle.finish(false)) notifyRequestError(cb, id, AlphaIpcContract.FAIL_NOT_READY, "Privacy choice changed");
                            return;
                        }
                        byte[] appBody = privacy == null && nativeList != null && outcome.status() == 200 && handle.current()
                            ? nativeList.apply(replyBody) : delivered;
                        try (PfdStreams.Payload packed = PfdStreams.pack(appBody, AlphaIpcContract.MAX_PFD_BODY_BYTES)) {
                            if (!handle.finish(false)) return;
                            if (!handle.current()) {
                                notifyRequestError(cb, id, AlphaIpcContract.FAIL_NOT_READY, "Resident changed");
                                return;
                            }
                            if (rejectUnconfirmedWipe(cb, id, outcome.status(), signalWipe)) return;
                            if (outcome.status() >= 200 && outcome.status() < 300) {
                                if (refreshWidgets != null) refreshWidgets.accept(handle.session.epoch());
                                if (recordRooms && turnBridge != null) {
                                    turnBridge.recordConversationRooms(handle.turnScope(), replyBody);
                                }
                                if (clientId != null) {
                                    AlphaHeadlessViewOpenHandler.handleUnaryReplyBytesAsync(
                                        AlphaAgentBrokerService.this,
                                        handle.viewOrigin(),
                                        replyBody,
                                        clientId,
                                        brokerTurn != null ? brokerTurn.browserReviewer() : null,
                                        turnPrompt
                                    );
                                }
                                if (brokerTurn != null) {
                                    brokerTurn.onTurnComplete(handle.channel, outcome.status(), replyBody, handle::actionCurrent);
                                }
                            }
                            cb.onResponse(id, (int) outcome.status(), packed.inlineBody(), packed.bodyFd());
                        } catch (IOException failed) {
                            String code = failed instanceof PfdStreams.PayloadTooLargeException
                                ? AlphaIpcContract.FAIL_TOO_LARGE : AlphaIpcContract.FAIL_BROKEN;
                            if (handle.finish(false)) notifyRequestError(cb, id, code, failed.getMessage());
                        } catch (RemoteException dead) {
                            handle.finish(false);
                        }
                    });
                } catch (RejectedExecutionException shuttingDown) {
                    if (handle.finish(false)) notifyRequestError(cb, id, AlphaIpcContract.FAIL_BROKEN, "Broker shutting down");
                }
            }
        };
    }

    private AgentChannel.Listener streamListener(ActiveHandle handle, IAlphaStreamCallback cb, String clientId,
                                                 String turnPrompt, AlphaBrokerTurnBridge.PreparedTurn brokerTurn) {
        return new AgentChannel.Listener() {
            private AlphaHeadlessViewOpenHandler.SseViewScanner viewScanner;
            private int successfulStatus;

            // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
            private boolean canDeliver() {
                if (handle.ended) return false;
                if (handle.current()) return true;
                if (handle.finish(true)) notifyStreamEnd(cb, handle.id, "failed", AlphaIpcContract.FAIL_NOT_READY);
                return false;
            }

            @Override public void head(String id, long index, int status, Map<String, String> headers) {
                if (!canDeliver()) return;
                successfulStatus = status >= 200 && status < 300 ? status : 0;
                viewScanner = clientId != null && successfulStatus != 0
                    ? new AlphaHeadlessViewOpenHandler.SseViewScanner(clientId, turnPrompt) : null;
                try {
                    cb.onHead(id, index, status, encodeHeaders(headers));
                } catch (RemoteException dead) {
                    handle.finish(true);
                }
            }

            @Override public void chunk(String id, long index, byte[] data) {
                if (!canDeliver()) return;
                if (successfulStatus != 0 && brokerTurn != null) brokerTurn.onSseChunk(data);
                if (viewScanner != null) {
                    dispatchView(viewScanner.acceptChunk(data));
                    AlphaHeadlessViewOpenHandler.PreparedBrowserOpen browserOpen = viewScanner.takeBrowserOpen(false);
                    if (browserOpen != null) {
                        AlphaHeadlessViewOpenHandler.dispatchBrowserOpenAsync(
                            AlphaAgentBrokerService.this,
                            handle.viewOrigin(),
                            browserOpen,
                            null
                        );
                    }
                }
                for (byte[] slice : PfdStreams.chunkBytes(data, AlphaIpcContract.MAX_STREAM_CHUNK_BYTES)) {
                    if (!canDeliver()) return;
                    try {
                        cb.onChunk(id, index, slice);
                    } catch (RemoteException dead) {
                        handle.finish(true);
                        return;
                    }
                }
            }

            @Override public void event(String id, long index, JSONObject event) {}

            @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                if (!handle.finish(false)) return;
                if (!handle.current() && outcome.kind() == OutcomeKind.END) {
                    notifyStreamEnd(cb, id, "failed", AlphaIpcContract.FAIL_NOT_READY);
                    return;
                }
                if (outcome.kind() == OutcomeKind.END) {
                    if (viewScanner != null) {
                        dispatchView(viewScanner.finish());
                        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen browserOpen = viewScanner.takeBrowserOpen(true);
                        if (browserOpen != null) {
                            AlphaHeadlessViewOpenHandler.dispatchBrowserOpenAsync(
                                AlphaAgentBrokerService.this,
                                handle.viewOrigin(),
                                browserOpen,
                                brokerTurn != null ? brokerTurn.browserReviewer() : null
                            );
                        }
                    }
                    if (successfulStatus != 0 && brokerTurn != null) {
                        brokerTurn.onTurnComplete(handle.channel, successfulStatus, replyBody, handle::actionCurrent);
                    }
                }
                notifyStreamEnd(cb, id, outcomeKindWire(outcome), failCodeWire(outcome));
            }

            private void dispatchView(AlphaHeadlessViewOpenHandler.PreparedView prepared) {
                if (prepared != null) {
                    AlphaHeadlessViewOpenHandler.dispatchPreparedAsync(AlphaAgentBrokerService.this, handle.viewOrigin(), prepared);
                }
            }
        };
    }

    private void subscribeStatus(String owner, String subId, IAlphaEventCallback cb, String verifiedPackage) {
        var handle = new ActiveHandle(owner, subId, Kind.STATUS, cb.asBinder(), null,
            () -> notifyEventEnd(cb, subId, "aborted", ""));
        FailCode refused = handle.register();
        if (refused != null) {
            notifyEventEnd(cb, subId, "failed", failCodeName(refused));
            return;
        }
        triggerAgentStartIfStopped(ioWorkers);
        AtomicLong seq = new AtomicLong(0);
        Runnable push = () -> {
            if (destroyed || handle.ended) return;
            try {
                cb.onEvent(subId, seq.incrementAndGet(), AlphaAgentService.suiteStatus(this, verifiedPackage).toString());
            } catch (RemoteException dead) {
                handle.finish(false);
            }
        };
        if (handle.attach(AlphaAgentService.observe(push))) push.run();
    }

    private String verifyPackageOrNull() {
        return AlphaIpcContract.verifySameSignaturePackage(this, Binder.getCallingUid(), policy);
    }

    /** Records the most recent foreground native app package interacting with the agent broker. */
    private void recordRecentNativeCaller(String packageName) {
        if (packageName == null || packageName.isBlank()) return;
        String pkg = packageName.trim();
        if ("ai.alphacompute.alphaphone".equals(pkg)
            || "ai.alphacompute.os.overlay".equals(pkg)
            || "ai.alphacompute.native.assistant".equals(pkg)) {
            return;
        }
        var origin = new AlphaHeadlessViewOpenHandler.ViewOrigin(agentChannel());
        if (origin.current()) recentNativeCaller = new RecentCaller(pkg, System.nanoTime(), origin);
    }

    /** Returns the most recent native app package that contacted the broker within the freshness window. */
    public static String currentRecentNativeCallerPackage() {
        RecentCaller caller = recentNativeCaller;
        if (caller == null || !caller.origin().current()) return "";
        long elapsed = System.nanoTime() - caller.atNanos();
        return elapsed >= 0 && elapsed <= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(RECENT_NATIVE_CALLER_WINDOW_MS)
            ? caller.packageName() : "";
    }

    /** Clears the recent native caller hint (for example when Home is explicitly opened). */
    public static void clearRecentNativeCaller() {
        recentNativeCaller = null;
    }

    private String requireAuthorizedPackage() {
        String pkg = verifyPackageOrNull();
        if (pkg == null) {
            throw new SecurityException("Unauthorized IPC caller UID " + Binder.getCallingUid());
        }
        return pkg;
    }

    static boolean isValidRequestEnvelope(String callId, String method) {
        return callId != null && !callId.isBlank() && callId.length() <= 256
            && method != null && !method.isBlank() && method.length() <= 16;
    }

    private static String ownerKey(String packageName, int callingPid) {
        return "ipc-" + packageName + "-" + callingPid;
    }

    private static String scopedKey(String owner, String id) {
        return owner + ":" + (id == null ? "" : id);
    }

    static byte[] normalizeRequestBody(byte[] body) {
        return body == null || body.length == 0 ? null : body;
    }

    static Map<String, Object> parseHeaders(String headersJson) {
        return parseHeaders(headersJson, null);
    }

    static Map<String, Object> parseHeaders(String headersJson, AlphaAgentService.Session session) {
        var parsed = parseRequestHeaders(headersJson, session, false);
        return parsed == null ? null : parsed.headers();
    }

    private static byte[] replyChoiceBody(byte[] body, String callingPkg) {
        if (body == null) return null;
        try {
            JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
            if (!(request.opt("text") instanceof String text) || text.isBlank()) return null;
            JSONObject metadata = new JSONObject().put("askBeforeActing", true)
                .put("source", ASSISTANT.equals(callingPkg) ? "native-assistant" : "os-overlay");
            JSONObject original = request.optJSONObject("metadata");
            if (original != null && original.opt("threadId") instanceof String id) metadata.put("threadId", id);
            JSONObject answer = new JSONObject().put("text", text).put("metadata", metadata);
            if (request.opt("clientMessageId") instanceof String id) answer.put("clientMessageId", id);
            return answer.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException malformed) {
            return null;
        }
    }

    record RequestHeaders(Map<String, Object> headers, boolean calendar, boolean ownerInput, boolean replyChoice) {
        boolean calendarOwner(String verifiedPackage) {
            return ownerInput && calendarPackage(verifiedPackage) != null;
        }

        String calendarPackage(String verifiedPackage) {
            return calendar && AlphaCalendarCompletionMailbox.allowed(verifiedPackage) ? verifiedPackage : null;
        }
    }

    static RequestHeaders parseRequestHeaders(String headersJson, AlphaAgentService.Session session, boolean required) {
        boolean calendar = false;
        boolean ownerInput = false;
        boolean replyChoice = false;
        boolean scope = false;
        boolean epoch = false;
        Map<String, Object> headers = new LinkedHashMap<>();
        if (headersJson == null || headersJson.isBlank()) return required ? null : new RequestHeaders(headers, false, false, false);
        try {
            JSONObject obj = new JSONObject(headersJson);
            for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
                String rawKey = keys.next();
                if (rawKey == null || rawKey.isBlank()) continue;
                Object rawValue = obj.opt(rawKey);
                String normalizedKey = rawKey.trim().toLowerCase(Locale.ROOT);
                if (AlphaIpcContract.REPLY_CHOICE_HEADER.equalsIgnoreCase(normalizedKey)) {
                    if (replyChoice || !"1".equals(rawValue)) return null;
                    replyChoice = true;
                    continue;
                }
                if ("x-alpha-calendar-owner".equals(normalizedKey)) {
                    if (ownerInput || !"1".equals(rawValue)) return null;
                    ownerInput = true;
                    continue;
                }
                if ("x-alpha-calendar-completion".equals(normalizedKey)) {
                    if (calendar || !"1".equals(rawValue)) return null;
                    calendar = true;
                    continue;
                }
                if (AlphaControlUpgrade.DETAIL.equals(normalizedKey)) return null;
                if (session != null && "x-alpha-owner-scope".equals(normalizedKey)) {
                    if (scope || !session.ownerScope().equals(rawValue)) return null;
                    scope = true;
                    continue;
                }
                if (session != null && "x-alpha-owner-epoch".equals(normalizedKey)) {
                    if (epoch || !Long.toString(session.epoch()).equals(rawValue)) return null;
                    epoch = true;
                    continue;
                }
                if (!(rawValue instanceof String value) || !PRINTABLE_HEADER_VALUE.matcher(value).matches()) {
                    continue;
                }
                if (isChannelPermittedHeader(normalizedKey, value)) {
                    headers.put(normalizedKey, value);
                }
            }
        } catch (JSONException ignored) {
            if (session != null) return null;
        }
        if (scope != epoch || ((required || calendar || replyChoice) && !scope)
            || (ownerInput && !calendar) || (calendar && replyChoice)) return null;
        return new RequestHeaders(headers, calendar, ownerInput, replyChoice);
    }

    public static Map<String, Object> alignClientIdHeader(
        Map<String, Object> headers,
        String headlessViewClientId
    ) {
        String alignedClientId = sanitizeClientIdHeaderValue(headlessViewClientId);
        Map<String, Object> aligned = new LinkedHashMap<>();
        if (headers != null) {
            for (Map.Entry<String, Object> entry : headers.entrySet()) {
                String key = entry.getKey();
                if (key == null) continue;
                if (alignedClientId != null && CLIENT_ID_HEADER.equalsIgnoreCase(key.trim())) {
                    continue;
                }
                aligned.put(key, entry.getValue());
            }
        }
        if (alignedClientId != null) {
            aligned.put(CLIENT_ID_HEADER, alignedClientId);
        }
        return aligned;
    }

    private static String sanitizeClientIdHeaderValue(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty() || !PRINTABLE_HEADER_VALUE.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed;
    }

    private static boolean isChannelPermittedHeader(String normalizedKey, String value) {
        if (CLIENT_ID_HEADER.equals(normalizedKey)) {
            return true;
        }
        if (ENROLLMENT_KEY_HEADER.equals(normalizedKey)) {
            return ENROLLMENT_KEY_VALUE.matcher(value).matches();
        }
        Matcher matcher = DEVICE_HEADER_PATTERN.matcher(normalizedKey);
        return matcher.matches() && !DEVICE_CREDENTIAL_WORDS.contains(matcher.group(1));
    }

    private static String encodeHeaders(Map<String, String> headers) {
        JSONObject obj = new JSONObject();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                try {
                    obj.put(entry.getKey(), entry.getValue());
                } catch (JSONException ignored) {
                }
            }
        }
        return obj.toString();
    }

    private static String outcomeKindWire(Outcome outcome) {
        return switch (outcome.kind()) {
            case FAILED -> "failed";
            case ERROR -> "error";
            case ABORTED -> "aborted";
            case END, RESPONSE -> "end";
        };
    }

    private static String failCodeWire(Outcome outcome) {
        return outcome.kind() == OutcomeKind.FAILED && outcome.code() != null
            ? failCodeName(outcome.code())
            : "";
    }

    private static String failCodeName(FailCode code) {
        return switch (code) {
            case NOT_READY -> "NotReady";
            case ROUTE_REFUSED -> "RouteRefused";
            case TOO_LARGE -> "TooLarge";
            case ID_IN_USE -> "IdInUse";
            case TOPIC_IN_USE -> "TopicInUse";
            case BUSY -> "Busy";
            case RESTARTED -> "Restarted";
            case BROKEN -> "Broken";
        };
    }

    private static void notifyRequestError(IAlphaRequestCallback cb, String callId, String code, String message) {
        try {
            cb.onError(callId, code, message == null ? code : message);
        } catch (RemoteException ignored) {
        }
    }

    private static void notifyStreamEnd(IAlphaStreamCallback cb, String callId, String kind, String code) {
        try {
            cb.onEnd(callId, kind, code == null ? "" : code);
        } catch (RemoteException ignored) {
        }
    }

    private static void notifyEventEnd(IAlphaEventCallback cb, String subId, String kind, String code) {
        try {
            cb.onEnd(subId, kind, code == null ? "" : code);
        } catch (RemoteException ignored) {
        }
    }

    private static void closeQuietly(ParcelFileDescriptor fd) {
        if (fd != null) {
            try {
                fd.close();
            } catch (IOException ignored) {
            }
        }
    }
}
