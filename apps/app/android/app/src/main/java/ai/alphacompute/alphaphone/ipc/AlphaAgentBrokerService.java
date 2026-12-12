package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.alphaphone.linux.AlphaLinuxLoopbackBridge;
import ai.alphacompute.alphaphone.signal.AlphaSignalBridge;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaAgentBroker;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.alphacompute.ipc.PfdStreams;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import ai.eliza.os.agent.ChannelPolicy.Topic;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Log;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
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
    private static final String SIGNAL_PACKAGE = "ai.alphacompute.native.signal";
    private static final String SIGNAL_SYNC_PATH = "/api/signal/account/sync";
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

    private record ActiveHandle(
        String owner,
        String id,
        IBinder binder,
        IBinder.DeathRecipient deathRecipient,
        AutoCloseable cleanup
    ) {
        void unlink() {
            if (binder == null || deathRecipient == null) return;
            try {
                binder.unlinkToDeath(deathRecipient, 0);
            } catch (RuntimeException ignored) {
            }
        }

        void closeCleanup() {
            if (cleanup == null) return;
            try {
                cleanup.close();
            } catch (Exception ignored) {
            }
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
    private volatile Supplier<AlphaSignalBridge.DirectReply> signalSyncHandler;
    private volatile boolean destroyed;
    private static final long RECENT_NATIVE_CALLER_WINDOW_MS = 120_000L;
    private static volatile String recentNativeCallerPackage = "";
    private static volatile long recentNativeCallerAtMs;

    private final Map<String, AutoCloseable> statusObservers = new ConcurrentHashMap<>();
    private final Map<String, ActiveHandle> activeCalls = new ConcurrentHashMap<>();
    private final Map<String, ActiveHandle> activeSubs = new ConcurrentHashMap<>();
    private final ExecutorService ioWorkers = PfdStreams.newBoundedDaemonPool(IO_MAX_THREADS, IO_QUEUE_CAPACITY, "AlphaAgentBrokerIo");

    private final IAlphaAgentBroker.Stub binder = new IAlphaAgentBroker.Stub() {
        @Override public String getStatusJson() {
            String callingPkg = requireAuthorizedPackage();
            recordRecentNativeCaller(callingPkg);
            Log.i(TAG, "getStatusJson caller=" + callingPkg);
            triggerAgentStartAsyncIfStopped();
            return AlphaAgentService.status(AlphaAgentBrokerService.this).toString();
        }

        @Override public String lifecycleCommand(String command) {
            String callingPkg = requireAuthorizedPackage();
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
            if (command.startsWith(ARCHIVE_RECOVERY_PREFIX)) {
                String token = command.substring(ARCHIVE_RECOVERY_PREFIX.length());
                int archived = AgentService.archiveRecovery(AlphaAgentBrokerService.this, token);
                return recoveryArchiveJson(archived);
            }
            return switch (command) {
                case "start" -> {
                    AlphaAgentService.startAgent(AlphaAgentBrokerService.this);
                    yield AlphaAgentService.status(AlphaAgentBrokerService.this).toString();
                }
                case "stop" -> {
                    AlphaAgentService.stopAgent(AlphaAgentBrokerService.this);
                    yield AlphaAgentService.status(AlphaAgentBrokerService.this).toString();
                }
                case "restart" -> {
                    AlphaAgentService.restartAgent(AlphaAgentBrokerService.this);
                    yield AlphaAgentService.status(AlphaAgentBrokerService.this).toString();
                }
                case "reviewRecovery" -> recoveryReviewJson(AgentService.reviewRecovery(AlphaAgentBrokerService.this));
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
            Runnable task = PfdStreams.pfdTask(
                bodyFd,
                () -> executeRequest(owner, callId, method, path, inlineBody, bodyFd, headersJson, cb),
                () -> notifyRequestError(cb, callId, AlphaIpcContract.FAIL_BROKEN, "Broker shutting down")
            );
            try {
                ioWorkers.execute(task);
            } catch (RejectedExecutionException shuttingDown) {
                closeQuietly(bodyFd);
                notifyRequestError(cb, callId, AlphaIpcContract.FAIL_BROKEN, "Broker shutting down");
            }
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
            Runnable task = PfdStreams.pfdTask(
                bodyFd,
                () -> executeStream(owner, callId, method, path, inlineBody, bodyFd, headersJson, cb),
                () -> notifyStreamEnd(cb, callId, "failed", AlphaIpcContract.FAIL_BROKEN)
            );
            try {
                ioWorkers.execute(task);
            } catch (RejectedExecutionException shuttingDown) {
                closeQuietly(bodyFd);
                notifyStreamEnd(cb, callId, "failed", AlphaIpcContract.FAIL_BROKEN);
            }
        }

        @Override public boolean abort(String callId) {
            String callingPkg = requireAuthorizedPackage();
            if (callId == null || callId.isEmpty()) return false;
            String owner = ownerKey(callingPkg, Binder.getCallingPid());
            releaseCall(owner, callId);
            return agentChannel().abort(owner, callId);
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
                subscribeStatus(owner, subId, cb);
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
            String key = scopedKey(owner, subId);
            if (!trackHandle(activeSubs, key, owner, subId, cb.asBinder(), () -> cleanupSubscription(owner, subId))) {
                return;
            }
            String resolvedClientId = clientId == null || clientId.isEmpty() ? owner : clientId;
            FailCode refused = AgentService.channel().subscribe(owner, subId, channelTopic, resolvedClientId, new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {}
                @Override public void chunk(String id, long index, byte[] data) {}

                @Override public void event(String id, long index, JSONObject event) {
                    try {
                        cb.onEvent(id, index, event == null ? "{}" : event.toString());
                    } catch (RemoteException dead) {
                        cleanupSubscription(owner, id);
                    }
                }

                @Override public void settled(String id, Outcome outcome, byte[] body) {
                    releaseSub(owner, id);
                    notifyEventEnd(cb, id, outcomeKindWire(outcome), failCodeWire(outcome));
                }
            });
            if (refused != null) {
                releaseSub(owner, subId);
                notifyEventEnd(cb, subId, "failed", failCodeName(refused));
            }
        }

        @Override public void unsubscribeEvents(String subId) {
            String callingPkg = requireAuthorizedPackage();
            if (subId == null || subId.isEmpty()) return;
            String owner = ownerKey(callingPkg, Binder.getCallingPid());
            cleanupSubscription(owner, subId);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        policy = AlphaSuitePolicyLoader.load(this);
        ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService.ensureResidentAgentStarted(this);
        if (ai.alphacompute.alphaphone.BuildConfig.ALPHA_CORE_HEADLESS) {
            ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController.shared(this);
            ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService.start(this);
        }
    }

    @Override public IBinder onBind(Intent intent) {
        Log.i(TAG, "onBind action=" + (intent == null ? "" : intent.getAction()));
        return binder;
    }

    @Override public void onDestroy() {
        destroyed = true;
        for (AutoCloseable handle : statusObservers.values()) {
            try {
                handle.close();
            } catch (Exception ignored) {
            }
        }
        statusObservers.clear();
        for (ActiveHandle handle : activeCalls.values()) {
            handle.unlink();
            handle.closeCleanup();
            agentChannel().abort(handle.owner(), handle.id());
        }
        activeCalls.clear();
        for (ActiveHandle handle : activeSubs.values()) {
            handle.unlink();
            handle.closeCleanup();
            agentChannel().abort(handle.owner(), handle.id());
        }
        activeSubs.clear();
        PfdStreams.shutdownAndClosePending(ioWorkers);
        super.onDestroy();
    }

    void setChannelSupplierForTest(Supplier<AgentChannel> supplier) {
        this.channelSupplier = supplier != null ? supplier : AgentService::channel;
    }

    void setEnsureAgentStartedForTest(Runnable starter) {
        this.ensureAgentStarted = starter;
    }

    void setMapsRelayOpenerForTest(MapsNavigationRelayOpener opener) {
        this.mapsRelayOpener = opener;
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
        executeRequest(owner, callId, method, path, inlineBody, null, headersJson, cb);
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
        executeStream(owner, callId, method, path, inlineBody, null, headersJson, cb);
    }

    boolean abortForTest(String owner, String callId) {
        releaseCall(owner, callId);
        return agentChannel().abort(owner, callId);
    }

    private AgentChannel agentChannel() {
        return channelSupplier.get();
    }

    private void triggerAgentStartQuietly() {
        Runnable starter = ensureAgentStarted;
        if (starter == null) return;
        try {
            starter.run();
        } catch (RuntimeException ignored) {
        }
    }

    private void triggerAgentStartAsyncIfStopped() {
        if (destroyed) return;
        AgentChannel channel = agentChannel();
        if (channel != null && channel.policy().servingEpoch() != 0L) {
            return;
        }
        try {
            ioWorkers.execute(this::triggerAgentStartQuietly);
        } catch (RejectedExecutionException ignored) {
        }
    }

    String getStatusJsonForTest() {
        triggerAgentStartAsyncIfStopped();
        return AlphaAgentService.status(AlphaAgentBrokerService.this).toString();
    }

    void subscribeStatusForTest(String owner, String subId, IAlphaEventCallback cb) {
        subscribeStatus(owner, subId, cb);
    }

    private AlphaMapsNavigationRelay.Session openMapsNavigationRelay(
        AgentChannel channel,
        String method,
        String path,
        Map<String, Object> headers
    ) {
        String convId = AlphaMapsNavigationRelay.extractTurnConversationId(method, path);
        if (convId == null || channel == null) {
            return AlphaMapsNavigationRelay.noop();
        }
        MapsNavigationRelayOpener custom = mapsRelayOpener;
        if (custom != null) {
            AlphaMapsNavigationRelay.Session session = custom.open(channel, convId, headers);
            return session != null ? session : AlphaMapsNavigationRelay.noop();
        }
        return AlphaMapsNavigationRelay.open(this, policy, channel, convId, headers);
    }

    void setSignalSyncHandlerForTest(Supplier<AlphaSignalBridge.DirectReply> handler) {
        this.signalSyncHandler = handler;
    }

    private static boolean isSignalSyncPath(String rawPath) {
        if (rawPath == null) return false;
        int q = rawPath.indexOf('?');
        String clean = q >= 0 ? rawPath.substring(0, q) : rawPath;
        return SIGNAL_SYNC_PATH.equals(clean);
    }

    private void handleSignalSyncIntercept(String owner, String callId, String method, IAlphaRequestCallback cb) {
        if (owner == null || !owner.startsWith("ipc-" + SIGNAL_PACKAGE + "-")) {
            notifyRequestError(cb, callId, AlphaIpcContract.FAIL_ROUTE_REFUSED, "Signal sync route not permitted");
            return;
        }
        int status;
        byte[] replyBody;
        if (!"POST".equals(method)) {
            status = 405;
            replyBody = "{\"ok\":false,\"code\":\"METHOD_NOT_ALLOWED\",\"error\":\"Expected POST\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } else {
            Supplier<AlphaSignalBridge.DirectReply> custom = signalSyncHandler;
            AlphaSignalBridge.DirectReply direct = custom != null
                ? custom.get()
                : AlphaSignalBridge.shared(AlphaAgentBrokerService.this).requestSyncDirect();
            status = direct.status();
            replyBody = direct.body() != null ? direct.body() : new byte[0];
        }
        try (PfdStreams.Payload packed = PfdStreams.pack(replyBody, AlphaIpcContract.MAX_PFD_BODY_BYTES)) {
            cb.onResponse(callId, status, packed.inlineBody(), packed.bodyFd());
        } catch (IOException | RemoteException failed) {
            String code = failed instanceof PfdStreams.PayloadTooLargeException
                ? AlphaIpcContract.FAIL_TOO_LARGE
                : AlphaIpcContract.FAIL_BROKEN;
            notifyRequestError(cb, callId, code, failed.getMessage());
        }
    }

    private void executeRequest(
        String owner,
        String callId,
        String method,
        String path,
        byte[] inlineBody,
        ParcelFileDescriptor bodyFd,
        String headersJson,
        IAlphaRequestCallback cb
    ) {
        byte[] body;
        try {
            body = normalizeRequestBody(PfdStreams.unpack(inlineBody, bodyFd, AlphaIpcContract.MAX_PFD_BODY_BYTES));
        } catch (IOException failed) {
            String code = failed instanceof PfdStreams.PayloadTooLargeException
                ? AlphaIpcContract.FAIL_TOO_LARGE
                : AlphaIpcContract.FAIL_BROKEN;
            notifyRequestError(cb, callId, code, failed.getMessage());
            return;
        }
        if (isSignalSyncPath(path)) {
            handleSignalSyncIntercept(owner, callId, method, cb);
            return;
        }
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enriched =
            AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(this, policy, method, path, body);
        body = enriched.body();
        String headlessViewClientId = enriched.clientId();
        Map<String, Object> requestHeaders = alignClientIdHeader(parseHeaders(headersJson), headlessViewClientId);
        AgentChannel channel = agentChannel();
        if (channel.policy().servingEpoch() == 0L) {
            triggerAgentStartQuietly();
        }
        AlphaMapsNavigationRelay.Session mapsRelay = openMapsNavigationRelay(channel, method, path, requestHeaders);
        boolean relayOwnedByHandle = false;
        try {
            String key = scopedKey(owner, callId);
            if (!trackHandle(activeCalls, key, owner, callId, cb.asBinder(), () -> {
                releaseCall(owner, callId);
                channel.abort(owner, callId);
            }, mapsRelay)) {
                return;
            }
            relayOwnedByHandle = true;
            FailCode refused = channel.ask(owner, callId, method, path, false, body, requestHeaders, new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {}
                @Override public void chunk(String id, long index, byte[] data) {}
                @Override public void event(String id, long index, JSONObject event) {}

                @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                    releaseCall(owner, id);
                    if (outcome.kind() != OutcomeKind.RESPONSE) {
                        notifyRequestError(cb, id, failCodeWire(outcome), outcome.kind().name());
                        return;
                    }
                    if (headlessViewClientId != null && outcome.status() >= 200 && outcome.status() < 300) {
                        AlphaHeadlessViewOpenHandler.handleUnaryReplyBytesAsync(
                            AlphaAgentBrokerService.this,
                            channel,
                            replyBody,
                            headlessViewClientId
                        );
                    }
                    try {
                        ioWorkers.execute(() -> {
                            try (PfdStreams.Payload packed = PfdStreams.pack(replyBody, AlphaIpcContract.MAX_PFD_BODY_BYTES)) {
                                cb.onResponse(id, (int) outcome.status(), packed.inlineBody(), packed.bodyFd());
                            } catch (IOException | RemoteException failed) {
                                String code = failed instanceof PfdStreams.PayloadTooLargeException
                                    ? AlphaIpcContract.FAIL_TOO_LARGE
                                    : AlphaIpcContract.FAIL_BROKEN;
                                notifyRequestError(cb, id, code, failed.getMessage());
                            }
                        });
                    } catch (RejectedExecutionException shuttingDown) {
                        notifyRequestError(cb, id, AlphaIpcContract.FAIL_BROKEN, "Broker shutting down");
                    }
                }
            });
            if (refused != null) {
                if (refused == FailCode.NOT_READY) {
                    triggerAgentStartQuietly();
                }
                releaseCall(owner, callId);
                notifyRequestError(cb, callId, failCodeName(refused), refused.name());
            }
        } finally {
            if (!relayOwnedByHandle) {
                mapsRelay.close();
            }
        }
    }

    private void executeStream(
        String owner,
        String callId,
        String method,
        String path,
        byte[] inlineBody,
        ParcelFileDescriptor bodyFd,
        String headersJson,
        IAlphaStreamCallback cb
    ) {
        byte[] body;
        try {
            body = normalizeRequestBody(PfdStreams.unpack(inlineBody, bodyFd, AlphaIpcContract.MAX_PFD_BODY_BYTES));
        } catch (IOException failed) {
            String code = failed instanceof PfdStreams.PayloadTooLargeException
                ? AlphaIpcContract.FAIL_TOO_LARGE
                : AlphaIpcContract.FAIL_BROKEN;
            notifyStreamEnd(cb, callId, "failed", code);
            return;
        }
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enriched =
            AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(this, policy, method, path, body);
        body = enriched.body();
        String headlessViewClientId = enriched.clientId();
        Map<String, Object> requestHeaders = alignClientIdHeader(parseHeaders(headersJson), headlessViewClientId);
        AlphaHeadlessViewOpenHandler.SseViewScanner viewScanner = headlessViewClientId == null
            ? null
            : new AlphaHeadlessViewOpenHandler.SseViewScanner(headlessViewClientId);
        AgentChannel channel = agentChannel();
        if (channel.policy().servingEpoch() == 0L) {
            triggerAgentStartQuietly();
        }
        AlphaMapsNavigationRelay.Session mapsRelay = openMapsNavigationRelay(channel, method, path, requestHeaders);
        boolean relayOwnedByHandle = false;
        try {
            String key = scopedKey(owner, callId);
            if (!trackHandle(activeCalls, key, owner, callId, cb.asBinder(), () -> {
                releaseCall(owner, callId);
                channel.abort(owner, callId);
            }, mapsRelay)) {
                return;
            }
            relayOwnedByHandle = true;
            FailCode refused = channel.ask(owner, callId, method, path, true, body, requestHeaders, new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {
                    try {
                        cb.onHead(id, index, status, encodeHeaders(headers));
                    } catch (RemoteException dead) {
                        releaseCall(owner, id);
                        channel.abort(owner, id);
                    }
                }

                @Override public void chunk(String id, long index, byte[] data) {
                    if (viewScanner != null) {
                        AlphaHeadlessViewOpenHandler.PreparedView prepared = viewScanner.acceptChunk(data);
                        if (prepared != null) {
                            AlphaHeadlessViewOpenHandler.dispatchPreparedAsync(
                                AlphaAgentBrokerService.this,
                                channel,
                                prepared
                            );
                        }
                    }
                    List<byte[]> slices = PfdStreams.chunkBytes(data, AlphaIpcContract.MAX_STREAM_CHUNK_BYTES);
                    for (byte[] slice : slices) {
                        try {
                            cb.onChunk(id, index, slice);
                        } catch (RemoteException dead) {
                            releaseCall(owner, id);
                            channel.abort(owner, id);
                            return;
                        }
                    }
                }

                @Override public void event(String id, long index, JSONObject event) {}

                @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                    releaseCall(owner, id);
                    if (viewScanner != null) {
                        AlphaHeadlessViewOpenHandler.PreparedView prepared = viewScanner.finish();
                        if (prepared != null) {
                            AlphaHeadlessViewOpenHandler.dispatchPreparedAsync(
                                AlphaAgentBrokerService.this,
                                channel,
                                prepared
                            );
                        }
                    }
                    notifyStreamEnd(cb, id, outcomeKindWire(outcome), failCodeWire(outcome));
                }
            });
            if (refused != null) {
                if (refused == FailCode.NOT_READY) {
                    triggerAgentStartQuietly();
                }
                releaseCall(owner, callId);
                notifyStreamEnd(cb, callId, "failed", failCodeName(refused));
            }
        } finally {
            if (!relayOwnedByHandle) {
                mapsRelay.close();
            }
        }
    }

    private void subscribeStatus(String owner, String subId, IAlphaEventCallback cb) {
        triggerAgentStartAsyncIfStopped();
        String key = scopedKey(owner, subId);
        if (!trackHandle(activeSubs, key, owner, subId, cb.asBinder(), () -> cleanupSubscription(owner, subId))) {
            return;
        }
        AtomicLong seq = new AtomicLong(0);
        Runnable push = () -> {
            try {
                cb.onEvent(subId, seq.incrementAndGet(), AlphaAgentService.status(this).toString());
            } catch (RemoteException dead) {
                cleanupSubscription(owner, subId);
            }
        };
        AutoCloseable observer = AlphaAgentService.observe(push);
        if (destroyed) {
            releaseSub(owner, subId);
            try {
                observer.close();
            } catch (Exception ignored) {
            }
            return;
        }
        AutoCloseable previous = statusObservers.put(key, observer);
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception ignored) {
            }
        }
        if (destroyed) {
            cleanupSubscription(owner, subId);
            return;
        }
        push.run();
    }

    private void cleanupSubscription(String owner, String subId) {
        String key = scopedKey(owner, subId);
        releaseSub(owner, subId);
        AutoCloseable observer = statusObservers.remove(key);
        if (observer != null) {
            try {
                observer.close();
            } catch (Exception ignored) {
            }
            return;
        }
        AgentService.channel().abort(owner, subId);
    }

    private boolean trackHandle(
        Map<String, ActiveHandle> map,
        String key,
        String owner,
        String id,
        IBinder target,
        Runnable onDied
    ) {
        return trackHandle(map, key, owner, id, target, onDied, null);
    }

    private boolean trackHandle(
        Map<String, ActiveHandle> map,
        String key,
        String owner,
        String id,
        IBinder target,
        Runnable onDied,
        AutoCloseable cleanup
    ) {
        IBinder.DeathRecipient recipient = onDied::run;
        ActiveHandle handle = new ActiveHandle(owner, id, target, recipient, cleanup);
        ActiveHandle previous = map.put(key, handle);
        if (previous != null) {
            previous.unlink();
            previous.closeCleanup();
        }
        if (target == null) return true;
        try {
            target.linkToDeath(recipient, 0);
            return true;
        } catch (RemoteException alreadyDead) {
            map.remove(key, handle);
            handle.closeCleanup();
            onDied.run();
            return false;
        }
    }

    private void releaseCall(String owner, String callId) {
        ActiveHandle removed = activeCalls.remove(scopedKey(owner, callId));
        if (removed != null) {
            removed.unlink();
            removed.closeCleanup();
        }
    }

    private void releaseSub(String owner, String subId) {
        ActiveHandle removed = activeSubs.remove(scopedKey(owner, subId));
        if (removed != null) {
            removed.unlink();
            removed.closeCleanup();
        }
    }

    private String verifyPackageOrNull() {
        return AlphaIpcContract.verifySameSignaturePackage(this, Binder.getCallingUid(), policy);
    }

    /** Records the most recent foreground native app package interacting with the agent broker. */
    public static void recordRecentNativeCaller(String packageName) {
        if (packageName == null || packageName.isBlank()) return;
        String pkg = packageName.trim();
        if ("ai.alphacompute.alphaphone".equals(pkg)
            || "ai.alphacompute.os.overlay".equals(pkg)
            || "ai.alphacompute.native.assistant".equals(pkg)) {
            return;
        }
        recentNativeCallerPackage = pkg;
        recentNativeCallerAtMs = System.currentTimeMillis();
    }

    /** Returns the most recent native app package that contacted the broker within the freshness window. */
    public static String currentRecentNativeCallerPackage() {
        String pkg = recentNativeCallerPackage;
        long at = recentNativeCallerAtMs;
        if (pkg == null || pkg.isEmpty() || at <= 0L) return "";
        if ((System.currentTimeMillis() - at) > RECENT_NATIVE_CALLER_WINDOW_MS) {
            return "";
        }
        return pkg;
    }

    /** Clears the recent native caller hint (for example when Home is explicitly opened). */
    public static void clearRecentNativeCaller() {
        recentNativeCallerPackage = "";
        recentNativeCallerAtMs = 0L;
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
        Map<String, Object> headers = new LinkedHashMap<>();
        if (headersJson == null || headersJson.isBlank()) return headers;
        try {
            JSONObject obj = new JSONObject(headersJson);
            for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
                String rawKey = keys.next();
                if (rawKey == null || rawKey.isBlank()) continue;
                Object rawValue = obj.opt(rawKey);
                if (!(rawValue instanceof String value) || !PRINTABLE_HEADER_VALUE.matcher(value).matches()) {
                    continue;
                }
                String normalizedKey = rawKey.trim().toLowerCase(Locale.ROOT);
                if (isChannelPermittedHeader(normalizedKey, value)) {
                    headers.put(normalizedKey, value);
                }
            }
        } catch (JSONException ignored) {
        }
        return headers;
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

    private static String recoveryReviewJson(AgentService.Review review) {
        JSONObject out = new JSONObject();
        try {
            if (review == null) {
                out.put("kind", "unavailable");
            } else {
                out.put("kind", "reviewable")
                    .put("reviewToken", review.token())
                    .put("retainedCount", review.retainedCount());
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return out.toString();
    }

    private static String recoveryArchiveJson(int archived) {
        JSONObject out = new JSONObject();
        try {
            if (archived < 0) {
                out.put("kind", "unavailable");
            } else {
                out.put("kind", "archived").put("archivedCount", archived);
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return out.toString();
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
